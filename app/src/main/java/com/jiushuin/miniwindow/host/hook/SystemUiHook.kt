package com.jiushuin.miniwindow.host.hook

import android.content.Context
import android.graphics.Point
import android.graphics.Region
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import android.view.Display
import android.view.MotionEvent
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.core.WindowPresence
import com.jiushuin.miniwindow.feature.notification.NotificationBridgeService
import com.jiushuin.miniwindow.ipc.IWindowHost
import com.jiushuin.miniwindow.ipc.IWindowPresence
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Field

object SystemUiHook {
    private const val TAG = "SystemUiHook"

    private class Presence(val remote: IWindowHost) : IWindowPresence.Stub() {
        private val state = WindowPresence()
        private val supported = runCatching {
            remote.observeWindows(this).also(state::receive) >= 0L
        }.getOrDefault(false)

        override fun changed(revision: Long) { state.receive(revision) }
        val shouldRoute get() = !supported || state.active
    }

    @Volatile private var watching: Presence? = null

    private fun activeEndpoint(): IWindowHost? {
        val service = ShellWindowConnection.connect() ?: return null
        val source = watching?.takeIf { it.remote === service }
            ?: Presence(service).also { watching = it }
        return if (source.shouldRoute) service else null
    }

    private class SavedExcludeState(
        val mainRegion: Region?,
        val mainCopy: Region?,
        val displayRegion: Region?,
        val displayCopy: Region?
    )

    private val savedExcludeLocal = ThreadLocal<SavedExcludeState?>()

    @Volatile
    private var interceptingCurrentEdgeGesture = false

    @Volatile private var mDisplaySizeField: Field? = null
    @Volatile private var mExcludeRegionField: Field? = null
    @Volatile private var mDisplayHandlersField: Field? = null
    @Volatile private var dhExcludeRegionField: Field? = null

    private fun findField(cls: Class<*>, name: String): Field? {
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            val f = runCatching { c.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (f != null) return f
            c = c.superclass
        }
        return null
    }

    fun init() {
        install("shell layout") {
            val type = loadClass("com.android.wm.shell.common.DisplayLayout")
            type.getDeclaredMethod("set", type).observe {
                before { call ->
                    // Ignore an empty layout after a display goes away, without
                    // leaking a stale layout from an unrelated display.
                    if (call.args[0] == null) call.result = null
                }
            }
        }
        install("edge back") { hookEdgeBackGesture() }
        install("bridged notification icons") { hookBridgedNotificationIcons() }
    }

    private fun readBridgedSource(sbn: StatusBarNotification?): Triple<String, Int, Boolean>? {
        if (sbn == null || sbn.packageName != BuildConfig.APPLICATION_ID) return null
        val extras = sbn.notification?.extras ?: return null
        val sourcePkg = extras.getString(NotificationBridgeService.EXTRA_SOURCE_PACKAGE)
            ?.takeIf { it.isNotBlank() } ?: return null
        val sourceUser = extras.getInt(NotificationBridgeService.EXTRA_SOURCE_USER, 0)
        val sourcePreferSmall = extras.getBoolean(NotificationBridgeService.EXTRA_SOURCE_PREFER_SMALL_ICON, false)
        return Triple(sourcePkg, sourceUser, sourcePreferSmall)
    }

    private fun hookBridgedNotificationIcons() {
        runCatching {
            val styleCls = runCatching {
                loadClass("com.android.systemui.statusbar.notification.row.icon.NotificationIconStyleProviderImpl")
            }.getOrNull() ?: return@runCatching
            val method = styleCls.getDeclaredMethod(
                "shouldShowAppIcon",
                Context::class.java,
                StatusBarNotification::class.java
            )
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val context = param.args.getOrNull(0) as? Context ?: return
                    val sbn = param.args.getOrNull(1) as? StatusBarNotification ?: return
                    val (sourcePkg, _, sourcePreferSmall) = readBridgedSource(sbn) ?: return
                    if (sourcePreferSmall || sourcePkg == "android" || sourcePkg == "com.android.systemui") {
                        param.result = false
                    } else {
                        val hasAppInfo = runCatching {
                            context.packageManager.getApplicationInfo(sourcePkg, 0)
                        }.isSuccess
                        param.result = hasAppInfo
                    }
                }
            })
            HostLog.d("$TAG: hooked NotificationIconStyleProviderImpl.shouldShowAppIcon")
        }.onFailure { e ->
            HostLog.d("$TAG: shouldShowAppIcon hook skipped", e)
        }

        runCatching {
            val base = "com.android.systemui.statusbar.notification.row.icon.NotificationRowIconViewInflaterFactory"
            var hooked = false
            for (i in 1..4) {
                val innerCls = runCatching { loadClass("$base\$createIconProvider\$$i") }.getOrNull() ?: continue
                val sbnField = findField(innerCls, "\$sbn") ?: continue
                val getAppIconMethod = runCatching { innerCls.getDeclaredMethod("getAppIcon") }.getOrNull() ?: continue
                val factoryField = findField(innerCls, "this\$0") ?: continue
                XposedBridge.hookMethod(getAppIconMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val provider = param.thisObject ?: return
                        val sbn = runCatching { sbnField.get(provider) as? StatusBarNotification }.getOrNull() ?: return
                        val (sourcePkg, sourceUser, _) = readBridgedSource(sbn) ?: return
                        val factory = runCatching { factoryField.get(provider) }.getOrNull() ?: return
                        val appIconProvider = runCatching {
                            XposedHelpers.getObjectField(factory, "appIconProvider")
                        }.getOrNull() ?: return
                        val userHandle = runCatching {
                            UserHandle::class.java.getMethod("of", Int::class.javaPrimitiveType)
                                .invoke(null, sourceUser) as UserHandle
                        }.getOrElse {
                            UserHandle.getUserHandleForUid(Math.multiplyExact(sourceUser, 100000))
                        }
                        val drawable = runCatching {
                            XposedHelpers.callMethod(appIconProvider, "getOrFetchAppIcon", userHandle, sourcePkg, "LEGACY")
                        }.getOrNull()
                        if (drawable != null) {
                            param.result = drawable
                        }
                    }
                })
                HostLog.d("$TAG: hooked $base\$createIconProvider\$$i.getAppIcon")
                hooked = true
            }
            if (!hooked) {
                HostLog.d("$TAG: NotificationRowIconViewInflaterFactory inner provider not present")
            }
        }.onFailure { e ->
            HostLog.d("$TAG: NotificationRowIconViewInflaterFactory hook skipped", e)
        }
    }

    private fun hookEdgeBackGesture() {
        val ebghBases = listOf(
            "com.android.systemui.navigationbar.gestural.EdgeBackGestureHandler",
            "com.android.systemui.statusbar.phone.EdgeBackGestureHandler"
        )
        var ebghClass: Class<*>? = null

        // 1. Hook BackCallback.triggerBack()
        var triggerHooked = false
        for (base in ebghBases) {
            val baseCls = runCatching { loadClass(base) }.getOrNull() ?: continue
            ebghClass = baseCls
            for (i in 1..12) {
                val innerName = "$base\$$i"
                val innerCls = runCatching { loadClass(innerName) }.getOrNull() ?: continue
                val triggerMethod = runCatching { innerCls.getDeclaredMethod("triggerBack") }.getOrNull() ?: continue
                if (java.lang.reflect.Modifier.isAbstract(triggerMethod.modifiers)) continue

                runCatching {
                    XposedBridge.hookMethod(triggerMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val intercepted = runCatching {
                                activeEndpoint()?.interceptSystemBack() == true
                            }.getOrDefault(false)
                            if (intercepted) {
                                param.result = null
                            }
                        }
                    })
                    HostLog.d("$TAG: hooked EdgeBackGestureHandler\$$i.triggerBack")
                    triggerHooked = true
                }.onFailure { e ->
                    HostLog.w("$TAG: failed to hook $innerName.triggerBack", e)
                }
                if (triggerHooked) break
            }
            if (triggerHooked) break
        }
        if (!triggerHooked) {
            HostLog.w("$TAG: EdgeBackGestureHandler BackCallback.triggerBack not found")
        }

        val targetEbgh = ebghClass ?: return

        // 2. Hook EdgeBackGestureHandler.onInputEvent (fallback: onMotionEvent)
        runCatching {
            val getDisplayIdMethod = runCatching {
                MotionEvent::class.java.getMethod("getDisplayId")
            }.getOrNull()
            val inputMethods = methods(targetEbgh, "onInputEvent")
            val (methodName, methods) = if (inputMethods.isNotEmpty()) {
                "onInputEvent" to inputMethods
            } else {
                "onMotionEvent" to methods(targetEbgh, "onMotionEvent")
            }
            if (methods.isNotEmpty()) {
                methods.observeAll {
                    before { param ->
                        val ev = param.args.getOrNull(0) as? MotionEvent ?: return@before
                        if (ev.actionMasked != MotionEvent.ACTION_DOWN) return@before
                        savedExcludeLocal.remove()
                        val evDisplayId = runCatching {
                            getDisplayIdMethod?.invoke(ev) as? Int ?: Display.DEFAULT_DISPLAY
                        }.getOrDefault(Display.DEFAULT_DISPLAY)
                        if (evDisplayId != Display.DEFAULT_DISPLAY) return@before
                        val mgr = activeEndpoint() ?: run {
                            interceptingCurrentEdgeGesture = false
                            return@before
                        }
                        val metrics = android.content.res.Resources.getSystem().displayMetrics
                        val obj = param.thisObject
                        val dispField = mDisplaySizeField ?: findField(obj.javaClass, "mDisplaySize")?.also { mDisplaySizeField = it }
                        val width = runCatching { (dispField?.get(obj) as? Point)?.x }.getOrNull()
                            ?.takeIf { it > 0 } ?: metrics.widthPixels
                        val edge = 42f * metrics.density
                        val withinEdge = ev.rawX <= edge || ev.rawX >= width - edge
                        runCatching { mgr.onDisplay0TouchDown(ev.rawX, ev.rawY) }
                        val intercept = withinEdge && runCatching { mgr.shouldInterceptSystemBack() }.getOrDefault(false)
                        interceptingCurrentEdgeGesture = intercept

                        if (intercept) {
                            val exField = mExcludeRegionField ?: findField(obj.javaClass, "mExcludeRegion")?.also { mExcludeRegionField = it }
                            val mainRegion = runCatching { exField?.get(obj) as? Region }.getOrNull()
                            val displayRegion = runCatching {
                                val mapField = mDisplayHandlersField
                                    ?: findField(obj.javaClass, "mDisplayBackGestureHandlers")?.also { mDisplayHandlersField = it }
                                val map = mapField?.get(obj) as? Map<*, *>
                                val dh = map?.get(Display.DEFAULT_DISPLAY)
                                if (dh != null) {
                                    val dhField = dhExcludeRegionField
                                        ?: findField(dh.javaClass, "excludeRegion")?.also { dhExcludeRegionField = it }
                                    dhField?.get(dh) as? Region
                                } else {
                                    null
                                }
                            }.getOrNull()
                            if ((mainRegion != null && !mainRegion.isEmpty) ||
                                (displayRegion != null && !displayRegion.isEmpty)
                            ) {
                                savedExcludeLocal.set(
                                    SavedExcludeState(
                                        mainRegion = mainRegion,
                                        mainCopy = mainRegion?.let { Region(it) },
                                        displayRegion = displayRegion,
                                        displayCopy = displayRegion?.let { Region(it) }
                                    )
                                )
                                mainRegion?.setEmpty()
                                displayRegion?.setEmpty()
                            }
                        }
                    }
                    onExit { param ->
                        when ((param.args.getOrNull(0) as? MotionEvent)?.actionMasked) {
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                interceptingCurrentEdgeGesture = false
                                return@onExit
                            }
                            MotionEvent.ACTION_DOWN -> Unit
                            else -> return@onExit
                        }
                        val saved = savedExcludeLocal.get()
                        if (saved != null) {
                            savedExcludeLocal.remove()
                            if (saved.mainRegion != null && saved.mainCopy != null) {
                                runCatching { saved.mainRegion.set(saved.mainCopy) }
                            }
                            if (saved.displayRegion != null && saved.displayCopy != null) {
                                runCatching { saved.displayRegion.set(saved.displayCopy) }
                            }
                        }
                    }
                }
                HostLog.d("$TAG: hooked EdgeBackGestureHandler.$methodName")
            } else {
                HostLog.w("$TAG: EdgeBackGestureHandler input event method not found")
            }
        }.onFailure { e ->
            HostLog.w("$TAG: failed to hook EdgeBackGestureHandler input event", e)
        }

        // 3. Hook EdgeBackGestureHandler.dispatchToBackAnimation
        runCatching {
            val methods = methods(targetEbgh, "dispatchToBackAnimation")
            if (methods.isNotEmpty()) {
                methods.observeAll {
                    before { param ->
                        if (interceptingCurrentEdgeGesture) {
                            param.result = null
                        }
                    }
                }
                HostLog.d("$TAG: hooked EdgeBackGestureHandler.dispatchToBackAnimation")
            } else {
                HostLog.w("$TAG: EdgeBackGestureHandler.dispatchToBackAnimation not found")
            }
        }.onFailure { e ->
            HostLog.w("$TAG: failed to hook dispatchToBackAnimation", e)
        }
    }
}
