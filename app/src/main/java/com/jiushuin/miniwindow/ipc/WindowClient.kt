package com.jiushuin.miniwindow.ipc

import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.IWindowHost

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
        val run: (IWindowHost, WindowOptions) -> Unit,
        val done: () -> Unit,
    ) : Runnable {
        val expires = SystemClock.uptimeMillis() + 1500L
        override fun run() {
            if (pending.remove(this)) {
                if (pending.isEmpty()) worker.removeCallbacks(retry)
                done()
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
                worker.removeCallbacks(retry)
                if (synchronizeNow() != null) {
                    runtimeBuild = runCatching { link.remote.versionCode }.getOrNull()?.takeIf { it > 0 }
                    Log.i("MiniWindow", "Service connected, app=${BuildConfig.VERSION_CODE}, runtime=$runtimeBuild")
                    app.isRunning.postValue(true)
                    while (pending.isNotEmpty() && current != null) {
                        val next = pending.removeFirst()
                        worker.removeCallbacks(next)
                        execute(next)
                    }
                }
            }.onFailure { Log.w("MiniWindow", "Service handshake failed", it) }
        }
    }

    fun synchronize() { worker.post { synchronizeNow() } }

    private fun synchronizeNow(): WindowOptions? {
        val service = current?.remote ?: return null
        val options = with(app.settings) {
            WindowOptions(
                getInt(PrefKeys.WINDOW_DPI, 0), getInt(PrefKeys.PORTRAIT_WIDTH_PCT, 75),
                getInt(PrefKeys.LANDSCAPE_WIDTH_PCT, 90), getInt(PrefKeys.MINI_SCALE_PCT, 20),
                getInt(PrefKeys.BACKDROP_DIM_PCT, 0), getBoolean(PrefKeys.LOCK_ROTATION, false),
                getInt(PrefKeys.WINDOW_LIMIT, 4),
            ).normalized()
        }
        if (sent == options) return options
        return runCatching {
            with(options) { service.updateConfig(dpi, portrait, landscape, miniature, dim, manualRotation, limit) }
            sent = options
            options
        }.getOrElse {
            disconnect()
            null
        }
    }

    fun enqueue(done: () -> Unit = {}, command: (IWindowHost, WindowOptions) -> Unit) {
        val job = Command(command, done)
        worker.post {
            when {
                SystemClock.uptimeMillis() >= job.expires -> job.done()
                current?.binder?.isBinderAlive == true -> execute(job)
                pending.size >= 32 -> job.done()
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
        try {
            if (SystemClock.uptimeMillis() >= job.expires) return
            val service = current?.remote ?: return
            val options = synchronizeNow() ?: return
            job.run(service, options)
        } catch (failed: Exception) {
            if (current?.binder?.isBinderAlive != true) disconnect()
            Log.w("MiniWindow", "Service command failed", failed)
        } finally {
            job.done()
        }
    }

    fun collapseStatusBarPanel() = enqueue { service, _ -> service.collapseStatusBarPanel() }
    fun resetWindowPreferences() = enqueue { service, _ -> service.resetWindowPreferences() }
}
