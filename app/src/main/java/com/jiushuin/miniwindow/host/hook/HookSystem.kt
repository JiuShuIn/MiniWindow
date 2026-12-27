package com.jiushuin.miniwindow.host.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Parcel
import android.os.Process
import de.robv.android.xposed.XC_MethodHook
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.host.runtime.AndroidHost
import com.jiushuin.miniwindow.host.runtime.WindowEndpoint
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import com.jiushuin.miniwindow.host.hook.HostLog

internal object HookSystem {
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
        val context = AndroidHost.systemContext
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
                    val payload = Bundle().apply { putBinder("binder", WindowEndpoint) }
                    context.contentResolver.call(AUTHORITY, "connect", null, payload)
                }.onFailure { HostLog.w("Window app handshake failed", it) }
            }
        }, IntentFilter(WindowClient.CONNECT), WindowClient.PERMISSION, delivery, Context.RECEIVER_EXPORTED)
        HostLog.i("Runtime ready ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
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
                reply.writeStrongBinder(WindowEndpoint)
                call.result = true
            }
        }
    }
}
