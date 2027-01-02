package com.jiushuin.miniwindow.update

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.data.PrefKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

internal const val REMOTE_NOTICE_URL = "$WEBSITE_URL/app/notice.json"

internal enum class NoticeTone {
    RELEASE,
    INFO,
    WARNING,
    MINIMAL,
}

internal data class LocalizedNoticeText(
    val zh: String,
    val en: String,
) {
    val isNotBlank: Boolean
        get() = zh.isNotBlank() || en.isNotBlank()

    fun resolve(isChinese: Boolean): String = if (isChinese) {
        zh.ifBlank { en }
    } else {
        en.ifBlank { zh }
    }
}

internal sealed interface NoticeAction {
    data class Route(val key: String) : NoticeAction
    data class Url(val url: String) : NoticeAction
}

internal data class RemoteNoticeAction(
    val label: LocalizedNoticeText,
    val target: NoticeAction,
)

internal data class RemoteNotice(
    val id: String,
    val tone: NoticeTone,
    val dismissible: Boolean,
    val minVersionCode: Long?,
    val maxVersionCode: Long?,
    val expiresAtMs: Long?,
    val badge: LocalizedNoticeText?,
    val title: LocalizedNoticeText,
    val body: LocalizedNoticeText?,
    val action: RemoteNoticeAction?,
) {
    fun isEligible(versionCode: Long, nowMs: Long, dismissedIds: Set<String>): Boolean {
        if (id in dismissedIds) return false
        if (minVersionCode != null && versionCode < minVersionCode) return false
        if (maxVersionCode != null && versionCode > maxVersionCode) return false
        if (expiresAtMs != null && nowMs >= expiresAtMs) return false
        return true
    }
}

internal sealed interface NoticeParseOutcome {
    data object Disabled : NoticeParseOutcome
    data object Invalid : NoticeParseOutcome
    data class Active(val notice: RemoteNotice) : NoticeParseOutcome
}

internal object RemoteNoticeParser {
    private val ALLOWED_ROUTES = setOf(
        "about",
        "layout",
        "fps",
        "sidebar",
        "appearance",
        "guide",
        "permissions",
    )

    fun parse(
        json: String,
        urlPolicy: UpdateUrlPolicy = UpdateUrlPolicy.DEFAULT,
    ): NoticeParseOutcome {
        return try {
            val root = MiniJsonReader(json).parseValue() as? Map<*, *> ?: return NoticeParseOutcome.Invalid
            val enabled = root["enabled"]
            if (enabled == false) return NoticeParseOutcome.Disabled
            if (enabled != true) return NoticeParseOutcome.Invalid

            val id = (root["id"] as? String)?.trim().orEmpty()
            if (id.isEmpty() || '\n' in id || '\r' in id) return NoticeParseOutcome.Invalid

            val title = parseLocalized(root["title"])?.takeIf { it.isNotBlank }
                ?: return NoticeParseOutcome.Invalid
            val body = parseLocalized(root["body"])?.takeIf { it.isNotBlank }
            val badge = parseLocalized(root["badge"])?.takeIf { it.isNotBlank }

            val tone = when ((root["tone"] as? String)?.trim()?.lowercase()) {
                "release" -> NoticeTone.RELEASE
                "warning" -> NoticeTone.WARNING
                "minimal" -> NoticeTone.MINIMAL
                else -> NoticeTone.INFO
            }
            val dismissible = (root["dismissible"] as? Boolean) ?: true
            val minVersionCode = parsePositiveLong(root["minVersionCode"])
            val maxVersionCode = parsePositiveLong(root["maxVersionCode"])
            if (minVersionCode != null && maxVersionCode != null && minVersionCode > maxVersionCode) {
                return NoticeParseOutcome.Invalid
            }
            val expiresAtRaw = (root["expiresAt"] as String?)?.trim().orEmpty()
            val expiresAtMs = if (expiresAtRaw.isEmpty()) {
                null
            } else {
                Instant.parse(expiresAtRaw).toEpochMilli()
            }

            val action = parseAction(root["action"], urlPolicy)

            NoticeParseOutcome.Active(
                RemoteNotice(
                    id = id,
                    tone = tone,
                    dismissible = dismissible,
                    minVersionCode = minVersionCode,
                    maxVersionCode = maxVersionCode,
                    expiresAtMs = expiresAtMs,
                    badge = badge,
                    title = title,
                    body = body,
                    action = action,
                )
            )
        } catch (_: Exception) {
            NoticeParseOutcome.Invalid
        }
    }

    private fun parseLocalized(raw: Any?): LocalizedNoticeText? = when (raw) {
        is String -> raw.trim().let { LocalizedNoticeText(zh = it, en = it) }
        is Map<*, *> -> {
            val zh = (raw["zh"] as? String)?.trim().orEmpty()
            val en = (raw["en"] as? String)?.trim().orEmpty()
            LocalizedNoticeText(zh = zh, en = en)
        }
        else -> null
    }

    private fun parsePositiveLong(raw: Any?): Long? {
        val value = when (raw) {
            null -> return null
            is Long -> raw
            is String -> raw.trim().ifEmpty { return null }.toLong()
            else -> error("Expected a version code")
        }
        require(value >= 0L)
        // The published notice format uses zero for an unbounded version.
        return value.takeIf { it > 0L }
    }

    private fun parseAction(raw: Any?, urlPolicy: UpdateUrlPolicy): RemoteNoticeAction? {
        val map = raw as? Map<*, *> ?: return null
        val label = parseLocalized(map["label"])?.takeIf { it.isNotBlank } ?: return null
        val type = (map["type"] as? String)?.trim()?.lowercase() ?: return null
        val target = (map["target"] as? String)?.trim().orEmpty()
        if (target.isEmpty()) return null
        val actionTarget = when (type) {
            "route" -> target.lowercase().takeIf { it in ALLOWED_ROUTES }?.let(NoticeAction::Route)
            "url" -> target.takeIf(urlPolicy::isAllowedRedirectUrl)?.let(NoticeAction::Url)
            else -> null
        } ?: return null
        return RemoteNoticeAction(label = label, target = actionTarget)
    }
}

internal interface NoticeStorage {
    val cachedJson: String?
    val cachedEtag: String?
    fun saveCache(json: String, etag: String?)
    fun dismissedIds(): Set<String>
    fun addDismissedId(id: String)
    fun clearCache()
}

private class SharedPreferencesNoticeStorage(
    private val prefs: SharedPreferences,
) : NoticeStorage {
    override val cachedJson: String?
        get() = prefs.getString(PrefKeys.REMOTE_NOTICE_CACHE_JSON, null)

    override val cachedEtag: String?
        get() = prefs.getString(PrefKeys.REMOTE_NOTICE_ETAG, null)

    override fun saveCache(json: String, etag: String?) {
        prefs.edit {
            putString(PrefKeys.REMOTE_NOTICE_CACHE_JSON, json)
            putString(PrefKeys.REMOTE_NOTICE_ETAG, etag)
        }
    }

    override fun dismissedIds(): Set<String> = readOrderedDismissedIds().toSet()

    override fun addDismissedId(id: String) {
        val clean = id.trim()
        if (clean.isEmpty() || '\n' in clean || '\r' in clean) return
        val next = readOrderedDismissedIds().filterNot { it == clean }.toMutableList()
        next.add(clean)
        val trimmed = if (next.size > MAX_DISMISSED_IDS) {
            next.subList(next.size - MAX_DISMISSED_IDS, next.size)
        } else {
            next
        }
        prefs.edit {
            putString(PrefKeys.REMOTE_NOTICE_DISMISSED_IDS, trimmed.joinToString("\n"))
        }
    }

    override fun clearCache() {
        prefs.edit {
            remove(PrefKeys.REMOTE_NOTICE_CACHE_JSON)
            remove(PrefKeys.REMOTE_NOTICE_ETAG)
        }
    }

    private fun readOrderedDismissedIds(): List<String> {
        val raw = prefs.getString(PrefKeys.REMOTE_NOTICE_DISMISSED_IDS, null).orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split('\n').map(String::trim).filter(String::isNotEmpty)
    }

    companion object {
        private const val MAX_DISMISSED_IDS = 50
    }
}

internal class RemoteNoticeController(
    private val noticeUrl: String = REMOTE_NOTICE_URL,
    private val urlPolicy: UpdateUrlPolicy = UpdateUrlPolicy.DEFAULT,
    private val currentVersionCodeProvider: () -> Long,
    private val storage: NoticeStorage,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope,
) {
    private val _notice = MutableStateFlow<RemoteNotice?>(null)
    val notice: StateFlow<RemoteNotice?> = _notice.asStateFlow()

    private val lock = Any()
    private var refreshJob: Job? = null
    private var expiryJob: Job? = null
    private var lastFetchAtMs: Long? = null

    fun loadCached(owner: Job? = null) {
        val cached = storage.cachedJson
        val parsed = cached?.let { RemoteNoticeParser.parse(it, urlPolicy) }
        synchronized(lock) {
            if (owner?.isActive == false) return
            if (parsed is NoticeParseOutcome.Active) publishLocked(parsed.notice)
            else if (cached != null || storage.cachedEtag != null) clearLocked()
        }
    }

    fun refresh(force: Boolean = false): Job? = synchronized(lock) {
        refreshJob?.takeIf { it.isActive }?.let { return it }
        val now = clockMs()
        val last = lastFetchAtMs
        if (_notice.value?.expiresAtMs?.let { now >= it } == true) clearLocked()
        if (!force && last != null && now - last in 0 until COOLDOWN_MS) return null
        lastFetchAtMs = now
        scope.launch(Dispatchers.IO) {
            // Restore once on the IO worker before the network request. A warm resume
            // only checks the in-memory timestamp and never reparses the cache.
            if (last == null) loadCached(coroutineContext.job)
            if (!isActive) return@launch
            val response = fetchOnce() ?: return@launch
            val parsed = response.body?.let { RemoteNoticeParser.parse(it, urlPolicy) }
            synchronized(lock) {
                if (!isActive) return@launch
                applyResponseLocked(response, parsed)
            }
        }.also { refreshJob = it }
    }

    fun dismiss(id: String): Unit = synchronized(lock) {
        val current = _notice.value ?: return
        if (current.id != id || !current.dismissible) return
        storage.addDismissedId(id)
        hideLocked()
    }

    private fun hideLocked() {
        expiryJob?.cancel()
        expiryJob = null
        _notice.value = null
    }

    private fun clearLocked() {
        storage.clearCache()
        hideLocked()
    }

    private fun publishLocked(item: RemoteNotice, response: Response? = null) {
        val now = clockMs()
        val expires = item.expiresAtMs
        if (expires != null && expires <= now) return clearLocked()
        if (response?.body != null) storage.saveCache(response.body, response.etag)
        if (!item.isEligible(currentVersionCodeProvider(), now, storage.dismissedIds())) return hideLocked()
        expiryJob?.cancel()
        _notice.value = item
        expiryJob = if (expires == null) null else scope.launch {
            delay(expires - now)
            synchronized(lock) {
                if (isActive && _notice.value == item && clockMs() >= expires) clearLocked()
            }
        }
    }

    private fun applyResponseLocked(response: Response, parsed: NoticeParseOutcome?) {
        when (parsed) {
            is NoticeParseOutcome.Active -> publishLocked(parsed.notice, response)
            null, NoticeParseOutcome.Disabled -> clearLocked()
            NoticeParseOutcome.Invalid -> Unit // Keep the last valid notice.
        }
    }

    // A missing response keeps the cache. A response without a body withdraws it.
    private data class Response(val body: String?, val etag: String? = null)

    private fun fetchOnce(): Response? {
        var connection: HttpURLConnection? = null
        return try {
            connection = openWithRedirects(noticeUrl, storage.cachedEtag)
            when (connection.responseCode) {
                HttpURLConnection.HTTP_NO_CONTENT,
                HttpURLConnection.HTTP_NOT_FOUND,
                HttpURLConnection.HTTP_GONE -> Response(null)
                HttpURLConnection.HTTP_OK -> {
                    val body = readBoundedUtf8(connection) ?: return null
                    val etag = connection.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    Response(body, etag)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun openWithRedirects(initialUrl: String, etag: String?): HttpURLConnection {
        require(urlPolicy.isAllowedPageUrl(initialUrl)) { "Blocked notice URL: $initialUrl" }
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "MiniWindow-Notice/${BuildConfig.VERSION_NAME}")
                if (!etag.isNullOrBlank()) {
                    setRequestProperty("If-None-Match", etag)
                }
            }
            val location = try {
                if (connection.responseCode !in REDIRECT_CODES) return connection
                connection.getHeaderField("Location")
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
            connection.disconnect()
            require(!location.isNullOrBlank() && hop < MAX_REDIRECTS) { "Invalid notice redirect" }
            val resolved = URL(URL(currentUrl), location).toString()
            require(urlPolicy.isAllowedRedirectUrl(resolved)) { "Blocked notice redirect: $resolved" }
            currentUrl = resolved
        }
        error("Too many notice redirects")
    }

    private fun readBoundedUtf8(connection: HttpURLConnection): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        connection.inputStream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size() + read > MAX_BODY_BYTES) return null
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    companion object {
        internal const val COOLDOWN_MS = 10 * 60 * 1000L
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val MAX_BODY_BYTES = 32 * 1024
        private const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

internal object RemoteNoticeManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var controller: RemoteNoticeController? = null
    private val fallbackNotice = MutableStateFlow<RemoteNotice?>(null)

    val notice: StateFlow<RemoteNotice?>
        get() = controller?.notice ?: fallbackNotice

    fun initialize(context: Context) {
        if (controller != null) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
        val created = RemoteNoticeController(
            currentVersionCodeProvider = { BuildConfig.VERSION_CODE.toLong() },
            storage = SharedPreferencesNoticeStorage(prefs),
            scope = scope,
        )
        controller = created
    }

    fun refresh(force: Boolean = false) {
        controller?.refresh(force = force)
    }

    fun dismiss(id: String) {
        controller?.dismiss(id)
    }
}
