package com.jiushuin.miniwindow.host.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.host.runtime.AndroidHostServices
import com.jiushuin.miniwindow.host.runtime.WindowHostBinder
import com.jiushuin.miniwindow.host.runtime.WindowRuntime

internal object SystemServerHook {
    const val CODE = 0x4D574E44
    const val TOKEN = BuildConfig.APPLICATION_ID + ".BRIDGE"
    private const val AUTHORITY = BuildConfig.APPLICATION_ID + ".runtime.handshake"
    @Volatile private var shells = emptySet<Int>()
    @Volatile private var owner = -1

    fun init() {
        val ams = loadClass("com.android.server.am.ActivityManagerService")
        val startup = mutableListOf<XC_MethodHook.Unhook>()
        startup += methods(ams, "systemReady").observeAll {
            after { call ->
                if (!WindowRuntime.ready) attach(call.thisObject)
                if (WindowRuntime.ready) startup.forEach { it.unhook() }
            }
        }
        install("shell transport") { installShellTransport() }
    }

    private fun attach(ams: Any) {
        WindowRuntime.systemReady(ams)
        val context = AndroidHostServices.systemContext
        val manager = context.packageManager
        fun uid(name: String) = runCatching { manager.getPackageUid(name, 0) }.getOrNull()?.takeIf { it > 0 }
        shells = (supportedLaunchers + "com.android.systemui").mapNotNull(::uid).toSet()
        owner = uid(BuildConfig.APPLICATION_ID) ?: -1
        val delivery = Handler(HandlerThread("MiniWindow-Link", Process.THREAD_PRIORITY_BACKGROUND).apply {
            start()
        }.looper)
        // The sender must hold the signature permission. The receiver supplies no
        // caller-controlled arguments or URI to system_server.
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != WindowClient.CONNECT) return
                owner = uid(BuildConfig.APPLICATION_ID) ?: return
                runCatching {
                    val payload = Bundle().apply { putBinder("binder", WindowHostBinder) }
                    context.contentResolver.call(AUTHORITY, "connect", null, payload)
                }.onFailure { HostLog.w("Window app handshake failed", it) }
            }
        }, IntentFilter(WindowClient.CONNECT), WindowClient.PERMISSION, delivery, Context.RECEIVER_EXPORTED)
        HostLog.i("Runtime ready ${BuildConfig.VERSION_NAME} (app=${BuildConfig.VERSION_CODE}, kernel=${BuildConfig.KERNEL_VERSION_CODE})")
    }

    fun trusted(uid: Int): Boolean =
        uid == Process.SYSTEM_UID || (uid > 0 && (uid == owner || uid in shells))

    private fun installShellTransport() {
        val stub = loadClass("com.android.internal.statusbar.IStatusBarService\$Stub")
        methods(stub, "onTransact", 4).single().observe {
            before { call ->
                if (call.args[0] != CODE || !WindowRuntime.ready) return@before
                val uid = Binder.getCallingUid()
                if (uid != Process.SYSTEM_UID && uid !in shells) return@before
                val reply = call.args[2] as? Parcel ?: return@before
                val input = call.args[1] as? Parcel ?: return@before
                input.enforceInterface(TOKEN)
                reply.writeNoException()
                reply.writeStrongBinder(WindowHostBinder)
                call.result = true
            }
        }
    }
}

/** Shared by the launcher and SystemUI hooks, with one cache per process. */
internal object ShellWindowConnection {
    @Volatile private var handle: IWindowHost? = null
    private var retryAt = 0L
    fun peek(): IWindowHost? = handle?.takeIf { it.asBinder().isBinderAlive }

    fun connect(): IWindowHost? = peek() ?: synchronized(this) {
        peek()?.let { return it }
        val now = SystemClock.uptimeMillis()
        if (now < retryAt) return null
        retryAt = now + 1000L
        val request = Parcel.obtain()
        val response = Parcel.obtain()
        try {
            val service = XposedHelpers.callStaticMethod(loadClass("android.os.ServiceManager"),
                "getService", "statusbar") as? IBinder ?: return null
            request.writeInterfaceToken(SystemServerHook.TOKEN)
            if (!service.transact(SystemServerHook.CODE, request, response, 0)) return null
            response.readException()
            val endpoint = response.readStrongBinder() ?: return null
            endpoint.linkToDeath({
                synchronized(this) {
                    if (handle?.asBinder() === endpoint) handle = null
                }
            }, 0)
            IWindowHost.Stub.asInterface(endpoint).also { handle = it }
        } catch (_: Throwable) {
            null
        } finally {
            request.recycle()
            response.recycle()
        }
    }
}
