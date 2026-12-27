package com.jiushuin.miniwindow.host.hook

import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import de.robv.android.xposed.XposedHelpers
import com.jiushuin.miniwindow.ipc.IWindowHost

/** Shared by the launcher and SystemUI hooks, with one cache per process. */
internal object ShellLink {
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
            request.writeInterfaceToken(HookSystem.TOKEN)
            if (!service.transact(HookSystem.CODE, request, response, 0)) return null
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
