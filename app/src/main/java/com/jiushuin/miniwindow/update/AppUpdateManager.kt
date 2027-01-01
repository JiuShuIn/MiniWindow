package com.jiushuin.miniwindow.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.data.PrefKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

internal enum class UpdateError {
    CHECK_FAILED,
    NO_APK_ASSET,
    DOWNLOAD_FAILED,
    INVALID_APK,
    INSTALL_FAILED,
}

internal enum class InstallLaunchResult {
    LAUNCHED,
    PERMISSION_REQUIRED,
    FILE_MISSING,
    FAILED,
}

internal sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data class Checking(val previousRelease: ReleaseInfo? = null) : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Available(val release: ReleaseInfo) : UpdateUiState
    data class Downloading(
        val release: ReleaseInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateUiState {
        val progress: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class ReadyToInstall(val release: ReleaseInfo, val apkPath: String) : UpdateUiState
    data class Failed(
        val error: UpdateError,
        val detail: String? = null,
        val release: ReleaseInfo? = null,
    ) : UpdateUiState
}

internal val UpdateUiState.hasUpdate: Boolean
    get() = when (this) {
        is UpdateUiState.Available,
        is UpdateUiState.Downloading,
        is UpdateUiState.ReadyToInstall -> true
        is UpdateUiState.Checking -> previousRelease != null
        is UpdateUiState.Failed -> release != null
        UpdateUiState.Idle,
        is UpdateUiState.UpToDate -> false
    }

internal class AppUpdateController(
    private val currentVersionProvider: () -> AppVersion,
    private val updatesDir: File,
    private val downloadPageUrl: String = DOWNLOAD_PAGE_URL,
    private val urlPolicy: UpdateUrlPolicy = UpdateUrlPolicy.DEFAULT,
    private val autoCheckEnabled: () -> Boolean,
    private val autoDownloadEnabled: () -> Boolean,
    private val apkValidator: (File, ReleaseInfo) -> Boolean,
    private val currentVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private val _installPromptRelease = MutableStateFlow<ReleaseInfo?>(null)
    val installPromptRelease: StateFlow<ReleaseInfo?> = _installPromptRelease.asStateFlow()

    private val jobLock = Any()
    private var cacheJob: Job? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    // Only the single active check accesses these parsed objects. Never retain response bodies.
    private val pageCache = MetadataCache<DownloadPageSnapshot>()
    private val apiCache = MetadataCache<ReleaseInfo>()
    @Volatile
    private var promptedVersionKey: String? = null
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null
    @Volatile
    private var downloadCancelRequested = false
    @Volatile
    private var lastAutoCheckAtMs = 0L

    private fun maybeTriggerInstallPrompt(release: ReleaseInfo) {
        if (!autoCheckEnabled() || !autoDownloadEnabled()) return
        val versionKey = release.cacheKey
        if (promptedVersionKey == versionKey) return
        promptedVersionKey = versionKey
        _installPromptRelease.value = release
    }

    fun dismissInstallPrompt() {
        _installPromptRelease.value = null
    }

    private class UpdateHttpException(val error: UpdateError, message: String) : Exception(message)

    fun initialize(): Job = synchronized(jobLock) {
        cacheJob ?: scope.launch(Dispatchers.IO) { restoreCache() }.also { cacheJob = it }
    }

    private fun restoreCache() {
        if (!updatesDir.exists()) return
        val current = currentVersionProvider()
        val files = updatesDir.listFiles().orEmpty()
        var newestCached: UpdateUiState.ReadyToInstall? = null
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.endsWith(".part")) {
                file.delete()
                continue
            }
            if (!file.name.endsWith(".apk")) continue
            val release = cachedRelease(file)
            if (release == null || !release.newerThan(current, currentVersionCode) || !apkValidator(file, release)) {
                file.delete()
                continue
            }
            if (newestCached == null || release.newerThan(newestCached.release.version, newestCached.release.versionCode ?: 0)) {
                newestCached?.let { File(it.apkPath).delete() }
                newestCached = UpdateUiState.ReadyToInstall(release, file.absolutePath)
            } else {
                file.delete()
            }
        }
        if (newestCached != null) synchronized(jobLock) {
            if (_state.value is UpdateUiState.Idle || _state.value is UpdateUiState.Checking) {
                _state.value = newestCached
            }
        }
    }

    fun checkForUpdates(manual: Boolean, force: Boolean = false) {
        synchronized(jobLock) {
            if (checkJob?.isActive == true || downloadJob?.isActive == true) return
            val now = clockMs()
            if (!manual && !force && lastAutoCheckAtMs > 0L && now - lastAutoCheckAtMs < AUTO_CHECK_COOLDOWN_MS) {
                return
            }
            if (!manual) {
                lastAutoCheckAtMs = now
            }
            val beforeCheck = _state.value
            // Returning from install permission settings must leave the pending APK actionable.
            if (beforeCheck !is UpdateUiState.ReadyToInstall) {
                _state.value = UpdateUiState.Checking(beforeCheck.releaseOrNull())
            }
            val startup = cacheJob
            checkJob = scope.launch(Dispatchers.IO) {
                // Startup scans and prunes the same directory. Let it publish a valid offline
                // update before taking the rollback snapshot or touching any download files.
                startup?.join()
                val ready = _state.value as? UpdateUiState.ReadyToInstall
                val currentSnapshot = ready ?: beforeCheck
                val previousRelease = currentSnapshot.releaseOrNull()
                var nextAutoDownload: ReleaseInfo? = null
                try {
                    val resolved = fetchLatestRelease(refresh = manual || force)
                    val current = currentVersionProvider()
                    if (resolved == null) {
                        if (manual && ready == null) {
                            _state.value = UpdateUiState.Failed(
                                error = UpdateError.CHECK_FAILED,
                                release = previousRelease,
                            )
                        } else if (ready == null) {
                            _state.value = currentSnapshot
                        }
                        return@launch
                    }
                    if (ready != null && !resolved.newerThan(ready.release.version, ready.release.versionCode ?: 0) &&
                        File(ready.apkPath).isFile && _state.value === ready
                    ) {
                        maybeTriggerInstallPrompt(ready.release)
                        return@launch
                    }
                    if (!resolved.newerThan(current, currentVersionCode)) {
                        clearCachedApks()
                        _installPromptRelease.value = null
                        _state.value = UpdateUiState.UpToDate(current.displayTag)
                        return@launch
                    }
                    val cached = cachedApkFile(resolved)
                    if (cached.isFile && cached.length() > 0L &&
                        (resolved.apkSizeBytes <= 0L || cached.length() == resolved.apkSizeBytes) &&
                        apkValidator(cached, resolved)
                    ) {
                        pruneOtherApks(keepName = cached.name)
                        _state.value = UpdateUiState.ReadyToInstall(resolved, cached.absolutePath)
                        maybeTriggerInstallPrompt(resolved)
                        return@launch
                    }
                    _installPromptRelease.value = null
                    pruneOtherApks(keepName = null)
                    _state.value = UpdateUiState.Available(resolved)
                    if (autoCheckEnabled() && autoDownloadEnabled() && resolved.apkUrl.isNotBlank()) {
                        nextAutoDownload = resolved
                    }
                } catch (cancelled: CancellationException) {
                    if (ready == null) _state.value = currentSnapshot
                    throw cancelled
                } catch (error: Exception) {
                    if (manual && ready == null) {
                        _state.value = UpdateUiState.Failed(
                            error = UpdateError.CHECK_FAILED,
                            detail = error.message,
                            release = previousRelease,
                        )
                    } else if (ready == null) {
                        _state.value = currentSnapshot
                    }
                } finally {
                    synchronized(jobLock) {
                        checkJob = null
                    }
                }
                nextAutoDownload?.let { launchDownload(it, autoTriggered = true) }
            }
        }
    }

    fun startDownload(release: ReleaseInfo) {
        launchDownload(release, autoTriggered = false)
    }

    private fun launchDownload(release: ReleaseInfo, autoTriggered: Boolean) {
        if (release.apkUrl.isBlank() || !urlPolicy.isAllowedApkUrl(release.apkUrl)) {
            _state.value = UpdateUiState.Failed(
                error = UpdateError.NO_APK_ASSET,
                release = release,
            )
            return
        }
        synchronized(jobLock) {
            if (downloadJob?.isActive == true) return
            val finalFile = cachedApkFile(release)
            val partFile = File(updatesDir, "${finalFile.name}.part")
            downloadCancelRequested = false
            _state.value = UpdateUiState.Downloading(release, 0L, release.apkSizeBytes)
            downloadJob = scope.launch(Dispatchers.IO) {
                var connection: HttpURLConnection? = null
                try {
                    cacheJob?.join()
                    if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                        throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "Cannot create updates directory")
                    }
                    if (partFile.exists()) partFile.delete()
                    connection = openWithRedirects(
                        initialUrl = release.apkUrl,
                        connectTimeoutMs = DOWNLOAD_CONNECT_TIMEOUT_MS,
                        readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                        accept = "application/vnd.android.package-archive,application/octet-stream,*/*",
                        validateInitial = urlPolicy::isAllowedApkUrl,
                    )
                    activeDownloadConnection = connection
                    currentCoroutineContext().ensureActive()
                    val code = connection.responseCode
                    if (code !in 200..299) {
                        throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "HTTP $code")
                    }
                    val reportedLength = connection.contentLengthLong
                    val totalBytes = when {
                        reportedLength > 0L -> reportedLength
                        release.apkSizeBytes > 0L -> release.apkSizeBytes
                        else -> -1L
                    }
                    _state.value = UpdateUiState.Downloading(release, 0L, totalBytes)

                    var downloaded = 0L
                    var lastEmitBytes = 0L
                    var lastEmitMs = clockMs()
                    val buffer = ByteArray(16 * 1024)
                    connection.inputStream.use { input ->
                        FileOutputStream(partFile).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                currentCoroutineContext().ensureActive()
                                output.write(buffer, 0, read)
                                downloaded += read
                                val now = clockMs()
                                if (downloaded - lastEmitBytes >= PROGRESS_BYTE_STEP ||
                                    now - lastEmitMs >= PROGRESS_TIME_STEP_MS
                                ) {
                                    lastEmitBytes = downloaded
                                    lastEmitMs = now
                                    _state.value = UpdateUiState.Downloading(release, downloaded, totalBytes)
                                }
                            }
                            output.flush()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (reportedLength > 0L && downloaded != reportedLength) {
                        throw UpdateHttpException(
                            UpdateError.DOWNLOAD_FAILED,
                            "Incomplete download ($downloaded/$reportedLength)",
                        )
                    }
                    if ((release.apkSizeBytes > 0 && downloaded != release.apkSizeBytes) ||
                        !apkValidator(partFile, release)
                    ) {
                        throw UpdateHttpException(UpdateError.INVALID_APK, "APK validation failed")
                    }
                    currentCoroutineContext().ensureActive()
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                    pruneOtherApks(keepName = finalFile.name)
                    _state.value = UpdateUiState.ReadyToInstall(release, finalFile.absolutePath)
                    if (autoTriggered) {
                        maybeTriggerInstallPrompt(release)
                    }
                } catch (cancelled: CancellationException) {
                    if (partFile.exists()) partFile.delete()
                    _state.value = UpdateUiState.Available(release)
                    throw cancelled
                } catch (httpError: UpdateHttpException) {
                    if (partFile.exists()) partFile.delete()
                    if (downloadCancelRequested || !currentCoroutineContext().isActive) {
                        _state.value = UpdateUiState.Available(release)
                    } else {
                        _state.value = UpdateUiState.Failed(
                            error = httpError.error,
                            detail = httpError.message,
                            release = release,
                        )
                    }
                } catch (error: Exception) {
                    if (partFile.exists()) partFile.delete()
                    if (downloadCancelRequested || !currentCoroutineContext().isActive) {
                        _state.value = UpdateUiState.Available(release)
                    } else {
                        _state.value = UpdateUiState.Failed(
                            error = UpdateError.DOWNLOAD_FAILED,
                            detail = error.message,
                            release = release,
                        )
                    }
                } finally {
                    if (activeDownloadConnection === connection) {
                        activeDownloadConnection = null
                    }
                    connection?.disconnect()
                    downloadCancelRequested = false
                    synchronized(jobLock) {
                        downloadJob = null
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        val active: Job
        val conn: HttpURLConnection?
        synchronized(jobLock) {
            active = downloadJob ?: return
            downloadCancelRequested = true
            conn = activeDownloadConnection
        }
        active.cancel()
        if (conn != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { conn.disconnect() }
            }
        }
    }

    fun onAutoDownloadEnabled() {
        val current = _state.value
        val candidate = when (current) {
            is UpdateUiState.Available -> current.release
            is UpdateUiState.Failed -> current.release?.takeIf {
                current.error == UpdateError.DOWNLOAD_FAILED || current.error == UpdateError.INVALID_APK
            }
            else -> null
        } ?: return
        if (candidate.apkUrl.isNotBlank()) {
            launchDownload(candidate, autoTriggered = true)
        }
    }

    suspend fun verifyForInstall(current: UpdateUiState.ReadyToInstall): File? = withContext(Dispatchers.IO) {
        if (_state.value !== current) return@withContext null
        val file = File(current.apkPath)
        if (file.isFile && apkValidator(file, current.release)) {
            return@withContext file.takeIf { _state.value === current }
        }
        if (_state.value === current) {
            file.delete()
            val fallback = if (current.release.apkUrl.isBlank()) UpdateUiState.Idle else UpdateUiState.Available(current.release)
            if (_state.compareAndSet(current, fallback)) {
                _installPromptRelease.value = null
            }
        }
        null
    }

    private fun fetchLatestRelease(refresh: Boolean): ReleaseInfo? {
        val snapshot = fetchMetadata(
            url = downloadPageUrl,
            connectTimeoutMs = PAGE_CONNECT_TIMEOUT_MS,
            readTimeoutMs = PAGE_READ_TIMEOUT_MS,
            accept = "text/html,application/xhtml+xml,*/*",
            validateInitial = urlPolicy::isAllowedPageUrl,
            cache = pageCache,
            refresh = refresh,
            parse = UpdateParser::parseDownloadPage,
        ) ?: return null

        val apiRelease = snapshot.apiUrl
            ?.takeIf(urlPolicy::isAllowedApiUrl)
            ?.let { apiUrl ->
                fetchMetadata(
                    url = apiUrl,
                    connectTimeoutMs = API_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = API_READ_TIMEOUT_MS,
                    accept = "application/vnd.github+json",
                    validateInitial = urlPolicy::isAllowedApiUrl,
                    cache = apiCache,
                    refresh = refresh,
                ) { json -> UpdateParser.parseGitHubReleaseJson(json, urlPolicy) }
            }

        val htmlVersion = UpdateParser.versionFromTag(snapshot.versionTag)
        val htmlRelease = if (htmlVersion != null) {
            val safeApk = snapshot.apkUrl?.takeIf(urlPolicy::isAllowedApkUrl).orEmpty()
            val safeRelease = snapshot.releaseUrl?.takeIf(urlPolicy::isAllowedRedirectUrl) ?: WEBSITE_URL
            ReleaseInfo(
                tag = snapshot.versionTag ?: htmlVersion.displayTag,
                version = htmlVersion,
                apkUrl = safeApk,
                releaseUrl = safeRelease,
                versionCode = snapshot.versionCode,
            )
        } else {
            null
        }

        return when {
            apiRelease == null -> htmlRelease
            htmlRelease == null -> apiRelease
            apiRelease.version > htmlRelease.version -> apiRelease
            htmlRelease.version > apiRelease.version -> htmlRelease
            htmlRelease.apkUrl.isNotBlank() && (htmlRelease.versionCode ?: 0) > (apiRelease.versionCode ?: 0) -> htmlRelease
            apiRelease.apkUrl.isNotBlank() -> apiRelease
            else -> htmlRelease
        }
    }

    private class MetadataCache<T : Any> {
        class Entry<T>(val url: String, val header: String, val validator: String, val value: T)
        var entry: Entry<T>? = null
    }

    private fun <T : Any> fetchMetadata(
        url: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        accept: String,
        validateInitial: (String) -> Boolean,
        cache: MetadataCache<T>,
        refresh: Boolean,
        parse: (String) -> T?,
    ): T? {
        val cached = cache.entry?.takeUnless { refresh }
        var connection: HttpURLConnection? = null
        return try {
            connection = openWithRedirects(
                initialUrl = url,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                accept = accept,
                validateInitial = validateInitial,
            ) {
                useCaches = false
                if (refresh) setRequestProperty("Cache-Control", "no-cache")
                if (cached != null && cached.url == this.url.toExternalForm()) {
                    setRequestProperty(cached.header, cached.validator)
                }
            }
            val resource = connection.url.toExternalForm()
            val noStore = connection.getHeaderField("Cache-Control").orEmpty().contains("no-store", true) ||
                connection.getHeaderField("Vary")?.trim() == "*"
            if (noStore) cache.entry = null
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return cached?.takeIf { it.url == resource }?.value
            }
            if (connection.responseCode !in 200..299) return null
            cache.entry = null
            if (connection.contentLengthLong > MAX_METADATA_BYTES) return null
            // Chunked and automatically decompressed responses may lack a meaningful Content-Length.
            val content = connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                val bytes = ByteArrayOutputStream(buffer.size)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > MAX_METADATA_BYTES) return null
                    bytes.write(buffer, 0, count)
                }
                bytes.toString(Charsets.UTF_8.name())
            }
            val value = parse(content) ?: return null
            if (!noStore) {
                val tag = connection.getHeaderField("ETag")
                val modified = connection.getHeaderField("Last-Modified")
                cache.entry = when {
                    !tag.isNullOrBlank() -> MetadataCache.Entry(resource, "If-None-Match", tag, value)
                    !modified.isNullOrBlank() -> MetadataCache.Entry(resource, "If-Modified-Since", modified, value)
                    else -> null
                }
            }
            value
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun openWithRedirects(
        initialUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        accept: String,
        validateInitial: (String) -> Boolean,
        configure: HttpURLConnection.() -> Unit = {},
    ): HttpURLConnection {
        if (!validateInitial(initialUrl)) {
            throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "Blocked URL: $initialUrl")
        }
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "MiniWindow-Updater/${BuildConfig.VERSION_NAME}")
                configure()
            }
            val code = try {
                connection.responseCode
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank() || hop >= MAX_REDIRECTS) {
                    throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "Invalid redirect")
                }
                val resolved = URL(URL(currentUrl), location).toString()
                if (!urlPolicy.isAllowedRedirectUrl(resolved)) {
                    throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "Blocked redirect: $resolved")
                }
                currentUrl = resolved
            } else {
                return connection
            }
        }
        throw UpdateHttpException(UpdateError.DOWNLOAD_FAILED, "Too many redirects")
    }

    private fun cachedApkFile(release: ReleaseInfo): File =
        File(updatesDir, "MiniWindow-${release.cacheKey}.apk")

    private fun cachedRelease(file: File): ReleaseInfo? {
        val fileName = file.name
        if (!fileName.startsWith("MiniWindow-") || !fileName.endsWith(".apk")) return null
        val raw = fileName.removePrefix("MiniWindow-").removeSuffix(".apk")
        val version = UpdateParser.versionFromTag(raw) ?: return null
        return ReleaseInfo(version.displayTag, version, "", WEBSITE_URL, file.length(), UpdateParser.buildFromTag(raw))
    }

    private fun clearCachedApks() {
        pruneOtherApks(keepName = null)
    }

    private fun pruneOtherApks(keepName: String?) {
        val files = updatesDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.endsWith(".part") || (file.name.endsWith(".apk") && file.name != keepName)) {
                file.delete()
            }
        }
    }

    private fun UpdateUiState.releaseOrNull(): ReleaseInfo? = when (this) {
        is UpdateUiState.Checking -> previousRelease
        is UpdateUiState.Available -> release
        is UpdateUiState.Downloading -> release
        is UpdateUiState.ReadyToInstall -> release
        is UpdateUiState.Failed -> release
        UpdateUiState.Idle,
        is UpdateUiState.UpToDate -> null
    }

    companion object {
        private const val MAX_METADATA_BYTES = 2 * 1024 * 1024
        const val AUTO_CHECK_COOLDOWN_MS = 30 * 60_000L
        private const val PAGE_CONNECT_TIMEOUT_MS = 8_000
        private const val PAGE_READ_TIMEOUT_MS = 10_000
        private const val API_CONNECT_TIMEOUT_MS = 4_000
        private const val API_READ_TIMEOUT_MS = 5_000
        private const val DOWNLOAD_CONNECT_TIMEOUT_MS = 10_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 20_000
        private const val PROGRESS_BYTE_STEP = 64L * 1024L
        private const val PROGRESS_TIME_STEP_MS = 100L
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

internal object AppUpdateManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var controller: AppUpdateController? = null

    private val fallbackState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    private val fallbackInstallPrompt = MutableStateFlow<ReleaseInfo?>(null)

    val state: StateFlow<UpdateUiState>
        get() = controller?.state ?: fallbackState

    val installPromptRelease: StateFlow<ReleaseInfo?>
        get() = controller?.installPromptRelease ?: fallbackInstallPrompt

    fun initialize(context: Context) {
        if (controller != null) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
        val created = AppUpdateController(
            currentVersionProvider = {
                AppVersion.parse(BuildConfig.VERSION_NAME) ?: AppVersion(listOf(0))
            },
            updatesDir = File(app.cacheDir, "updates"),
            autoCheckEnabled = { prefs.getBoolean(PrefKeys.AUTO_CHECK_UPDATE, true) },
            autoDownloadEnabled = { prefs.getBoolean(PrefKeys.AUTO_DOWNLOAD_UPDATE, false) },
            apkValidator = { file, release -> isValidUpdateApk(app, file, release) },
            scope = scope,
        )
        created.initialize()
        controller = created
    }

    fun checkForUpdates(manual: Boolean, force: Boolean = false) {
        controller?.checkForUpdates(manual = manual, force = force)
    }

    fun startDownload(release: ReleaseInfo) {
        controller?.startDownload(release)
    }

    fun cancelDownload() {
        controller?.cancelDownload()
    }

    fun onAutoDownloadEnabled() {
        controller?.onAutoDownloadEnabled()
    }

    fun dismissInstallPrompt() {
        controller?.dismissInstallPrompt()
        fallbackInstallPrompt.value = null
    }

    suspend fun installUpdate(context: Context): InstallLaunchResult {
        val current = state.value as? UpdateUiState.ReadyToInstall ?: return InstallLaunchResult.FAILED
        return try {
            var error = InstallLaunchResult.FAILED
            val intent = withContext(Dispatchers.IO) {
                val file = controller?.verifyForInstall(current)
                if (file == null) {
                    if (!File(current.apkPath).isFile) error = InstallLaunchResult.FILE_MISSING
                    return@withContext null
                }
                if (!context.packageManager.canRequestPackageInstalls()) {
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        "package:${context.packageName}".toUri(),
                    )
                } else {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.update.fileprovider", file)
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } ?: return error
            if (state.value !== current) return InstallLaunchResult.FAILED
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (intent.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) {
                InstallLaunchResult.PERMISSION_REQUIRED
            } else {
                InstallLaunchResult.LAUNCHED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            InstallLaunchResult.FAILED
        }
    }

    internal fun isValidUpdateApk(context: Context, file: File, release: ReleaseInfo? = null): Boolean {
        if (!file.isFile || file.length() <= 1024L) return false
        if (release != null && release.apkSizeBytes > 0 && file.length() != release.apkSizeBytes) return false
        val header = ByteArray(4)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(-1)
        if (read != 4 ||
            header[0] != 0x50.toByte() ||
            header[1] != 0x4B.toByte() ||
            header[2] != 0x03.toByte() ||
            header[3] != 0x04.toByte()
        ) {
            return false
        }
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val archive = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull() ?: return false
        if (archive.packageName != context.packageName) return false
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull() ?: return false
        if (archive.longVersionCode <= installed.longVersionCode) return false
        if (release != null) {
            val actual = AppVersion.parse(archive.versionName) ?: return false
            if (actual.compareTo(release.version) != 0) return false
            if (release.versionCode != null && archive.longVersionCode != release.versionCode) return false
        }
        val installedKeys = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val candidate = archive.signingInfo ?: return false
        val signingKeys = candidate.apkContentsSigners?.toSet().orEmpty()
        if (installedKeys.isEmpty() || signingKeys.isEmpty()) return false
        if (signingKeys == installedKeys) return true
        // Rotation is directional. The new APK must establish lineage from the currently
        // installed signer. A common ancestor or a subset of a multi-signer set is insufficient.
        return installedKeys.size == 1 && signingKeys.size == 1 &&
            candidate.signingCertificateHistory?.contains(installedKeys.single()) == true
    }
}
