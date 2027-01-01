package com.jiushuin.miniwindow.ipc

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.data.windowOptions
import com.jiushuin.miniwindow.platform.AppLocale
import com.jiushuin.miniwindow.platform.profileId

/** SENT means the Binder call returned, never that an application has drawn a frame. */
internal enum class DispatchResult { SENT, INVALID_TARGET, TIMED_OUT, QUEUE_FULL, FAILED }

/** All IPC and connection changes run in order on one sleeping message queue. */
internal object WindowClient {
    const val CONNECT = BuildConfig.APPLICATION_ID + ".CONNECT"
    const val PERMISSION = BuildConfig.APPLICATION_ID + ".permission.CONNECT"
    private val worker by lazy {
        Handler(HandlerThread("MiniWindow-Client").apply { start() }.looper)
    }
    private lateinit var app: MiniWindowApplication
    private var earlyEndpoint: IBinder? = null
    @Volatile var runtimeBuild: Int? = null
        private set
    private var current: Link? = null
    private var requestedAt = -3000L
    private var sent: WindowOptions? = null
    private var sentLanguage: String? = null
    @Volatile private var settingsChanged = true
    private val pending = ArrayDeque<Command>()
    private val retry = Runnable {
        if (current == null && pending.isNotEmpty()) request()
    }

    private class Link(val binder: IBinder) : IBinder.DeathRecipient {
        val remote = IWindowHost.Stub.asInterface(binder)
        override fun binderDied() {
            worker.post { if (current === this) disconnect() }
        }
    }

    private class Command(
        val run: (IWindowHost, WindowOptions) -> DispatchResult,
        val done: (DispatchResult) -> Unit,
    ) : Runnable {
        val expires = SystemClock.uptimeMillis() + 1500L
        fun finish(result: DispatchResult) {
            runCatching { done(result) }.onFailure { Log.w("MiniWindow", "Completion callback failed", it) }
        }
        override fun run() {
            if (pending.remove(this)) {
                if (pending.isEmpty()) worker.removeCallbacks(retry)
                finish(DispatchResult.TIMED_OUT)
            }
        }
    }

    @Synchronized fun initialize(application: MiniWindowApplication) {
        app = application
        val ready = earlyEndpoint
        earlyEndpoint = null
        if (ready != null) accept(ready) else refresh()
    }

    fun refresh() {
        worker.post {
            if (current?.binder?.isBinderAlive != true) {
                disconnect()
                request()
            } else synchronizeNow()
        }
    }

    private fun request() {
        val now = SystemClock.uptimeMillis()
        if (now - requestedAt < 1000L) return
        requestedAt = now
        runCatching { app.sendBroadcast(Intent(CONNECT).setPackage("android")) }
            .onFailure { Log.w("MiniWindow", "Service discovery failed", it) }
    }

    private fun disconnect() {
        current?.let { runCatching { it.binder.unlinkToDeath(it, 0) } }
        current = null
        runtimeBuild = null
        sent = null
        sentLanguage = null
        app.isRunning.postValue(false)
    }

    @Synchronized fun accept(binder: IBinder) {
        // Content providers may receive the system handle before Application.onCreate.
        if (!::app.isInitialized) {
            earlyEndpoint = binder
            return
        }
        worker.post {
            if (current?.binder === binder) return@post
            val link = Link(binder)
            runCatching {
                if (!link.remote.isServiceReady) return@post
                binder.linkToDeath(link, 0)
                disconnect()
                current = link
                if (synchronizeNow() != null) {
                    runtimeBuild = runCatching { link.remote.versionCode }.getOrNull()?.takeIf { it > 0 }
                    Log.i("MiniWindow", "Service connected, app=${BuildConfig.VERSION_CODE}, expectedKernel=${BuildConfig.KERNEL_VERSION_CODE}, runtime=$runtimeBuild")
                    app.isRunning.postValue(true)
                    while (pending.isNotEmpty() && current != null) {
                        val next = pending.removeFirst()
                        worker.removeCallbacks(next)
                        execute(next)
                    }
                    // Keep discovery queued if the endpoint died during sync or a queued command.
                    if (current != null) worker.removeCallbacks(retry)
                }
            }.onFailure { Log.w("MiniWindow", "Service handshake failed", it) }
        }
    }

    fun invalidateSettings() { settingsChanged = true }
    fun synchronize() { worker.post { synchronizeNow() } }

    private fun synchronizeNow(): WindowOptions? {
        val service = current?.remote ?: return null
        val language = AppLocale.current(app).tag
        if (!settingsChanged && sentLanguage == language) sent?.let { return it }
        settingsChanged = false
        val options = app.settings.windowOptions()
        val previous = sent
        val configDirty = previous != options
        val langDirty = sentLanguage != language
        if (!configDirty && !langDirty) return options
        return runCatching {
            if (configDirty) {
                if (previous == null || previous.limit != options.limit || !options.sameLayoutAs(previous)) with(options) {
                    service.updateConfig(dpi, portrait, landscape, miniature, dim, false, limit)
                }
                if (previous == null || !options.sameFrameRatesAs(previous)) with(options) {
                    runCatching {
                        service.updateFrameRateConfig(focusedFps, unfocusedFps, miniFps)
                    }.onFailure { failure ->
                        if (current?.binder?.isBinderAlive != true) throw failure
                        Log.w("MiniWindow", "Frame rate sync unsupported by active runtime", failure)
                    }
                }
                if (previous == null || previous.alwaysShowRotate != options.alwaysShowRotate) {
                    runCatching {
                        service.updateAlwaysShowRotate(options.alwaysShowRotate)
                    }.onFailure { failure ->
                        if (current?.binder?.isBinderAlive != true) throw failure
                        Log.w("MiniWindow", "Rotate menu sync unsupported by active runtime", failure)
                    }
                }
                sent = options
            }
            if (langDirty) {
                runCatching {
                    service.updateAppLanguage(language)
                }.onFailure { failure ->
                    if (current?.binder?.isBinderAlive != true) throw failure
                    Log.w("MiniWindow", "Language sync unsupported by active runtime", failure)
                }
                sentLanguage = language
            }
            options
        }.getOrElse {
            disconnect()
            null
        }
    }

    private fun enqueue(
        done: (DispatchResult) -> Unit,
        command: (IWindowHost, WindowOptions) -> DispatchResult,
    ) {
        val job = Command(command, done)
        worker.post {
            when {
                SystemClock.uptimeMillis() >= job.expires -> job.finish(DispatchResult.TIMED_OUT)
                current?.binder?.isBinderAlive == true -> execute(job)
                pending.size >= 32 -> job.finish(DispatchResult.QUEUE_FULL)
                else -> {
                    if (current != null) disconnect()
                    pending.addLast(job)
                    worker.postAtTime(job, job.expires)
                    request()
                    // A request made just before systemReady can go unanswered. One retry
                    // covers the outstanding batch. There is no idle discovery timer.
                    if (!worker.hasCallbacks(retry)) worker.postAtTime(retry, requestedAt + 1000L)
                }
            }
        }
    }

    private fun execute(job: Command) {
        if (SystemClock.uptimeMillis() >= job.expires) return job.finish(DispatchResult.TIMED_OUT)
        val result = try {
            val service = current?.remote
            val options = synchronizeNow()
            if (service == null || options == null) DispatchResult.FAILED else job.run(service, options)
        } catch (failed: Exception) {
            if (current?.binder?.isBinderAlive != true) disconnect()
            Log.w("MiniWindow", "Service command failed", failed)
            DispatchResult.FAILED
        }
        job.finish(result)
    }

    fun openWindow(request: WindowOpenRequest, done: (DispatchResult) -> Unit = {}) = dispatchOpen(done) {
        if (!request.valid) return@dispatchOpen null
        val target = request.component
        if (target == null) {
            // Task-only requests are restricted to the current profile.
            request.takeIf { it.userId == Process.myUserHandle().profileId() }
        } else {
            val resolved = app.launchableComponent(target, request.userId, request.taskId > 0)
            if (resolved == null) null else if (resolved == target) request else request.copy(component = resolved)
        }
    }

    fun openWindow(pkg: String, userId: Int, done: (DispatchResult) -> Unit) = dispatchOpen(done) {
        app.launcherComponent(pkg, userId)?.let { WindowOpenRequest(it, userId) }
    }

    private fun dispatchOpen(done: (DispatchResult) -> Unit, resolve: () -> WindowOpenRequest?) =
        enqueue(done) { remote, settings ->
            val request = resolve() ?: return@enqueue DispatchResult.INVALID_TARGET
            with(request) {
                with(settings) {
                    when {
                        mini -> remote.createMiniWindow(component, userId, taskId, dpi, portrait,
                            landscape, miniature, dim, false)
                        preferLandscape != null -> remote.launchFromSwipeGesture(component, userId,
                            taskId, x, y, preferLandscape)
                        else -> remote.createWindow(component, userId, taskId, dpi, portrait,
                            landscape, miniature, dim, false, x, y)
                    }
                }
            }
            DispatchResult.SENT
        }

    fun closeWindow(display: Int, done: (DispatchResult) -> Unit) = enqueue(done) { service, _ ->
        if (display < 0) service.destroyAllWindows() else service.destroyWindow(display)
        DispatchResult.SENT
    }

    fun resetWindowPreferences(done: (DispatchResult) -> Unit = {}) = enqueue(done) { service, _ ->
        service.resetWindowPreferences()
        DispatchResult.SENT
    }
}

private fun Context.profile(user: Int) =
    getSystemService(UserManager::class.java).userProfiles.firstOrNull { it.profileId() == user }

internal fun Context.launcherComponent(pkg: String, user: Int): ComponentName? {
    if (pkg.isBlank() || user < 0) return null
    val profile = profile(user) ?: return null
    return getSystemService(LauncherApps::class.java).getActivityList(pkg, profile).firstOrNull()?.componentName
}

/**
 * External shortcuts go through ordinary app visibility. A recent task can name
 * a private detail activity, but a fresh start must use its public front door.
 * Called on the client queue, never on the touch thread.
 */
internal fun Context.launchableComponent(
    requested: ComponentName, user: Int, recent: Boolean
): ComponentName? {
    if (requested.packageName.isBlank() || requested.className.isBlank() || user < 0) return null
    val profile = profile(user) ?: return null
    if (profile == Process.myUserHandle()) {
        val info = runCatching {
            packageManager.getActivityInfo(requested, PackageManager.ComponentInfoFlags.of(0L))
        }.getOrNull()
        if (info != null && info.enabled && info.applicationInfo.enabled && info.exported &&
            info.permission.isNullOrEmpty()) return requested
    }
    val candidates = runCatching {
        getSystemService(LauncherApps::class.java).getActivityList(requested.packageName, profile)
    }.getOrNull() ?: return null
    if (candidates.any { it.componentName == requested }) return requested
    return if (recent) candidates.firstOrNull()?.componentName else null
}

/** Receives the system_server window service binder handle. */
class RuntimeHandshakeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.SYSTEM_UID || callingPackage != "android") return null
        if (method != "connect") return null
        val endpoint = extras?.getBinder("binder") ?: return null
        WindowClient.accept(endpoint)
        return Bundle.EMPTY
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
