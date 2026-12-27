package com.jiushuin.miniwindow.host.runtime

import android.graphics.PixelFormat
import android.view.Gravity
import com.jiushuin.miniwindow.platform.physicalEdge
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.PathInterpolator
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.window.WindowScene
import com.jiushuin.miniwindow.host.window.HiddenAppPickerView
import com.jiushuin.miniwindow.host.window.HiddenCapsuleView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** MiniWindow's existing edge capsule and group picker share one overlay. */
internal object HiddenDock {
    private const val TAG = "HiddenDock"
    private val hiddenWindows = mutableListOf<WindowScene>()
    val showing get() = hiddenPickerView != null
    private val DOCK_ANIM_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    private var hiddenDockView: HiddenCapsuleView? = null
    private var hiddenDockLp: WindowManager.LayoutParams? = null
    private var hiddenDockOnRight: Boolean = true
    private var hiddenDockY: Int = 0
    @Volatile private var hiddenPickerView: HiddenAppPickerView? = null
    private var hiddenPickerLp: WindowManager.LayoutParams? = null
    private fun resolveRealScreenSize(): Pair<Int, Int> {
        val dm = AndroidHost.systemUiContext.resources.displayMetrics
        val bounds = runCatching { AndroidHost.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        val w = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels
        val h = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels
        return Pair(w, h)
    }

    private fun resolveSystemDimenPx(name: String, fallbackDp: Float): Int {
        val res = AndroidHost.systemUiContext.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else (fallbackDp * res.displayMetrics.density).roundToInt()
    }

    private fun dockDimensions(): Pair<Int, Int> {
        val density = AndroidHost.systemUiContext.resources.displayMetrics.density
        return Pair((18f * density).roundToInt(), (84f * density).roundToInt())
    }

    private fun verticalRange(dockHeightPx: Int): IntRange {
        val density = AndroidHost.systemUiContext.resources.displayMetrics.density
        val (_, screenH) = resolveRealScreenSize()
        val statusBarH = resolveSystemDimenPx("status_bar_height", 32f)
        val navBarH = resolveSystemDimenPx("navigation_bar_height", 24f)
        val margin = (8f * density).roundToInt()
        val minY = -(screenH / 2) + statusBarH + dockHeightPx / 2 + margin
        val maxY = (screenH / 2) - navBarH - dockHeightPx / 2 - margin
        return if (minY <= maxY) minY..maxY else 0..0
    }

    private fun safeUpdateDockLayout(view: View, lp: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) {
            runCatching { AndroidHost.windowManager.updateViewLayout(view, lp) }
        }
    }

    private fun buildHiddenDockLayoutParams(onRight: Boolean, widthPx: Int, heightPx: Int, y: Int) =
        OverlayLayout.create(widthPx, heightPx, 0, y, window = false).apply {
            gravity = Gravity.CENTER_VERTICAL or physicalEdge(onRight)
            title = "MiniWindowHiddenDock"
        }

    private fun handleActivate() {
        if (hiddenWindows.isEmpty()) {
            removeHiddenDockView(animateRetract = false)
            return
        }
        if (hiddenWindows.size == 1) {
            val single = hiddenWindows.firstOrNull() ?: return
            unregisterHiddenWindow(single, animateRetract = true)
            single.revealFromHidden(onLeft = !hiddenDockOnRight, preferredY = hiddenDockY)
        } else {
            toggleHiddenPicker()
        }
    }

    private fun createHiddenDockTouchListener(): View.OnTouchListener {
        val density = AndroidHost.systemUiContext.resources.displayMetrics.density
        val touchSlop = ViewConfiguration.get(AndroidHost.systemUiContext).scaledTouchSlop.toFloat()
        return object : View.OnTouchListener {
            private var downRawX = 0f
            private var downRawY = 0f
            private var origin = 0
            private var range = 0..0
            private var target = 0
            private var queued = false
            private val renderMove = Runnable {
                queued = false
                val lp = hiddenDockLp ?: return@Runnable
                val owner = hiddenDockView ?: return@Runnable
                if (owner !== source || target == lp.y) return@Runnable
                lp.y = target
                hiddenDockY = target
                safeUpdateDockLayout(owner, lp)
            }
            private var source: View? = null

            private fun settle(view: View) {
                if (queued) {
                    view.removeCallbacks(renderMove)
                    renderMove.run()
                }
                if (dockMoved && !inwardTriggered) syncDock()
                source = null
            }
            private var dockMoved = false
            private var inwardTriggered = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val lp = hiddenDockLp ?: return true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        source = v
                        origin = lp.y
                        range = verticalRange(lp.height)
                        target = origin
                        dockMoved = false
                        inwardTriggered = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (inwardTriggered) return true
                        val totalDx = event.rawX - downRawX
                        val totalDy = event.rawY - downRawY
                        val inward = if (hiddenDockOnRight) -totalDx else totalDx
                        if (inward >= 18f * density && inward > abs(totalDy)) {
                            settle(v)
                            inwardTriggered = true
                            dockMoved = true
                            v.performClick()
                            return true
                        }
                        if (!dockMoved && abs(totalDy) >= touchSlop) {
                            dockMoved = true
                            dismissHiddenPicker()
                        }
                        if (dockMoved) {
                            target = (origin + totalDy.roundToInt()).coerceIn(range)
                            if (!queued && target != lp.y) {
                                queued = true
                                v.postOnAnimation(renderMove)
                            }
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        settle(v)
                        if (!dockMoved && !inwardTriggered) {
                            v.performClick()
                        }
                        dockMoved = false
                        inwardTriggered = false
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        settle(v)
                        dockMoved = false
                        inwardTriggered = false
                    }
                }
                return true
            }
        }
    }

    private fun syncDock() {
        for (scene in hiddenWindows) scene.syncHiddenDockState(!hiddenDockOnRight, hiddenDockY)
    }

    fun raiseHiddenDockInWms() {
        hiddenDockView?.takeIf { it.isAttachedToWindow }?.let { runCatching { OverlayLayout.raise(it) } }
        hiddenPickerView?.takeIf { it.isAttachedToWindow }?.let { runCatching { OverlayLayout.raise(it) } }
    }

    fun registerHiddenWindow(window: WindowScene, onRight: Boolean, targetY: Int) {
        runOnMainThread {
            if (window.isDestroyed || window.isClosing) return@runOnMainThread
            dismissHiddenPicker()
            hiddenWindows.remove(window)
            hiddenWindows.add(0, window)

            val count = hiddenWindows.size
            val (dockW, dockH) = dockDimensions()
            hiddenDockOnRight = onRight
            hiddenDockY = targetY.coerceIn(verticalRange(dockH))
            syncDock()

            val existing = hiddenDockView
            if (existing == null || !existing.isAttachedToWindow) {
                val view = HiddenCapsuleView(AndroidHost.systemUiContext, hiddenDockOnRight).apply {
                    alpha = 1f
                    translationX = if (hiddenDockOnRight) dockW.toFloat() else -dockW.toFloat()
                    contentDescription = if (resources.configuration.locales[0].language == "zh")
                        "展开贴边小窗" else "Show docked windows"
                    setOnClickListener { handleActivate() }
                    setOnTouchListener(createHiddenDockTouchListener())
                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            v.removeOnAttachStateChangeListener(this)
                            v.animate()
                                .translationX(0f)
                                .setDuration(165L)
                                .setInterpolator(DOCK_ANIM_INTERPOLATOR)
                                .start()
                        }
                        override fun onViewDetachedFromWindow(v: View) = Unit
                    })
                }
                val lp = buildHiddenDockLayoutParams(hiddenDockOnRight, dockW, dockH, hiddenDockY)
                hiddenDockView = view
                hiddenDockLp = lp
                runCatching { AndroidHost.windowManager.addView(view, lp) }.onFailure {
                    // Keep every app reachable if WM rejects the dock during a rotation.
                    HostLog.w("$TAG: Could not add hidden dock", it)
                    hiddenDockView = null
                    hiddenDockLp = null
                    val detached = hiddenWindows.toList()
                    hiddenWindows.clear()
                    detached.filter { item -> item.active }.forEach { item ->
                        item.revealFromHidden(onLeft = !hiddenDockOnRight, preferredY = hiddenDockY)
                    }
                }
                raiseHiddenDockInWms()
            } else {
                existing.setSide(hiddenDockOnRight)
                existing.visibility = View.VISIBLE
                existing.alpha = 1f
                existing.translationX = 0f
                val lp = hiddenDockLp ?: buildHiddenDockLayoutParams(hiddenDockOnRight, dockW, dockH, hiddenDockY)
                lp.gravity = physicalEdge(hiddenDockOnRight) or Gravity.CENTER_VERTICAL
                lp.width = dockW
                lp.height = dockH
                lp.x = 0
                lp.y = hiddenDockY
                hiddenDockLp = lp
                safeUpdateDockLayout(existing, lp)
                raiseHiddenDockInWms()
                if (count >= 2) {
                    existing.animate().cancel()
                    existing.scaleY = 1f
                    existing.animate()
                        .scaleY(1.12f)
                        .setDuration(90L)
                        .withEndAction {
                            existing.animate()
                                .scaleY(1f)
                                .setDuration(90L)
                                .setInterpolator(DOCK_ANIM_INTERPOLATOR)
                                .start()
                        }
                        .start()
                    runCatching { existing.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
            }
        }
    }

    fun unregisterHiddenWindow(window: WindowScene, animateRetract: Boolean = true) {
        runOnMainThread {
            val removed = hiddenWindows.remove(window)
            if (!removed) return@runOnMainThread
            if (hiddenWindows.isEmpty()) {
                dismissHiddenPicker(immediate = true)
                removeHiddenDockView(animateRetract = animateRetract)
            } else {
                val count = hiddenWindows.size
                val (dockW, dockH) = dockDimensions()
                hiddenDockY = hiddenDockY.coerceIn(verticalRange(dockH))
                hiddenDockView?.let { v ->
                    hiddenDockLp?.let { lp ->
                        lp.width = dockW
                        lp.height = dockH
                        lp.x = 0
                        lp.y = hiddenDockY
                        safeUpdateDockLayout(v, lp)
                    }
                }
                if (hiddenPickerView != null) {
                    if (count >= 2) {
                        showHiddenPicker()
                    } else {
                        dismissHiddenPicker()
                    }
                }
            }
        }
    }

    private fun removeHiddenDockView(animateRetract: Boolean) {
        val view = hiddenDockView ?: return
        val lp = hiddenDockLp
        hiddenDockView = null
        hiddenDockLp = null
        view.setOnClickListener(null)
        view.setOnTouchListener(null)
        if (!view.isAttachedToWindow) return
        if (!animateRetract) {
            runCatching {
                view.animate().cancel()
                val removedImmediate = runCatching {
                    AndroidHost.windowManager.removeViewImmediate(view)
                    true
                }.getOrDefault(false)
                if (!removedImmediate) AndroidHost.windowManager.removeView(view)
            }
            return
        }
        val w = lp?.width ?: view.width.coerceAtLeast(1)
        val targetTx = if (hiddenDockOnRight) w.toFloat() else -w.toFloat()
        view.animate().cancel()
        view.animate()
            .translationX(targetTx)
            .alpha(0f)
            .setDuration(120L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                runCatching {
                    if (view.isAttachedToWindow) AndroidHost.windowManager.removeView(view)
                }
            }
            .start()
        mainHandler.postDelayed({
            runCatching {
                if (view.isAttachedToWindow) AndroidHost.windowManager.removeView(view)
            }
        }, 180L)
    }

    fun onHiddenDockScreenOrientationChanged() {
        runOnMainThread {
            dismissHiddenPicker(immediate = true)
            val view = hiddenDockView ?: return@runOnMainThread
            val lp = hiddenDockLp ?: return@runOnMainThread
            hiddenDockY = hiddenDockY.coerceIn(verticalRange(lp.height))
            lp.gravity = physicalEdge(hiddenDockOnRight) or Gravity.CENTER_VERTICAL
            lp.x = 0
            lp.y = hiddenDockY
            safeUpdateDockLayout(view, lp)
            syncDock()
        }
    }

    private fun toggleHiddenPicker() {
        if (hiddenPickerView != null) {
            dismissHiddenPicker()
        } else {
            showHiddenPicker()
        }
    }

    private fun showHiddenPicker() {
        dismissHiddenPicker(immediate = true)
        val snapshot = hiddenWindows.filter { !it.isDestroyed && !it.isClosing }
        if (snapshot.size < 2) return
        val ctx = AndroidHost.systemUiContext
        val pm = ctx.packageManager
        val density = ctx.resources.displayMetrics.density

        val items = snapshot.map { win ->
            val pkg = win.componentName?.packageName
            val icon = pkg?.let { p -> runCatching { pm.getApplicationIcon(p) }.getOrNull() }
            val labelChar = pkg?.let { p ->
                runCatching {
                    val info = pm.getApplicationInfo(p, 0)
                    pm.getApplicationLabel(info).toString().firstOrNull()?.uppercaseChar()?.toString()
                }.getOrNull()
            } ?: "?"
            HiddenAppPickerView.PickerItem(
                id = win.displayId,
                icon = icon,
                labelChar = labelChar,
                onClick = {
                    dismissHiddenPicker(immediate = true)
                    unregisterHiddenWindow(win, animateRetract = true)
                    win.restoreToNormalView()
                }
            )
        }

        val (_, screenH) = resolveRealScreenSize()
        val statusBarH = resolveSystemDimenPx("status_bar_height", 32f)
        val navBarH = resolveSystemDimenPx("navigation_bar_height", 24f)
        val actionsAndChromeH = (96f * density).roundToInt()
        val maxListHeightPx = (screenH - statusBarH - navBarH - (24f * density).roundToInt() - actionsAndChromeH)
            .coerceAtLeast((88f * density).roundToInt())

        val picker = HiddenAppPickerView(
            context = ctx,
            items = items,
            onExpandAll = {
                dismissHiddenPicker(immediate = true)
                val toExpand = hiddenWindows.toList()
                hiddenWindows.clear()
                removeHiddenDockView(animateRetract = true)
                toExpand.forEach { w ->
                    if (!w.isDestroyed && !w.isClosing) {
                        w.revealFromHidden(onLeft = !hiddenDockOnRight, preferredY = hiddenDockY)
                    }
                }
            },
            onCloseAll = {
                dismissHiddenPicker(immediate = true)
                val toClose = hiddenWindows.toList()
                hiddenWindows.clear()
                removeHiddenDockView(animateRetract = true)
                toClose.forEach { w ->
                    if (!w.isDestroyed && !w.isClosing) {
                        AndroidTasks.closeWindowToBackground(w)
                    }
                }
            },
            onOutsideTouch = { dismissHiddenPicker() },
            maxListHeightPx = maxListHeightPx
        )

        val estH = min(((items.size * 44) * density).roundToInt(), maxListHeightPx) + actionsAndChromeH
        val minY = -(screenH / 2) + statusBarH + estH / 2 + (8f * density).roundToInt()
        val maxY = (screenH / 2) - navBarH - estH / 2 - (8f * density).roundToInt()
        val clampedPickerY = hiddenDockY.coerceIn(min(minY, maxY), max(minY, maxY))
        val dockW = hiddenDockLp?.width ?: (22f * density).roundToInt()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = physicalEdge(hiddenDockOnRight) or Gravity.CENTER_VERTICAL
            x = dockW + (8f * density).roundToInt()
            y = clampedPickerY
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            OverlayLayout.configure(this)
            title = "MiniWindowHiddenPicker"
        }

        picker.alpha = 0f
        picker.scaleX = 0.88f
        picker.scaleY = 0.88f
        picker.translationX = if (hiddenDockOnRight) 12f * density else -12f * density
        hiddenPickerView = picker
        hiddenPickerLp = lp
        runCatching {
            AndroidHost.windowManager.addView(picker, lp)
            raiseHiddenDockInWms()
            picker.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .setDuration(150L)
                .setInterpolator(DOCK_ANIM_INTERPOLATOR)
                .start()
        }.onFailure {
            hiddenPickerView = null
            hiddenPickerLp = null
            HostLog.w("$TAG: Failed to add hidden picker view", it)
        }
    }

    fun dismissHiddenPicker(immediate: Boolean = false) {
        val view = hiddenPickerView ?: return
        hiddenPickerView = null
        hiddenPickerLp = null
        view.animate().cancel()
        if (!view.isAttachedToWindow) return
        if (immediate) {
            runCatching {
                val removedImmediate = runCatching {
                    AndroidHost.windowManager.removeViewImmediate(view)
                    true
                }.getOrDefault(false)
                if (!removedImmediate) AndroidHost.windowManager.removeView(view)
            }
            return
        }
        view.animate()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .setDuration(110L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                runCatching {
                    if (view.isAttachedToWindow) AndroidHost.windowManager.removeView(view)
                }
            }
            .start()
        mainHandler.postDelayed({
            runCatching {
                if (view.isAttachedToWindow) AndroidHost.windowManager.removeView(view)
            }
        }, 160L)
    }
}
