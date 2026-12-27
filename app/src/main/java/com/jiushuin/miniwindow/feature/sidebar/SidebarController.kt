package com.jiushuin.miniwindow.feature.sidebar

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Choreographer
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import com.jiushuin.miniwindow.MiniWindowApplication
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.WindowLaunchReceiver
import com.jiushuin.miniwindow.platform.physicalEdge
import kotlin.math.abs

/**
 * Event-driven sidebar overlay owner for both keep-alive modes, maintaining
 * separate portrait and landscape offsets.
 */
internal class SidebarController(private val host: Service) :
    SharedPreferences.OnSharedPreferenceChangeListener, DisplayManager.DisplayListener {
    private val prefs = host.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
    private val windows = host.getSystemService(WindowManager::class.java)
    private val displays = host.getSystemService(DisplayManager::class.java)
    private val gestures = ViewConfiguration.get(host).scaledTouchSlop
    private val inwardTriggerPx = 18f * host.resources.displayMetrics.density
    private val clock = Choreographer.getInstance()
    private val receiver = WindowLaunchReceiver()
    private val drag = DragPosition()
    private val frame = Choreographer.FrameCallback { applyOffset(drag.consume()) }
    private var handle: SidebarHandleView? = null
    private var picker: AppPicker? = null
    private var listening = false
    private var started = false
    private var right = false
    private var landscape = false
    private var limit = 0
    private val offsetKey get() = if (landscape) PrefKeys.SIDEBAR_OFFSET_LANDSCAPE else PrefKeys.SIDEBAR_OFFSET_PORTRAIT
    private val params = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        format = PixelFormat.TRANSLUCENT
    }

    fun start() {
        if (started) return
        started = true
        prefs.registerOnSharedPreferenceChangeListener(this)
        host.registerReceiver(receiver, IntentFilter(WindowLaunchReceiver.ACTION_LAUNCH), Context.RECEIVER_EXPORTED)
        render()
        MiniWindowApplication.instance.syncConfigToService()
    }

    fun close() {
        if (!started) return
        started = false
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        host.unregisterReceiver(receiver)
        picker?.dispose()
        picker = null
        detach()
        listen(false)
    }

    private fun listen(enabled: Boolean) {
        if (enabled == listening) return
        listening = enabled
        if (enabled) displays.registerDisplayListener(this, null)
        else displays.unregisterDisplayListener(this)
    }

    private fun render() {
        if (!started || picker != null) return
        if (!prefs.getBoolean(PrefKeys.SIDEBAR_ENABLED, false)) {
            detach()
            listen(false)
            return
        }
        val newRight = prefs.getInt(PrefKeys.SIDEBAR_EDGE, -1) == 1
        if (newRight != right) detach()
        right = newRight
        handle?.let {
            it.updatePalette(SidebarPalette.resolve(host))
            return
        }
        if (!canShow()) {
            listen(false)
            return
        }
        val res = host.resources
        val bounds = windows.currentWindowMetrics.bounds
        landscape = bounds.width() > bounds.height()
        params.width = res.getDimensionPixelSize(R.dimen.sidebar_handle_width)
        params.height = res.getDimensionPixelSize(R.dimen.sidebar_handle_height)
        limit = ((bounds.height() - params.height) / 2).coerceAtLeast(0)
        params.x = (bounds.width() - params.width) / 2 * if (right) 1 else -1
        params.y = prefs.getInt(offsetKey, 0).coerceIn(-limit, limit)
        params.alpha = opacity()
        params.gravity = android.view.Gravity.CENTER_VERTICAL or physicalEdge(right)
        params.x = 0
        val view = SidebarHandleView(host, right, SidebarPalette.resolve(host)).apply {
            contentDescription = host.getString(R.string.sidebar_open_picker)
            setOnClickListener { showPicker() }
            setOnTouchListener(HandleTouch())
        }
        runCatching { windows.addView(view, params) }
            .onSuccess { handle = view; listen(true) }
            .onFailure { listen(false) }
    }

    private fun canShow(): Boolean {
        if (Settings.canDrawOverlays(host)) return true
        Toast.makeText(host, R.string.request_overlay_permission, Toast.LENGTH_LONG).show()
        runCatching {
            host.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${host.packageName}".toUri()
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Toast.makeText(host, R.string.request_overlay_permission_fail, Toast.LENGTH_LONG).show() }
        return false
    }

    fun showPicker() {
        if (!started || picker != null || !canShow()) return
        val anchorOffsetY = prefs.getInt(offsetKey, 0)
        detach()
        listen(true)
        val bounds = windows.currentWindowMetrics.bounds
        landscape = bounds.width() > bounds.height()
        val session = AppPicker(host, windows) {
            picker = null
            render()
        }
        picker = session
        session.open(prefs.getInt(PrefKeys.SIDEBAR_EDGE, -1) == 1, anchorOffsetY = anchorOffsetY)
    }

    private fun detach() {
        if (drag.scheduled) {
            clock.removeFrameCallback(frame)
            drag.consume()
        }
        val old = handle ?: return
        handle = null
        old.cancelAnimations()
        runCatching { windows.removeViewImmediate(old) }
    }

    private fun opacity() = prefs.getInt(PrefKeys.SIDEBAR_OPACITY, 10).coerceIn(1, 10) * 0.1f

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        when (key) {
            PrefKeys.SIDEBAR_PICKER_TOGGLE -> showPicker()
            PrefKeys.SIDEBAR_ENABLED, PrefKeys.SIDEBAR_EDGE -> render()
            PrefKeys.SIDEBAR_OPACITY -> handle?.let {
                params.alpha = opacity()
                runCatching { windows.updateViewLayout(it, params) }
            }
            offsetKey -> applyOffset(prefs.getInt(offsetKey, 0).coerceIn(-limit, limit))
        }
    }

    private fun applyOffset(y: Int) {
        val view = handle ?: return
        if (params.y == y) return
        params.y = y
        runCatching { windows.updateViewLayout(view, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class HandleTouch : View.OnTouchListener {
        private var down = 0f
        private var downX = 0f
        private var moving = false
        private var openedBySwipe = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val pill = view as? SidebarHandleView
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = event.rawY
                    downX = event.rawX
                    moving = false
                    openedBySwipe = false
                    drag.begin(down, params.y)
                    pill?.setExpanded(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (openedBySwipe) return true
                    val dx = event.rawX - downX
                    val dy = event.rawY - down
                    val inward = if (right) -dx else dx
                    if (!moving && inward >= inwardTriggerPx && inward > abs(dy)) {
                        openedBySwipe = true
                        if (drag.scheduled) clock.removeFrameCallback(frame)
                        drag.consume()
                        pill?.setExpanded(false)
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        showPicker()
                        return true
                    }
                    moving = moving || abs(dy) > gestures || abs(dx) > gestures
                    if (moving && drag.move(event.rawY, limit)) clock.postFrameCallback(frame)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pill?.setExpanded(false)
                    if (openedBySwipe) {
                        openedBySwipe = false
                        return true
                    }
                    if (moving && event.actionMasked == MotionEvent.ACTION_UP) drag.move(event.rawY, limit)
                    if (drag.scheduled) clock.removeFrameCallback(frame)
                    val end = drag.consume()
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        applyOffset(prefs.getInt(offsetKey, 0).coerceIn(-limit, limit))
                    } else if (moving) {
                        applyOffset(end)
                        prefs.edit { putInt(offsetKey, end) }
                    } else {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        view.performClick()
                    }
                }
            }
            return true
        }
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY || !listening) return
        val bounds = windows.currentWindowMetrics.bounds
        if (landscape == (bounds.width() > bounds.height())) return
        picker?.dispose()
        picker = null
        detach()
        render()
    }

    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) = Unit

    /**
     * Edge-hugging translucent pill handle with soft shadow halo and hairline rim.
     * Expands smoothly when touched or dragged.
     */
    private class SidebarHandleView(
        context: Context,
        private val rightEdge: Boolean,
        private var palette: SidebarPalette,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.handleGlow
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = palette.handleFill
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.85f * density
            color = palette.handleRim
        }
        private val pillRect = RectF()
        private val glowRect = RectF()
        private var expandProgress = 0f
        private var expandAnim: ValueAnimator? = null

        fun updatePalette(next: SidebarPalette) {
            if (palette == next) return
            palette = next
            glowPaint.color = next.handleGlow
            fillPaint.color = next.handleFill
            rimPaint.color = next.handleRim
            invalidate()
        }

        fun setExpanded(expanded: Boolean) {
            val target = if (expanded) 1f else 0f
            if (expandAnim == null && expandProgress == target) return
            expandAnim?.cancel()
            expandAnim = ValueAnimator.ofFloat(expandProgress, target).apply {
                duration = if (expanded) 100L else 150L
                interpolator = SidebarPalette.EASE_EXPRESSIVE
                addUpdateListener {
                    expandProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun cancelAnimations() {
            expandAnim?.cancel()
            expandAnim = null
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        }

        override fun onDetachedFromWindow() {
            cancelAnimations()
            super.onDetachedFromWindow()
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val pillW = (4.5f + 2.0f * expandProgress) * density
            val pillH = (60f + 6f * expandProgress) * density
            val edgeInset = 3.5f * density
            val left = if (rightEdge) width - edgeInset - pillW else edgeInset
            val top = (height - pillH) / 2f
            val r = pillW / 2f
            val haloPad = (1.5f + 0.8f * expandProgress) * density

            glowRect.set(left - haloPad, top - haloPad, left + pillW + haloPad, top + pillH + haloPad)
            canvas.drawRoundRect(glowRect, r + haloPad, r + haloPad, glowPaint)

            pillRect.set(left, top, left + pillW, top + pillH)
            canvas.drawRoundRect(pillRect, r, r, fillPaint)
            canvas.drawRoundRect(pillRect, r, r, rimPaint)
        }
    }
}
