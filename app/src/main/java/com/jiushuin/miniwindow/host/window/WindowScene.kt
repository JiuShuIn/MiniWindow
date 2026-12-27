package com.jiushuin.miniwindow.host.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.host.runtime.AndroidHost
import com.jiushuin.miniwindow.host.runtime.AndroidTasks
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import com.jiushuin.miniwindow.host.runtime.OverlayLayout
import com.jiushuin.miniwindow.core.ExpansionPath
import com.jiushuin.miniwindow.host.runtime.DisplaySession
import com.jiushuin.miniwindow.host.runtime.WindowTexture
import com.jiushuin.miniwindow.host.runtime.HiddenDock
import com.jiushuin.miniwindow.host.runtime.ScreenMonitor
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import com.jiushuin.miniwindow.host.runtime.active
import com.jiushuin.miniwindow.host.runtime.normal
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-immersive floating freeform window running in system_server:
 *  - Full-bleed TextureView (no opaque top/bottom bars; top/bottom decor = 0)
 *  - Centered translucent top "..." pill overlaid on app content (tap -> menu, double-tap/fling -> mini, drag -> move)
 *  - Dual bottom corner curved arc handles (left & right; no bottom center bar) supporting:
 *      * Pure vertical pull UP -> keep-alive background close
 *      * Pure vertical pull DOWN -> SurfaceControl fullscreen expand
 *      * Diagonal / horizontal drag -> stepless aspect-locked resize anchoring opposite top corner
 *        with over-pull past max/min limits triggering fullscreen / close
 *  - Reliable mini hanging window (single WM resize + GPU scale) & edge-hidden capsule (INVISIBLE + FLAG_NOT_TOUCHABLE)
 */
@SuppressLint("ClickableViewAccessibility")
internal class WindowScene(
    baseContext: Context,
    val componentName: ComponentName?,
    val userId: Int,
    val taskId: Int,
    private var config: WindowOptions,
    private val directToMini: Boolean = false,
    private val anchorX: Int = -1,
    private val anchorY: Int = -1,
    private val cascadeIndex: Int = 0,
    private val initialLandscape: Boolean? = null,
    private val startHiddenForHandoff: Boolean = false,
    private val explicitBounds: Rect? = null
) : TextureView.SurfaceTextureListener {

    /** Coordinates are physical pixels on the default display. */
    fun imeTarget(): Pair<Rect, Int>? {
        if (!normal || displayHeight <= 0) return null
        return getScreenBounds() to displayHeight
    }

    companion object {
        private const val TAG = "WindowScene"
        private const val WIDTH_HEIGHT_RATIO = 20f / 35f

        private const val VIRTUAL_DISPLAY_ROTATION_PORTRAIT = 1
        private const val VIRTUAL_DISPLAY_ROTATION_LANDSCAPE = 0


        private const val FLING_MINI_VELOCITY = 2000f
        private const val FLING_VERTICAL_VELOCITY = 1800f
        private const val MINI_EDGE_VELOCITY = 3000f
        private const val EDGE_HIDE_FLING_VELOCITY = 1400f
        private const val MINI_TASK_MOVE_DELAY_MS = 120L
        private val EXPAND_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)

        private const val ZONE_MINI = -1
        private const val ZONE_NONE = 0
        private const val ZONE_FULLSCREEN = 1

        private const val TOP_ZONE_NONE = 0
        private const val TOP_ZONE_MINI = 1
        private const val TOP_ZONE_FULLSCREEN = 2
        private const val TOP_ZONE_CLOSE = 3

    }

    private val context: Context = baseContext
    private val density: Float = context.resources.displayMetrics.density
    private val touchSlop: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val mainHandler = com.jiushuin.miniwindow.host.runtime.mainHandler

    // Programmatic immersive views
    private lateinit var rootView: FrameLayout
    private lateinit var cardContainer: FrameLayout
    private lateinit var textureView: TextureView
    private lateinit var snapshotBridgeView: SnapshotBridgeView
    private lateinit var topPill: ImmersiveTopPillView
    private lateinit var leftCornerHandle: CornerArcHandleView
    private lateinit var rightCornerHandle: CornerArcHandleView
    private lateinit var actionHintPill: ActionHintPillView
    private lateinit var borderView: HairlineBorderView
    private lateinit var popupMenu: TopActionMenuView
    private var miniMorphAnimator: ValueAnimator? = null
    private var elasticSnapAnim: ValueAnimator? = null
    private var topPreviewSizeAnim: ValueAnimator? = null
    private var topExpandEntryAnim: ValueAnimator? = null
    private var bottomCloseEntryAnim: ValueAnimator? = null
    private var stageSettleAnim: ValueAnimator? = null
    private var closeAnimator: Animator? = null
    private var pendingHiddenCapsuleRunnable: Runnable? = null
    private var pendingTaskMoveRetryRunnable: Runnable? = null

    // Fullscreen GPU interactive transform stage (eliminates per-frame updateViewLayout / relayoutWindow)
    private var inInteractiveStage = false
    private var stageBaseW = 0
    private var stageBaseH = 0
    private var stageVisLeft = 0f
    private var stageVisTop = 0f
    private var stageVisW = 0f
    private var stageVisH = 0f
    private var expandHeldBaseW = 0
    private var activeMiniSpringSettled = true
    private var activeMiniMorphSettled = true

    private val session = DisplaySession()
    private var fixedSurfaceTexture: WindowTexture? = null
    private var windowLayoutParams = WindowManager.LayoutParams()

    private val choreographer: Choreographer = Choreographer.getInstance()
    private var pendingLayoutUpdate = false
    private var pendingLpW = 0
    private var pendingLpH = 0
    private var pendingLpX = 0
    private var pendingLpY = 0
    private val layoutFrameCallback = Choreographer.FrameCallback {
        pendingLayoutUpdate = false
        if (isDestroyed || !::rootView.isInitialized || !rootView.isAttachedToWindow) return@FrameCallback
        if (windowLayoutParams.width != pendingLpW ||
            windowLayoutParams.height != pendingLpH ||
            windowLayoutParams.x != pendingLpX ||
            windowLayoutParams.y != pendingLpY
        ) {
            windowLayoutParams.width = pendingLpW
            windowLayoutParams.height = pendingLpH
            windowLayoutParams.x = pendingLpX
            windowLayoutParams.y = pendingLpY
            safeUpdateLayout(rootView, windowLayoutParams)
        }
    }

    @Volatile
    var displayId: Int = -1
        private set

    // Lifecycle & state flags
    @Volatile
    var isDestroyed = false
        private set
    @Volatile
    var isClosing = false
        internal set
    @Volatile
    var isExpandingToFullscreen = false
        internal set
    @Volatile
    var isFloating = false
        private set
    @Volatile
    var isHidden = false
        private set
    @Volatile
    var isPreparedForHandoff = startHiddenForHandoff
        private set
    @Volatile
    var isRevealedForHandoff = false
        private set

    private var isAnimating = false
    private var isFocusedWindow = true
    private var isMenuOpen = false

    private var updateFrameCount = 0
    private var taskArrivedAtMs: Long = 0L
    private var postArrivalFrameCount: Int = 0
    private var postArrivalFallbackRunnable: Runnable? = null
    private var initFinish = false
    private val initTimeoutRunnable = Runnable {
        finishInitialReveal()
    }

    fun markTaskArrivedOnDisplay() {
        val action = {
            if (!isDestroyed && taskArrivedAtMs == 0L) {
                taskArrivedAtMs = SystemClock.uptimeMillis()
                postArrivalFallbackRunnable?.let(mainHandler::removeCallbacks)
                postArrivalFallbackRunnable = Runnable {
                    postArrivalFallbackRunnable = null
                    if (!initFinish && !isDestroyed && postArrivalFrameCount >= 1) {
                        finishInitialReveal()
                    }
                }.also {
                    mainHandler.postDelayed(it, 100L)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private fun finishInitialReveal() {
        if (initFinish || isDestroyed || !::textureView.isInitialized) return
        initFinish = true
        textureView.removeCallbacks(initTimeoutRunnable)
        postArrivalFallbackRunnable?.let(mainHandler::removeCallbacks)
        postArrivalFallbackRunnable = null
        textureView.alpha = 1f
        textureView.postOnAnimation {
            if (!isDestroyed) fadeOutSnapshotBridge(80L)
        }
    }

    // Orientation & dimensions
    private var screenRotation: Int =
        AndroidHost.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    private var virtualDisplayRotation: Int = when (initialLandscape) {
        true -> VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        false -> VIRTUAL_DISPLAY_ROTATION_PORTRAIT
        null -> if (screenRotation == Surface.ROTATION_0 || screenRotation == Surface.ROTATION_180) {
            VIRTUAL_DISPLAY_ROTATION_PORTRAIT
        } else {
            VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        }
    }

    private var cachedRealScreenWidth = 0
    private var cachedRealScreenHeight = 0

    private val realScreenWidth: Int
        get() {
            if (cachedRealScreenWidth <= 0) refreshDisplayMetricsCache()
            return cachedRealScreenWidth
        }
    private val realScreenHeight: Int
        get() {
            if (cachedRealScreenHeight <= 0) refreshDisplayMetricsCache()
            return cachedRealScreenHeight
        }

    private fun refreshDisplayMetricsCache() {
        val b = resolveRealDisplayBounds()
        val isPortrait = screenIsPortrait()
        cachedRealScreenWidth = if (isPortrait) min(b.width(), b.height()) else max(b.width(), b.height())
        cachedRealScreenHeight = if (isPortrait) max(b.width(), b.height()) else min(b.width(), b.height())
    }

    private fun resolveRealDisplayBounds(): Rect {
        val bounds = runCatching { AndroidHost.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        if (bounds != null && !bounds.isEmpty) return bounds
        val size = android.graphics.Point()
        val displayOk = runCatching {
            @Suppress("DEPRECATION")
            AndroidHost.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
            size.x > 0 && size.y > 0
        }.getOrDefault(false)
        if (displayOk) {
            return Rect(0, 0, size.x, size.y)
        }
        val dm = context.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private val topPillHeightPx: Int = (28f * density).roundToInt()
    private val topPillMaxWidthPx: Int = (112f * density).roundToInt()
    private val cornerHandleSizePx: Int = (48f * density).roundToInt()
    private val statusBarHeightPx: Int = resolveSystemDimen("status_bar_height", 32f)
    private val navBarHeightPx: Int = resolveSystemDimen("navigation_bar_height", 24f)
    private val miniScreenPaddingX: Int = (14f * density).roundToInt()
    private val miniScreenPaddingY: Int = (96f * density).roundToInt()

    private var displayWidth = 0
    @Volatile
    private var displayHeight = 0
    private var displayDpi = 320

    private var normalWidth = 0
    private var normalHeight = 0
    private var savedNormalX = 0
    private var savedNormalY = 0
    private var savedNormalW = 0
    private var savedNormalH = 0

    private var hangUpViewWidth = 0
    private var hangUpViewHeight = 0
    private val hangUpPosition = booleanArrayOf(false, true) // [isLeft, isTop]
    private var lastMiniLocation = intArrayOf(-1, -1)

    private var cornerRadiusPx: Float = WindowChromeTheme.CORNER_RADIUS_PORTRAIT_DP * density
    private var outlineRadiusPx: Float = WindowChromeTheme.CORNER_RADIUS_PORTRAIT_DP * density

    private val touchMatrix = Matrix()
    private var springAnim: SpringAnimator? = null

    fun screenTurned(rotation: Int) {
        if (screenRotation == rotation || isDestroyed) return
        screenRotation = rotation
        if (isExpandingToFullscreen) cancelExpandForOrientationChange() else onScreenOrientationChanged()
    }

    fun start() {
        runCatching {
            ScreenMonitor.watch(this)
            initConfig()
            buildViews()
            if (directToMini) initWindowAsMini() else initWindowNormal()
        }.onFailure {
            HostLog.e("MiniWindow could not attach its root", it)
            realDestroy()
        }
    }

    private fun resolveSystemDimen(name: String, fallbackDp: Float): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else (fallbackDp * density).roundToInt()
    }

    private fun screenIsPortrait(): Boolean =
        screenRotation == Surface.ROTATION_0 || screenRotation == Surface.ROTATION_180

    private fun computeEffectiveCornerRadius(): Float {
        return if (isFloating || isHidden || virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE) {
            WindowChromeTheme.CORNER_RADIUS_COMPACT_DP * density
        } else {
            WindowChromeTheme.CORNER_RADIUS_PORTRAIT_DP * density
        }
    }

    private fun contentAspectRatio(): Float =
        displayWidth.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)

    private fun initConfig() {
        refreshDisplayMetricsCache()
        displayDpi = if (config.dpi > 100) config.dpi else context.resources.displayMetrics.densityDpi
        val shortSide = min(realScreenWidth, realScreenHeight)
        val longSide = (shortSide / WIDTH_HEIGHT_RATIO).roundToInt()
        if (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE) {
            displayWidth = longSide
            displayHeight = shortSide
        } else {
            displayWidth = shortSide
            displayHeight = longSide
        }
        initMiniSize()
        computeInitialNormalSize()
    }

    private fun initMiniSize() {
        val factor = config.miniatureScale.coerceIn(0.14f, 0.45f)
        val ratio = contentAspectRatio()
        val base = if (screenIsPortrait()) realScreenHeight else realScreenWidth
        if (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE) {
            hangUpViewWidth = (base * factor).roundToInt().coerceAtLeast((140f * density).roundToInt())
            hangUpViewHeight = (hangUpViewWidth / ratio).roundToInt().coerceAtLeast((88f * density).roundToInt())
        } else {
            hangUpViewHeight = (base * factor).roundToInt().coerceAtLeast((156f * density).roundToInt())
            hangUpViewWidth = (hangUpViewHeight * ratio).roundToInt().coerceAtLeast((92f * density).roundToInt())
        }
    }

    private fun minNormalWidth(): Int = max((160f * density).roundToInt(), (realScreenWidth * 0.36f).roundToInt())
    private fun maxNormalWidth(): Int = (realScreenWidth * 0.94f).roundToInt()
    private fun maxNormalHeight(): Int = (realScreenHeight * 0.84f).roundToInt()

    private fun computeInitialNormalSize() {
        val ratio = contentAspectRatio()
        val isLandApp = virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE

        var w = if (!isLandApp && screenIsPortrait() && WindowRuntime.preferredPortraitWidthPx > 0) {
            WindowRuntime.preferredPortraitWidthPx
        } else if (isLandApp) {
            val pct = if (screenIsPortrait()) {
                config.landscapeScale.coerceIn(0.40f, 0.95f)
            } else {
                (config.landscapeScale * 0.72f).coerceIn(0.40f, 0.85f)
            }
            (realScreenWidth * pct).roundToInt()
        } else {
            val pct = if (screenIsPortrait()) {
                config.portraitScale.coerceIn(0.40f, 0.90f)
            } else {
                (config.landscapeScale * 0.72f).coerceIn(0.40f, 0.85f)
            }
            (realScreenWidth * pct).roundToInt()
        }

        w = w.coerceIn(minNormalWidth(), maxNormalWidth())
        var h = (w / ratio).roundToInt()
        if (h > maxNormalHeight()) {
            h = maxNormalHeight()
            w = (h * ratio).roundToInt().coerceIn(minNormalWidth(), maxNormalWidth())
        }
        normalWidth = w
        normalHeight = h
    }

    private fun clampNormalLp(targetLpX: Int, targetLpY: Int, w: Int, h: Int): IntArray {
        val halfScreenW = realScreenWidth / 2f
        val halfScreenH = realScreenHeight / 2f
        val left = halfScreenW + targetLpX - w / 2f
        val top = halfScreenH + targetLpY - h / 2f

        val minLeft = -(w * 0.6f)
        val maxLeft = realScreenWidth - (w * 0.4f)
        val minTop = statusBarHeightPx.toFloat()
        val maxTop = (realScreenHeight - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)

        val clampedLeft = left.coerceIn(minLeft, maxLeft)
        val clampedTop = top.coerceIn(minTop, maxTop)
        return intArrayOf(
            (clampedLeft + w / 2f - halfScreenW).roundToInt(),
            (clampedTop + h / 2f - halfScreenH).roundToInt()
        )
    }

    private fun clampInitialAnchorLp(ax: Int, ay: Int, w: Int, h: Int): IntArray {
        val sideSafe = 8f * density
        val topSafe = statusBarHeightPx + 8f * density
        val bottomSafe = realScreenHeight - navBarHeightPx - 8f * density
        val minLeft = sideSafe
        val maxLeft = (realScreenWidth - w - sideSafe).coerceAtLeast(minLeft)
        val minTop = topSafe
        val maxTop = (bottomSafe - h).coerceAtLeast(minTop)

        val left = (ax - w / 2f).coerceIn(minLeft, maxLeft)
        val top = (ay - h / 2f).coerceIn(minTop, maxTop)
        return intArrayOf(
            (left + w / 2f - realScreenWidth / 2f).roundToInt(),
            (top + h / 2f - realScreenHeight / 2f).roundToInt()
        )
    }

    private fun computeCascadeLp(w: Int, h: Int): IntArray {
        val xOffsets = intArrayOf(0, -1, 1, -2)
        val yOffsets = intArrayOf(0, -1, 1, 2)
        val idx = cascadeIndex.coerceAtLeast(0) % 4
        val ax = (realScreenWidth / 2f + xOffsets[idx] * 22f * density).roundToInt()
        val ay = (realScreenHeight * 0.46f + yOffsets[idx] * 26f * density).roundToInt()
        return clampInitialAnchorLp(ax, ay, w, h)
    }

    private fun computeTopPillWidth(winW: Int): Int =
        min(topPillMaxWidthPx, (winW * 0.42f).roundToInt()).coerceAtLeast((56f * density).roundToInt())

    private fun updateTopPillWidth(winW: Int) {
        if (!::topPill.isInitialized) return
        val targetW = computeTopPillWidth(winW)
        val lp = topPill.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width != targetW) {
            lp.width = targetW
            topPill.layoutParams = lp
        }
    }

    private fun buildViews() {
        rootView = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        cornerRadiusPx = computeEffectiveCornerRadius()
        outlineRadiusPx = cornerRadiusPx
        cardContainer = FrameLayout(context).apply {
            setBackgroundColor(WindowChromeTheme.CARD_BG)
            elevation = 0f
            outlineAmbientShadowColor = Color.TRANSPARENT
            outlineSpotShadowColor = Color.TRANSPARENT
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, outlineRadiusPx)
                }
            }
        }

        // 100% full-bleed TextureView (zero top/bottom opaque bar margins)
        val fixedSt = WindowTexture(displayWidth, displayHeight)
        fixedSurfaceTexture = fixedSt
        textureView = TextureView(context).apply {
            alpha = 0f
            setSurfaceTexture(fixedSt)
            surfaceTextureListener = this@WindowScene
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ensureVirtualDisplayAttached(fixedSt)
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
        snapshotBridgeView = SnapshotBridgeView(context, contentAspectRatio()).apply {
            visibility = View.GONE
            alpha = 0f
        }

        topPill = ImmersiveTopPillView(context)
        leftCornerHandle = CornerArcHandleView(context, isLeft = true).apply {
            setCornerRadiusPx(cornerRadiusPx)
        }
        rightCornerHandle = CornerArcHandleView(context, isLeft = false).apply {
            setCornerRadiusPx(cornerRadiusPx)
        }
        actionHintPill = ActionHintPillView(context).apply {
            visibility = View.GONE
        }
        borderView = HairlineBorderView(context).apply {
            setStyle(cornerRadiusPx, true)
        }
        popupMenu = TopActionMenuView(
            context = context,
            onMaximize = {
                hidePopupMenu(immediate = true)
                if (!isFloating && !isHidden && !isClosing && !isExpandingToFullscreen) {
                    isExpandingToFullscreen = true
                    isAnimating = true
                    startSurfaceControlledExpand()
                }
            },
            onMinimize = {
                hidePopupMenu(immediate = true)
                enterMiniMode()
            },
            onClose = {
                hidePopupMenu(immediate = true)
                animateAndCloseToBackground()
            },
            onRotate = {
                hidePopupMenu(immediate = true)
                toggleVirtualDisplayRotation()
            }
        ).apply {
            visibility = View.GONE
        }

        cardContainer.addView(
            textureView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        cardContainer.addView(
            snapshotBridgeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        cardContainer.addView(
            topPill,
            FrameLayout.LayoutParams(
                computeTopPillWidth(normalWidth),
                topPillHeightPx,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
        )
        cardContainer.addView(
            leftCornerHandle,
            FrameLayout.LayoutParams(
                cornerHandleSizePx,
                cornerHandleSizePx,
                Gravity.BOTTOM or Gravity.START
            )
        )
        cardContainer.addView(
            rightCornerHandle,
            FrameLayout.LayoutParams(
                cornerHandleSizePx,
                cornerHandleSizePx,
                Gravity.BOTTOM or Gravity.END
            )
        )
        cardContainer.addView(
            actionHintPill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = (14f * density).roundToInt()
            }
        )
        cardContainer.addView(
            popupMenu,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = topPillHeightPx
            }
        )
        cardContainer.addView(
            borderView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        rootView.addView(
            cardContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        rootView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                cancelSpringAnimations()
            }
        })
    }

    private fun buildBaseLayoutParams(width: Int, height: Int, x: Int, y: Int) =
        OverlayLayout.create(width, height, x, y, window = true).apply { title = "MiniWindow" }

    private fun physicalLeftGravity(): Int =
        if (rootView.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START

    private fun resetChromeInverseScale() {
        if (::topPill.isInitialized) {
            topPill.scaleX = 1f
            topPill.scaleY = 1f
        }
        if (::leftCornerHandle.isInitialized) {
            leftCornerHandle.scaleX = 1f
            leftCornerHandle.scaleY = 1f
        }
        if (::rightCornerHandle.isInitialized) {
            rightCornerHandle.scaleX = 1f
            rightCornerHandle.scaleY = 1f
        }
        if (::actionHintPill.isInitialized) {
            actionHintPill.scaleX = 1f
            actionHintPill.scaleY = 1f
        }
    }

    private fun applyInverseChromeScale(sx: Float, sy: Float) {
        val invX = (1f / sx.coerceAtLeast(0.1f)).coerceIn(0.4f, 3.0f)
        val invY = (1f / sy.coerceAtLeast(0.1f)).coerceIn(0.4f, 3.0f)
        if (::topPill.isInitialized && topPill.width > 0) {
            topPill.pivotX = topPill.width / 2f
            topPill.pivotY = 0f
            topPill.scaleX = invX
            topPill.scaleY = invY
        }
        if (::leftCornerHandle.isInitialized && leftCornerHandle.width > 0) {
            leftCornerHandle.pivotX = 0f
            leftCornerHandle.pivotY = leftCornerHandle.height.toFloat()
            leftCornerHandle.scaleX = invX
            leftCornerHandle.scaleY = invY
        }
        if (::rightCornerHandle.isInitialized && rightCornerHandle.width > 0) {
            rightCornerHandle.pivotX = rightCornerHandle.width.toFloat()
            rightCornerHandle.pivotY = rightCornerHandle.height.toFloat()
            rightCornerHandle.scaleX = invX
            rightCornerHandle.scaleY = invY
        }
        if (::actionHintPill.isInitialized && actionHintPill.width > 0 && actionHintPill.visibility == View.VISIBLE) {
            val lp = actionHintPill.layoutParams as? FrameLayout.LayoutParams
            val atTop = (lp?.gravity ?: 0) and Gravity.TOP == Gravity.TOP
            actionHintPill.pivotX = actionHintPill.width / 2f
            actionHintPill.pivotY = if (atTop) 0f else actionHintPill.height.toFloat()
            actionHintPill.scaleX = invX
            actionHintPill.scaleY = invY
        }
    }

    /**
     * Expands rootView ONCE to full screen so resize, drag, morph, and close animations
     * run purely on RenderThread via cardContainer translation/scale with zero relayoutWindow calls.
     */
    private fun enterInteractiveStage(nonTouchable: Boolean = false) {
        if (isDestroyed || !::rootView.isInitialized || !rootView.isAttachedToWindow) return
        if (inInteractiveStage) {
            if (nonTouchable && (windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
                windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                safeUpdateLayout(rootView, windowLayoutParams)
            }
            return
        }
        cancelCoalescedLayout()
        refreshDisplayMetricsCache()
        val curW = windowLayoutParams.width.coerceAtLeast(1)
        val curH = windowLayoutParams.height.coerceAtLeast(1)
        val curLeft = realScreenWidth / 2f + windowLayoutParams.x - curW / 2f
        val curTop = realScreenHeight / 2f + windowLayoutParams.y - curH / 2f
        val curSx = cardContainer.scaleX
        val curSy = cardContainer.scaleY
        val visW = (curW * curSx).coerceAtLeast(1f)
        val visH = (curH * curSy).coerceAtLeast(1f)
        val visLeft = curLeft + cardContainer.pivotX * (1f - curSx) + cardContainer.translationX
        val visTop = curTop + cardContainer.pivotY * (1f - curSy) + cardContainer.translationY

        inInteractiveStage = true
        stageBaseW = curW
        stageBaseH = curH
        stageVisLeft = visLeft
        stageVisTop = visTop
        stageVisW = visW
        stageVisH = visH

        cardContainer.layoutParams = FrameLayout.LayoutParams(
            stageBaseW,
            stageBaseH,
            Gravity.TOP or physicalLeftGravity()
        )
        cardContainer.pivotX = 0f
        cardContainer.pivotY = 0f
        applyStageTransform(visLeft, visTop, visW, visH, onScreenRadiusPx = cornerRadiusPx * curSx, cardAlpha = cardContainer.alpha)

        windowLayoutParams.width = realScreenWidth
        windowLayoutParams.height = realScreenHeight
        windowLayoutParams.x = 0
        windowLayoutParams.y = 0
        if (nonTouchable) {
            windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        safeUpdateLayout(rootView, windowLayoutParams)
    }

    private fun applyStageTransform(
        visLeft: Float,
        visTop: Float,
        visW: Float,
        visH: Float,
        onScreenRadiusPx: Float = cornerRadiusPx,
        cardAlpha: Float = cardContainer.alpha,
    ) {
        val baseW = stageBaseW.coerceAtLeast(1).toFloat()
        val baseH = stageBaseH.coerceAtLeast(1).toFloat()
        val safeW = visW.coerceAtLeast(1f)
        val safeH = visH.coerceAtLeast(1f)
        val sx = (safeW / baseW).coerceIn(0.12f, 3.0f)
        val sy = (safeH / baseH).coerceIn(0.12f, 3.0f)

        stageVisLeft = visLeft
        stageVisTop = visTop
        stageVisW = safeW
        stageVisH = safeH

        cardContainer.pivotX = 0f
        cardContainer.pivotY = 0f
        cardContainer.translationX = visLeft
        cardContainer.translationY = visTop
        cardContainer.scaleX = sx
        cardContainer.scaleY = sy
        if (cardContainer.alpha != cardAlpha) {
            cardContainer.alpha = cardAlpha
        }
        applyInverseChromeScale(sx, sy)
        setVisualCornerRadius(onScreenRadiusPx, sx)
    }

    private fun exitInteractiveStage(
        finalW: Int,
        finalH: Int,
        finalLpX: Int,
        finalLpY: Int,
        touchable: Boolean = true,
    ) {
        val safeW = finalW.coerceAtLeast(2)
        val safeH = finalH.coerceAtLeast(2)
        inInteractiveStage = false
        stageBaseW = 0
        stageBaseH = 0
        stageVisLeft = 0f
        stageVisTop = 0f
        stageVisW = 0f
        stageVisH = 0f

        resetChromeInverseScale()
        cardContainer.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        cardContainer.pivotX = safeW / 2f
        cardContainer.pivotY = safeH / 2f
        cardContainer.translationX = 0f
        cardContainer.translationY = 0f
        cardContainer.scaleX = 1f
        cardContainer.scaleY = 1f
        cardContainer.alpha = 1f

        if (touchable) {
            windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        windowLayoutParams.width = safeW
        windowLayoutParams.height = safeH
        windowLayoutParams.x = finalLpX
        windowLayoutParams.y = finalLpY
        updateTopPillWidth(safeW)
        updateChromeStyle()
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        safeUpdateLayout(rootView, windowLayoutParams)
    }

    private fun initWindowNormal() {
        val pos = if (explicitBounds != null && !explicitBounds.isEmpty) {
            val ew = (explicitBounds.width() / 2) * 2
            val eh = (explicitBounds.height() / 2) * 2
            normalWidth = ew.coerceAtLeast(2)
            normalHeight = eh.coerceAtLeast(2)
            intArrayOf(
                (explicitBounds.centerX() - realScreenWidth / 2f).roundToInt(),
                (explicitBounds.centerY() - realScreenHeight / 2f).roundToInt()
            )
        } else if (anchorX >= 0 && anchorY >= 0) {
            val mappedAnchorX: Int
            val mappedAnchorY: Int
            if (initialLandscape == true && screenIsPortrait() &&
                (anchorX > realScreenWidth || anchorY <= min(realScreenWidth, realScreenHeight))
            ) {
                val srcW = max(realScreenWidth, realScreenHeight).coerceAtLeast(1)
                val srcH = min(realScreenWidth, realScreenHeight).coerceAtLeast(1)
                mappedAnchorX = (anchorX.toFloat() / srcW * realScreenWidth).roundToInt()
                mappedAnchorY = (anchorY.toFloat() / srcH * realScreenHeight).roundToInt()
            } else {
                mappedAnchorX = anchorX
                mappedAnchorY = anchorY
            }
            clampInitialAnchorLp(mappedAnchorX, mappedAnchorY, normalWidth, normalHeight)
        } else {
            computeCascadeLp(normalWidth, normalHeight)
        }
        savedNormalX = pos[0]
        savedNormalY = pos[1]
        savedNormalW = normalWidth
        savedNormalH = normalHeight

        windowLayoutParams = buildBaseLayoutParams(normalWidth, normalHeight, pos[0], pos[1])
        if (startHiddenForHandoff) {
            isFocusedWindow = false
            // Keep windowLayoutParams.alpha = 1f so SurfaceFlinger pre-allocates & warms our GPU surface.
            // Reveal flips cardContainer.alpha 0f -> 1f with zero WMS relayout latency.
            windowLayoutParams.alpha = 1f
            windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            applyDimPolicy(updateNow = false, forceDisable = true)
            updateChromeStyle()
            attachNormalTouchHandlers()
            cardContainer.alpha = 0f
            cardContainer.scaleX = 1f
            cardContainer.scaleY = 1f
            textureView.alpha = 0f
            topPill.alpha = 0f
            leftCornerHandle.alpha = 0f
            rightCornerHandle.alpha = 0f
            AndroidHost.windowManager.addView(rootView, windowLayoutParams)
            isAnimating = false
            return
        }

        applyDimPolicy(updateNow = false)
        updateChromeStyle()
        attachNormalTouchHandlers()

        val fromGesture = anchorX >= 0 && anchorY >= 0
        // Wrap the task snapshot off the UI thread while the first display frame arrives.
        if (taskId > 0) {
            AndroidTasks.captureSnapshotAsync(taskId, userId, ::attachPreparedSnapshot)
        }

        if (fromGesture) {
            cardContainer.alpha = 1f
            cardContainer.scaleX = 1f
            cardContainer.scaleY = 1f
            topPill.alpha = 0f
            leftCornerHandle.alpha = 0f
            rightCornerHandle.alpha = 0f
        } else {
            cardContainer.alpha = 0f
            cardContainer.scaleX = 0.90f
            cardContainer.scaleY = 0.90f
        }
        AndroidHost.windowManager.addView(rootView, windowLayoutParams)

        isAnimating = !fromGesture
        rootView.post {
            if (isDestroyed || !rootView.isAttachedToWindow) {
                isAnimating = false
                return@post
            }
            if (fromGesture) {
                cardContainer.scaleX = 1f
                cardContainer.scaleY = 1f
                topPill.animate().cancel()
                leftCornerHandle.animate().cancel()
                rightCornerHandle.animate().cancel()
                topPill.animate().setStartDelay(0L).alpha(1f).setDuration(130L).setInterpolator(DecelerateInterpolator()).start()
                leftCornerHandle.animate().setStartDelay(0L).alpha(1f).setDuration(130L).setInterpolator(DecelerateInterpolator()).start()
                rightCornerHandle.animate().setStartDelay(0L).alpha(1f).setDuration(130L).setInterpolator(DecelerateInterpolator()).start()
                isAnimating = false
            } else {
                AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(cardContainer, View.ALPHA, 0f, 1f),
                        ObjectAnimator.ofFloat(cardContainer, View.SCALE_X, 0.90f, 1f),
                        ObjectAnimator.ofFloat(cardContainer, View.SCALE_Y, 0.90f, 1f)
                    )
                    duration = 200L
                    interpolator = EXPAND_INTERPOLATOR
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            isAnimating = false
                        }
                        override fun onAnimationCancel(animation: Animator) {
                            isAnimating = false
                        }
                    })
                    start()
                }
            }
        }

    }

    private fun initWindowAsMini() {
        screenRotation = AndroidHost.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: screenRotation
        val preferLeft = hangUpPosition[0]
        val preferredY = if (hangUpPosition[1]) miniTopY() else miniBottomY()
        isFocusedWindow = false
        isFloating = true
        val location = resolveMiniSlot(preferLeft, preferredY)
        lastMiniLocation = location.copyOf()

        val pos = computeCascadeLp(normalWidth, normalHeight)
        savedNormalX = pos[0]
        savedNormalY = pos[1]
        savedNormalW = normalWidth
        savedNormalH = normalHeight

        windowLayoutParams = buildBaseLayoutParams(hangUpViewWidth, hangUpViewHeight, location[0], location[1])
        applyMiniChromeLayout()
        textureView.setOnTouchListener(miniTouchListener)
        AndroidHost.windowManager.addView(rootView, windowLayoutParams)
    }

    private fun applyNormalChromeLayout() {
        cornerRadiusPx = computeEffectiveCornerRadius()
        topPill.visibility = View.VISIBLE
        leftCornerHandle.visibility = View.VISIBLE
        rightCornerHandle.visibility = View.VISIBLE
        leftCornerHandle.setCornerRadiusPx(cornerRadiusPx)
        rightCornerHandle.setCornerRadiusPx(cornerRadiusPx)
        leftCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
        rightCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
        borderView.setAccentOverride(null, false)
        hideActionHint()
        hidePopupMenu()
        updateTopPillWidth(windowLayoutParams.width)
        updateChromeStyle()
    }

    private fun applyMiniChromeLayout() {
        cornerRadiusPx = WindowChromeTheme.CORNER_RADIUS_COMPACT_DP * density
        topPill.visibility = View.GONE
        leftCornerHandle.visibility = View.GONE
        rightCornerHandle.visibility = View.GONE
        borderView.setAccentOverride(null, false)
        hideActionHint()
        hidePopupMenu()
        updateChromeStyle()
    }

    private fun setVisualCornerRadius(onScreenRadiusPx: Float, currentScale: Float = cardContainer.scaleX) {
        val scale = currentScale.coerceAtLeast(0.1f)
        val target = onScreenRadiusPx / scale
        val strokeScale = (1f / scale).coerceIn(0.4f, 3.0f)
        if (abs(outlineRadiusPx - target) >= 0.35f) {
            outlineRadiusPx = target
            cardContainer.invalidateOutline()
        }
        borderView.setStyle(target, isFocusedWindow && !isFloating && !isHidden, strokeScale)
    }

    private fun fadeOutSnapshotBridge(durationMs: Long) {
        if (!::snapshotBridgeView.isInitialized || snapshotBridgeView.visibility != View.VISIBLE) return
        snapshotBridgeView.animate().cancel()
        snapshotBridgeView.animate()
            .alpha(0f)
            .setDuration(durationMs)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                snapshotBridgeView.clear()
            }
            .start()
    }

    private fun updateChromeStyle() {
        topPill.setFocusedState(isFocusedWindow)
        outlineRadiusPx = cornerRadiusPx
        borderView.setStyle(cornerRadiusPx, isFocusedWindow && !isFloating && !isHidden, 1f)
        cardContainer.invalidateOutline()
    }

    // Runtime updates and screen geometry

    private fun applyDimPolicy(updateNow: Boolean = true, forceDisable: Boolean = false) {
        val shouldDim = !forceDisable && !isDestroyed && !isClosing && !isFloating && !isHidden &&
            !isExpandingToFullscreen && isFocusedWindow && config.dimScale > 0.005f
        if (shouldDim) {
            windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            windowLayoutParams.dimAmount = config.dimScale.coerceIn(0f, 0.85f)
        } else {
            windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            windowLayoutParams.dimAmount = 0f
        }
        if (updateNow && ::rootView.isInitialized && rootView.isAttachedToWindow) {
            safeUpdateLayout(rootView, windowLayoutParams)
        }
    }

    fun applyRuntimeConfig(next: WindowOptions, reset: Boolean) {
        if (!active || isExpandingToFullscreen) return
        val sizeChanged = reset || next.portrait != config.portrait || next.landscape != config.landscape
        val floatSizeChanged = next.miniature != config.miniature
        config = next
        val resolvedDpi = next.dpi.takeIf { it > 0 } ?: context.resources.displayMetrics.densityDpi
        if (resolvedDpi != displayDpi) {
            displayDpi = resolvedDpi
            session.resize(displayWidth, displayHeight, displayDpi)
            fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        }

        if (floatSizeChanged) {
            initMiniSize()
        }
        if (sizeChanged) {
            computeInitialNormalSize()
        }

        val idle = !inInteractiveStage && !isAnimating && miniMorphAnimator == null &&
            springAnim?.isRunning != true && closeAnimator?.isRunning != true && stageSettleAnim?.isRunning != true
        if (isFloating || isHidden) {
            if (sizeChanged) {
                val clampedSaved = clampNormalLp(savedNormalX, savedNormalY, normalWidth, normalHeight)
                savedNormalW = normalWidth
                savedNormalH = normalHeight
                savedNormalX = clampedSaved[0]
                savedNormalY = clampedSaved[1]
            }
            if (floatSizeChanged && idle && !isHidden) {
                val norm = normalizeMiniLocation(getMiniLocation())
                val target = resolveMiniSlot(hangUpPosition[0], norm[1])
                lastMiniLocation = target.copyOf()
                windowLayoutParams.width = hangUpViewWidth
                windowLayoutParams.height = hangUpViewHeight
                windowLayoutParams.x = target[0]
                windowLayoutParams.y = target[1]
                fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
                applyDimPolicy(updateNow = true)
            }
        } else if (sizeChanged && idle) {
            val clamped = clampNormalLp(windowLayoutParams.x, windowLayoutParams.y, normalWidth, normalHeight)
            windowLayoutParams.width = normalWidth
            windowLayoutParams.height = normalHeight
            windowLayoutParams.x = clamped[0]
            windowLayoutParams.y = clamped[1]
            savedNormalW = normalWidth
            savedNormalH = normalHeight
            savedNormalX = clamped[0]
            savedNormalY = clamped[1]
            updateTopPillWidth(normalWidth)
            fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
            applyDimPolicy(updateNow = true)
        } else {
            applyDimPolicy(updateNow = true)
        }
    }

    fun setFocusedHighlight(focused: Boolean) {
        if (isFocusedWindow == focused) return
        isFocusedWindow = focused
        if (!focused && ::popupMenu.isInitialized) {
            hidePopupMenu()
        }
        if (::topPill.isInitialized) {
            updateChromeStyle()
        }
        applyDimPolicy(updateNow = true)
    }

    fun getScreenBounds(): Rect {
        if (inInteractiveStage && stageVisW > 0f && stageVisH > 0f) {
            val left = stageVisLeft.roundToInt()
            val top = stageVisTop.roundToInt()
            return Rect(left, top, left + stageVisW.roundToInt(), top + stageVisH.roundToInt())
        }
        val left = (realScreenWidth / 2f + windowLayoutParams.x - windowLayoutParams.width / 2f).roundToInt()
        val top = (realScreenHeight / 2f + windowLayoutParams.y - windowLayoutParams.height / 2f).roundToInt()
        return Rect(left, top, left + windowLayoutParams.width, top + windowLayoutParams.height)
    }

    fun getMiniLocation(): IntArray {
        if (isHidden) {
            return intArrayOf(miniEdgeX(hangUpPosition[0]), windowLayoutParams.y)
        }
        return intArrayOf(windowLayoutParams.x, windowLayoutParams.y)
    }

    fun getMiniSlotMetrics(): Triple<Boolean, Int, Int> {
        val targetY = lastMiniLocation[1].takeIf { it != -1 } ?: windowLayoutParams.y
        return Triple(hangUpPosition[0], targetY, hangUpViewHeight)
    }

    private fun resolveMiniSlot(preferLeft: Boolean, preferredY: Int): IntArray {
        val (resolvedLeft, resolvedY) = WindowRuntime.resolveNonOverlappingMiniSlot(
            requester = this,
            preferLeft = preferLeft,
            preferredY = preferredY,
            reqHeight = hangUpViewHeight,
            minY = miniTopY(),
            maxY = miniBottomY()
        )
        hangUpPosition[0] = resolvedLeft
        hangUpPosition[1] = resolvedY <= 0
        return intArrayOf(miniEdgeX(resolvedLeft), resolvedY)
    }

    fun syncHiddenDockState(onLeft: Boolean, dockY: Int) {
        hangUpPosition[0] = onLeft
        hangUpPosition[1] = dockY <= 0
        lastMiniLocation[0] = miniEdgeX(onLeft)
        lastMiniLocation[1] = dockY
        if (isHidden && !isDestroyed) {
            windowLayoutParams.x = lastMiniLocation[0]
            windowLayoutParams.y = dockY
        }
    }

    fun revealFromHidden(onLeft: Boolean, preferredY: Int) {
        if (isDestroyed || isClosing) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        cancelCardAnimations()
        isFloating = true
        isHidden = false
        val target = resolveMiniSlot(onLeft, preferredY)
        val resolvedLeft = hangUpPosition[0]
        lastMiniLocation = target.copyOf()

        windowLayoutParams.width = hangUpViewWidth
        windowLayoutParams.height = hangUpViewHeight
        windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        windowLayoutParams.x = target[0]
        windowLayoutParams.y = target[1]
        applyMiniChromeLayout()
        textureView.setOnTouchListener(miniTouchListener)
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        safeUpdateLayout(rootView, windowLayoutParams)

        val startTx = if (resolvedLeft) -hangUpViewWidth * 0.82f else hangUpViewWidth * 0.82f
        cardContainer.pivotX = hangUpViewWidth / 2f
        cardContainer.pivotY = hangUpViewHeight / 2f
        cardContainer.scaleX = 0.90f
        cardContainer.scaleY = 0.90f
        cardContainer.alpha = 0.35f
        cardContainer.translationX = startTx
        cardContainer.translationY = 0f
        rootView.visibility = View.VISIBLE
        textureView.invalidate()
        cardContainer.animate()
            .setUpdateListener(null)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(210L)
            .setInterpolator(EXPAND_INTERPOLATOR)
            .withEndAction {
                cardContainer.scaleX = 1f
                cardContainer.scaleY = 1f
                cardContainer.alpha = 1f
                cardContainer.translationX = 0f
                cardContainer.translationY = 0f
                textureView.invalidate()
            }
            .start()
    }

    fun moveToAnchor(ax: Int, ay: Int) {
        if (isDestroyed || isClosing || isFloating || isHidden) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        val curBounds = getScreenBounds()
        val targetW = curBounds.width().coerceAtLeast(2)
        val targetH = curBounds.height().coerceAtLeast(2)
        val clamped = clampInitialAnchorLp(ax, ay, targetW, targetH)
        savedNormalX = clamped[0]
        savedNormalY = clamped[1]
        val startCx = curBounds.exactCenterX() - realScreenWidth / 2f
        val startCy = curBounds.exactCenterY() - realScreenHeight / 2f
        if (abs(clamped[0] - startCx) < 1f && abs(clamped[1] - startCy) < 1f) return
        enterInteractiveStage(nonTouchable = false)
        springAnim = SpringAnimator(
            stiffness = 260f,
            dampingRatio = 0.82f,
            onUpdate = { sx, sy ->
                if (!inInteractiveStage) return@SpringAnimator
                val left = realScreenWidth / 2f + sx - targetW / 2f
                val top = realScreenHeight / 2f + sy - targetH / 2f
                applyStageTransform(left, top, targetW.toFloat(), targetH.toFloat())
            },
            onEnd = {
                springAnim = null
                if (!isDestroyed && !isClosing && inInteractiveStage) {
                    exitInteractiveStage(targetW, targetH, clamped[0], clamped[1], touchable = true)
                    savedNormalX = clamped[0]
                    savedNormalY = clamped[1]
                }
            }
        ).also {
            it.start(startCx, clamped[0].toFloat(), 0f, startCy, clamped[1].toFloat(), 0f)
        }
    }

    fun moveToTop() {
        if (isDestroyed) return
        WindowRuntime.onWindowInteracted(displayId)
    }

    fun raiseWindowInWms() {
        if (isDestroyed) return
        try {
            if (::rootView.isInitialized && rootView.isAttachedToWindow) {
                OverlayLayout.raise(rootView)
            }
        } catch (e: Exception) {
            HostLog.w("$TAG: Failed to raise window in WMS", e)
        }
    }

    // Popup Menu & Action Hint

    private fun togglePopupMenu() {
        if (isMenuOpen) hidePopupMenu() else showPopupMenu()
    }

    private fun showPopupMenu() {
        if (isFloating || isHidden || isDestroyed || isClosing) return
        isMenuOpen = true
        popupMenu.animate().cancel()
        popupMenu.pivotY = 0f
        popupMenu.pivotX = (popupMenu.width.takeIf { it > 0 } ?: (164f * density).toInt()) / 2f
        popupMenu.visibility = View.VISIBLE
        popupMenu.alpha = 0f
        popupMenu.scaleX = 0.60f
        popupMenu.scaleY = 0.60f
        popupMenu.translationY = -8f * density
        popupMenu.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(170L)
            .setInterpolator(OvershootInterpolator(1.08f))
            .start()
    }

    private fun hidePopupMenu(immediate: Boolean = false) {
        if (!isMenuOpen && popupMenu.visibility == View.GONE) return
        isMenuOpen = false
        popupMenu.animate().cancel()
        if (immediate || popupMenu.visibility != View.VISIBLE || !popupMenu.isAttachedToWindow) {
            popupMenu.visibility = View.GONE
            popupMenu.alpha = 1f
            popupMenu.scaleX = 1f
            popupMenu.scaleY = 1f
            popupMenu.translationY = 0f
            return
        }
        popupMenu.pivotY = 0f
        popupMenu.pivotX = (popupMenu.width.takeIf { it > 0 } ?: (164f * density).toInt()) / 2f
        popupMenu.animate()
            .alpha(0f)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .translationY(-6f * density)
            .setDuration(120L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                if (!isMenuOpen) {
                    popupMenu.visibility = View.GONE
                    popupMenu.alpha = 1f
                    popupMenu.scaleX = 1f
                    popupMenu.scaleY = 1f
                    popupMenu.translationY = 0f
                }
            }
            .start()
    }

    private fun showActionHint(text: String, atTop: Boolean = false) {
        val lp = actionHintPill.layoutParams as? FrameLayout.LayoutParams
        val desiredGravity = (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        if (lp != null && lp.gravity != desiredGravity) {
            lp.gravity = desiredGravity
            if (atTop) {
                lp.topMargin = topPillHeightPx + (4f * density).roundToInt()
                lp.bottomMargin = 0
            } else {
                lp.topMargin = 0
                lp.bottomMargin = (14f * density).roundToInt()
            }
            actionHintPill.layoutParams = lp
        }
        if (actionHintPill.text != text) actionHintPill.text = text
        if (actionHintPill.visibility != View.VISIBLE) {
            actionHintPill.alpha = 0f
            actionHintPill.visibility = View.VISIBLE
            actionHintPill.animate().alpha(1f).setDuration(110).start()
        }
    }

    private fun hideActionHint() {
        if (actionHintPill.visibility != View.GONE) {
            actionHintPill.animate().cancel()
            actionHintPill.visibility = View.GONE
        }
    }

    // Normal mode touch handlers

    private fun attachNormalTouchHandlers() {
        textureView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                hidePopupMenu()
                if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)
            }
            forwardMotionEvent(event)
            true
        }
        setupTopPillTouch()
        setupCornerHandleTouch(leftCornerHandle, isLeft = true)
        setupCornerHandleTouch(rightCornerHandle, isLeft = false)
    }

    private fun setupTopPillTouch() {
        var downRawX = 0f
        var downRawY = 0f
        var startLpX = 0
        var startLpY = 0
        var startLeft = 0f
        var startTop = 0f
        var dragging = false
        var doubleTapHandled = false
        var topZone = TOP_ZONE_NONE
        var lastRawDesiredTop = 0f
        var baseDragW = 0
        var baseDragH = 0
        var curCenterX = 0f
        var curDesiredTop = 0f
        var topExpandFactor = 0f
        var bottomCloseFactor = 0f
        var lastOverTopPull = 0f
        var lastOverBottomPull = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var velocityTracker: VelocityTracker? = null

        fun renderTopDragTransform() {
            if (!inInteractiveStage || baseDragW <= 0 || baseDragH <= 0) return
            val expandPullT = (lastOverTopPull / (lastOverTopPull + 64f * density)).coerceIn(0f, 1f)
            val closePullT = (lastOverBottomPull / (lastOverBottomPull + 72f * density)).coerceIn(0f, 1f)
            val maxExpandW = realScreenWidth * 0.96f
            val maxExpandH = (realScreenHeight - statusBarHeightPx - navBarHeightPx - 8f * density)
                .coerceAtLeast(baseDragH.toFloat())
            val expandCapScale = min(
                maxExpandW / baseDragW.coerceAtLeast(1),
                maxExpandH / baseDragH.coerceAtLeast(1)
            ).coerceAtLeast(1f)
            val expandScale = (1f + (0.05f + 0.06f * expandPullT) * topExpandFactor).coerceIn(1f, expandCapScale)
            val closeScale = (1f - (0.10f + 0.08f * closePullT) * bottomCloseFactor).coerceIn(0.75f, 1f)
            val totalScale = expandScale * closeScale
            val visW = baseDragW * totalScale
            val visH = baseDragH * totalScale
            val sideSafe = 8f * density
            val visLeft = if (topExpandFactor > 0.01f) {
                (curCenterX - visW / 2f).coerceIn(sideSafe, (realScreenWidth - visW - sideSafe).coerceAtLeast(sideSafe))
            } else {
                curCenterX - visW / 2f
            }
            val baseTop = if (topExpandFactor > 0.01f) {
                lerp(curDesiredTop, statusBarHeightPx.toFloat(), topExpandFactor)
            } else {
                curDesiredTop
            }
            val visTop = baseTop + (14f * density * closePullT + 10f * density) * bottomCloseFactor
            val visAlpha = (1f - (0.14f + 0.14f * closePullT) * bottomCloseFactor).coerceIn(0.65f, 1f)
            applyStageTransform(visLeft, visTop, visW, visH, onScreenRadiusPx = cornerRadiusPx, cardAlpha = visAlpha)
        }

        fun animateTopExpandFactor(target: Float, onEnd: (() -> Unit)? = null) {
            topExpandEntryAnim?.cancel()
            topExpandEntryAnim = null
            if (abs(topExpandFactor - target) < 0.005f) {
                topExpandFactor = target
                onEnd?.invoke()
                return
            }
            val start = topExpandFactor
            topExpandEntryAnim = ValueAnimator.ofFloat(start, target).apply {
                duration = 140L
                interpolator = EXPAND_INTERPOLATOR
                addUpdateListener { anim ->
                    topExpandFactor = anim.animatedValue as Float
                    renderTopDragTransform()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                        topExpandEntryAnim = null
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        topExpandEntryAnim = null
                        if (!cancelled) onEnd?.invoke()
                    }
                })
                start()
            }
        }

        fun animateBottomCloseFactor(target: Float, onEnd: (() -> Unit)? = null) {
            bottomCloseEntryAnim?.cancel()
            bottomCloseEntryAnim = null
            if (abs(bottomCloseFactor - target) < 0.005f) {
                bottomCloseFactor = target
                onEnd?.invoke()
                return
            }
            val start = bottomCloseFactor
            bottomCloseEntryAnim = ValueAnimator.ofFloat(start, target).apply {
                duration = 140L
                interpolator = EXPAND_INTERPOLATOR
                addUpdateListener { anim ->
                    bottomCloseFactor = anim.animatedValue as Float
                    renderTopDragTransform()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                        bottomCloseEntryAnim = null
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        bottomCloseEntryAnim = null
                        if (!cancelled) onEnd?.invoke()
                    }
                })
                start()
            }
        }

        fun cancelZoneAnims() {
            topExpandEntryAnim?.cancel()
            topExpandEntryAnim = null
            bottomCloseEntryAnim?.cancel()
            bottomCloseEntryAnim = null
        }

        fun settleDragToStageExit(targetLpX: Int, targetLpY: Int) {
            if (!inInteractiveStage || baseDragW <= 0 || baseDragH <= 0) {
                savedNormalX = targetLpX
                savedNormalY = targetLpY
                return
            }
            val fromLeft = stageVisLeft
            val fromTop = stageVisTop
            val fromW = stageVisW
            val fromH = stageVisH
            val fromAlpha = cardContainer.alpha
            val toLeft = realScreenWidth / 2f + targetLpX - baseDragW / 2f
            val toTop = realScreenHeight / 2f + targetLpY - baseDragH / 2f
            val toW = baseDragW.toFloat()
            val toH = baseDragH.toFloat()
            if (abs(fromLeft - toLeft) < 1f && abs(fromTop - toTop) < 1f &&
                abs(fromW - toW) < 1f && abs(fromH - toH) < 1f && abs(fromAlpha - 1f) < 0.01f
            ) {
                exitInteractiveStage(baseDragW, baseDragH, targetLpX, targetLpY, touchable = true)
                savedNormalW = baseDragW
                savedNormalH = baseDragH
                savedNormalX = targetLpX
                savedNormalY = targetLpY
                return
            }
            stageSettleAnim?.cancel()
            stageSettleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 160L
                interpolator = EXPAND_INTERPOLATOR
                addUpdateListener { anim ->
                    if (!inInteractiveStage) return@addUpdateListener
                    val f = anim.animatedValue as Float
                    applyStageTransform(
                        lerp(fromLeft, toLeft, f),
                        lerp(fromTop, toTop, f),
                        lerp(fromW, toW, f),
                        lerp(fromH, toH, f),
                        onScreenRadiusPx = cornerRadiusPx,
                        cardAlpha = lerp(fromAlpha, 1f, f)
                    )
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                        stageSettleAnim = null
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        stageSettleAnim = null
                        if (!cancelled && !isDestroyed && !isClosing && inInteractiveStage) {
                            exitInteractiveStage(baseDragW, baseDragH, targetLpX, targetLpY, touchable = true)
                            savedNormalW = baseDragW
                            savedNormalH = baseDragH
                            savedNormalX = targetLpX
                            savedNormalY = targetLpY
                        }
                    }
                })
                start()
            }
        }

        fun applyTopZone(newZone: Int) {
            if (newZone == topZone) return
            val prevZone = topZone
            topZone = newZone
            if (prevZone == TOP_ZONE_FULLSCREEN && newZone != TOP_ZONE_FULLSCREEN) {
                animateTopExpandFactor(0f)
            }
            if (prevZone == TOP_ZONE_CLOSE && newZone != TOP_ZONE_CLOSE) {
                animateBottomCloseFactor(0f)
            }
            when (topZone) {
                TOP_ZONE_FULLSCREEN -> {
                    borderView.setAccentOverride(WindowChromeTheme.ARC_FULLSCREEN, thick = true)
                    animateTopExpandFactor(1f)
                    showActionHint("松手全屏", atTop = true)
                    runCatching { topPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
                TOP_ZONE_CLOSE -> {
                    borderView.setAccentOverride(0xE0FF5A5F.toInt(), thick = true)
                    animateBottomCloseFactor(1f)
                    showActionHint("松手放入后台", atTop = true)
                    runCatching { topPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
                TOP_ZONE_MINI -> {
                    borderView.setAccentOverride(null, false)
                    showActionHint("松手切换迷你窗", atTop = true)
                    runCatching { topPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
                else -> {
                    borderView.setAccentOverride(null, false)
                    hideActionHint()
                }
            }
        }

        val topGestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!isFloating && !isHidden && !isAnimating && !isClosing) {
                    togglePopupMenu()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isFloating && !isHidden && !isAnimating && !isClosing) {
                    doubleTapHandled = true
                    topZone = TOP_ZONE_NONE
                    cancelZoneAnims()
                    borderView.setAccentOverride(null, false)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    velocityTracker?.recycle()
                    velocityTracker = null
                    hidePopupMenu()
                    hideActionHint()
                    enterMiniMode()
                }
                return true
            }
        })

        topPill.setOnTouchListener { _, event ->
            if (isFloating || isHidden || isExpandingToFullscreen || isClosing) {
                topZone = TOP_ZONE_NONE
                cancelZoneAnims()
                borderView.setAccentOverride(null, false)
                velocityTracker?.recycle()
                velocityTracker = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                hideActionHint()
                return@setOnTouchListener true
            }

            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                activePointerId = event.getPointerId(0)
                doubleTapHandled = false
                topZone = TOP_ZONE_NONE
            } else if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                return@setOnTouchListener true
            } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                return@setOnTouchListener true
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                if (event.getPointerId(event.actionIndex) != activePointerId) {
                    return@setOnTouchListener true
                }
                hideActionHint()
                cancelZoneAnims()
                borderView.setAccentOverride(null, false)
                velocityTracker?.recycle()
                velocityTracker = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (dragging) {
                    val clamped = clampNormalLp(
                        (curCenterX - realScreenWidth / 2f).roundToInt(),
                        (curDesiredTop + baseDragH / 2f - realScreenHeight / 2f).roundToInt(),
                        baseDragW, baseDragH
                    )
                    settleDragToStageExit(clamped[0], clamped[1])
                }
                dragging = false
                topZone = TOP_ZONE_NONE
                return@setOnTouchListener true
            } else {
                val ptrIdx = event.findPointerIndex(activePointerId)
                if (ptrIdx < 0) return@setOnTouchListener true
            }

            topGestureDetector.onTouchEvent(event)
            if (doubleTapHandled || isFloating || isHidden) {
                velocityTracker?.recycle()
                velocityTracker = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                dragging = false
                topZone = TOP_ZONE_NONE
                hideActionHint()
                return@setOnTouchListener true
            }

            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    cancelCoalescedLayout()
                    cancelZoneAnims()
                    borderView.setAccentOverride(null, false)
                    val curBounds = getScreenBounds()
                    baseDragW = curBounds.width().coerceAtLeast(2)
                    baseDragH = curBounds.height().coerceAtLeast(2)
                    startLeft = curBounds.left.toFloat()
                    startTop = curBounds.top.toFloat()
                    curCenterX = curBounds.exactCenterX()
                    curDesiredTop = startTop
                    topExpandFactor = 0f
                    bottomCloseFactor = 0f
                    lastOverTopPull = 0f
                    lastOverBottomPull = 0f
                    topZone = TOP_ZONE_NONE
                    lastRawDesiredTop = startTop
                    if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    trackRawMovement(velocityTracker, event)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLpX = (curCenterX - realScreenWidth / 2f).roundToInt()
                    startLpY = (startTop + baseDragH / 2f - realScreenHeight / 2f).roundToInt()
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    trackRawMovement(velocityTracker, event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx, dy) >= touchSlop) {
                        dragging = true
                        hidePopupMenu()
                        enterInteractiveStage(nonTouchable = false)
                    }
                    if (dragging) {
                        val minTop = statusBarHeightPx.toFloat()
                        val maxTop = (realScreenHeight - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)
                        val rawDesiredTop = startTop + dy
                        lastRawDesiredTop = rawDesiredTop
                        curDesiredTop = rawDesiredTop.coerceIn(minTop, maxTop)
                        curCenterX = startLeft + baseDragW / 2f + dx

                        val nearSideEdge = curCenterX <= realScreenWidth * 0.12f || curCenterX >= realScreenWidth * 0.88f
                        val overTopPull = (minTop - rawDesiredTop).coerceAtLeast(0f)
                        val overBottomPull = (rawDesiredTop - maxTop).coerceAtLeast(0f)
                        lastOverTopPull = overTopPull
                        lastOverBottomPull = overBottomPull
                        val topTriggerPx = 22f * density
                        val topReleasePx = 10f * density
                        val bottomTriggerPx = 22f * density
                        val bottomReleasePx = 10f * density

                        val inTopZone = if (topZone == TOP_ZONE_FULLSCREEN) {
                            overTopPull >= topReleasePx || event.rawY <= statusBarHeightPx * 0.95f
                        } else {
                            overTopPull >= topTriggerPx ||
                                (event.rawY <= statusBarHeightPx * 0.82f && rawDesiredTop <= minTop + 8f * density && dy < -touchSlop)
                        }
                        val inBottomZone = !inTopZone && if (topZone == TOP_ZONE_CLOSE) {
                            overBottomPull >= bottomReleasePx || event.rawY >= realScreenHeight - navBarHeightPx - 36f * density
                        } else {
                            overBottomPull >= bottomTriggerPx ||
                                (event.rawY >= realScreenHeight - navBarHeightPx - 24f * density && rawDesiredTop >= maxTop - 12f * density && dy > touchSlop)
                        }

                        val nextZone = when {
                            inTopZone -> TOP_ZONE_FULLSCREEN
                            inBottomZone -> TOP_ZONE_CLOSE
                            nearSideEdge -> TOP_ZONE_MINI
                            else -> TOP_ZONE_NONE
                        }
                        applyTopZone(nextZone)
                        renderTopDragTransform()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    hideActionHint()
                    trackRawMovement(velocityTracker, event)
                    velocityTracker?.computeCurrentVelocity(
                        1000,
                        ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
                    )
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    val releasedZone = topZone
                    topZone = TOP_ZONE_NONE

                    if (dragging) {
                        val minTop = statusBarHeightPx.toFloat()
                        val maxTop = (realScreenHeight - navBarHeightPx - topPillHeightPx - 36f * density).coerceAtLeast(minTop)
                        val nearLeftEdge = curCenterX <= realScreenWidth * 0.12f
                        val nearRightEdge = curCenterX >= realScreenWidth * 0.88f
                        val fastHorizontalFling = abs(vx) > FLING_MINI_VELOCITY && abs(vx) > abs(vy) * 1.4f
                        val fastUpFling = vy < -FLING_VERTICAL_VELOCITY && abs(vy) > abs(vx) * 1.4f &&
                            (lastRawDesiredTop <= minTop + 44f * density || event.rawY <= statusBarHeightPx + 88f * density)
                        val fastDownFling = vy > FLING_VERTICAL_VELOCITY && abs(vy) > abs(vx) * 1.4f &&
                            (lastRawDesiredTop >= maxTop - 44f * density || event.rawY >= realScreenHeight - navBarHeightPx - 110f * density)

                        if (releasedZone == TOP_ZONE_FULLSCREEN || fastUpFling) {
                            cancelZoneAnims()
                            borderView.setAccentOverride(null, false)
                            if (baseDragW > 0 && baseDragH > 0) {
                                savedNormalW = baseDragW
                                savedNormalH = baseDragH
                            }
                            isExpandingToFullscreen = true
                            isAnimating = true
                            startSurfaceControlledExpand()
                        } else if (releasedZone == TOP_ZONE_CLOSE || fastDownFling) {
                            cancelZoneAnims()
                            animateAndCloseToBackground(slideDown = true)
                        } else if (releasedZone == TOP_ZONE_MINI || fastHorizontalFling || nearLeftEdge || nearRightEdge) {
                            cancelZoneAnims()
                            borderView.setAccentOverride(null, false)
                            val dockLeft = if (fastHorizontalFling) vx < 0f else curCenterX < realScreenWidth / 2f
                            enterMiniMode(
                                dockOnLeft = dockLeft,
                                initialVx = vx,
                                initialVy = vy,
                                preserveNormalW = if (baseDragW > 0) baseDragW else -1,
                                preserveNormalH = if (baseDragH > 0) baseDragH else -1,
                                preserveNormalX = startLpX,
                                preserveNormalY = startLpY
                            )
                        } else {
                            cancelZoneAnims()
                            borderView.setAccentOverride(null, false)
                            val curLpX = (curCenterX - realScreenWidth / 2f).roundToInt()
                            val curLpY = (curDesiredTop + baseDragH / 2f - realScreenHeight / 2f).roundToInt()
                            val clamped = clampNormalLp(curLpX, curLpY, baseDragW, baseDragH)
                            settleDragToStageExit(clamped[0], clamped[1])
                        }
                    } else {
                        cancelZoneAnims()
                        borderView.setAccentOverride(null, false)
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    hideActionHint()
                    cancelZoneAnims()
                    borderView.setAccentOverride(null, false)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    if (dragging) {
                        val clamped = clampNormalLp(
                            (curCenterX - realScreenWidth / 2f).roundToInt(),
                            (curDesiredTop + baseDragH / 2f - realScreenHeight / 2f).roundToInt(),
                            baseDragW, baseDragH
                        )
                        settleDragToStageExit(clamped[0], clamped[1])
                    }
                    dragging = false
                    topZone = TOP_ZONE_NONE
                }
            }
            true
        }
    }

    private fun setupCornerHandleTouch(handle: CornerArcHandleView, isLeft: Boolean) {
        var zone = ZONE_NONE
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var downRawX = 0f
        var downRawY = 0f
        var startW = 0
        var startH = 0
        var startLpX = 0
        var startLpY = 0
        var startLeft = 0f
        var startRight = 0f
        var startTop = 0f
        var lastTargetW = 0f
        var lastTargetH = 0f
        var lastTargetLeft = 0f
        var lastTargetTop = 0f
        val overPullTriggerPx = 24f * density

        fun applyZoneFeedback(newZone: Int) {
            if (newZone == zone) return
            zone = newZone
            runCatching { handle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            when (zone) {
                ZONE_MINI -> {
                    leftCornerHandle.setState(WindowChromeTheme.ARC_MINI, true)
                    rightCornerHandle.setState(WindowChromeTheme.ARC_MINI, true)
                    showActionHint("松手切换迷你窗")
                }
                ZONE_FULLSCREEN -> {
                    leftCornerHandle.setState(WindowChromeTheme.ARC_FULLSCREEN, true)
                    rightCornerHandle.setState(WindowChromeTheme.ARC_FULLSCREEN, true)
                    showActionHint("松手全屏")
                }
                else -> {
                    leftCornerHandle.setState(
                        if (isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
                        isLeft
                    )
                    rightCornerHandle.setState(
                        if (!isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
                        !isLeft
                    )
                    hideActionHint()
                }
            }
        }

        fun resetHandleColors() {
            hideActionHint()
            leftCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
            rightCornerHandle.setState(WindowChromeTheme.ARC_IDLE, false)
        }

        fun finishResizeToBounds(finalW: Int, finalH: Int, finalLeft: Float, finalTop: Float, animate: Boolean) {
            val safeW = (finalW / 2) * 2
            val safeH = (finalH / 2) * 2
            val sidePad = 8f * density
            val toLeft = finalLeft.coerceIn(sidePad, (realScreenWidth - sidePad - safeW).coerceAtLeast(sidePad))
            val toTop = finalTop.coerceIn(
                statusBarHeightPx.toFloat(),
                (realScreenHeight - navBarHeightPx - 4f * density - safeH).coerceAtLeast(statusBarHeightPx.toFloat())
            )
            val toLpX = (toLeft + safeW / 2f - realScreenWidth / 2f).roundToInt()
            val toLpY = (toTop + safeH / 2f - realScreenHeight / 2f).roundToInt()
            normalWidth = safeW
            normalHeight = safeH
            savedNormalW = safeW
            savedNormalH = safeH
            savedNormalX = toLpX
            savedNormalY = toLpY
            if (screenIsPortrait() && virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_PORTRAIT) {
                WindowRuntime.preferredPortraitWidthPx = normalWidth
            }
            if (!inInteractiveStage) return
            val fromLeft = stageVisLeft
            val fromTop = stageVisTop
            val fromW = stageVisW
            val fromH = stageVisH
            if (!animate || (abs(fromLeft - toLeft) < 1f && abs(fromTop - toTop) < 1f &&
                    abs(fromW - safeW) < 1f && abs(fromH - safeH) < 1f)
            ) {
                exitInteractiveStage(safeW, safeH, toLpX, toLpY, touchable = true)
                return
            }
            elasticSnapAnim?.cancel()
            elasticSnapAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 160L
                interpolator = OvershootInterpolator(0.85f)
                addUpdateListener { anim ->
                    if (!inInteractiveStage) return@addUpdateListener
                    val f = anim.animatedValue as Float
                    applyStageTransform(
                        lerp(fromLeft, toLeft, f),
                        lerp(fromTop, toTop, f),
                        lerp(fromW, safeW.toFloat(), f),
                        lerp(fromH, safeH.toFloat(), f),
                        onScreenRadiusPx = cornerRadiusPx
                    )
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                        elasticSnapAnim = null
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        elasticSnapAnim = null
                        if (!cancelled && !isDestroyed && !isClosing && inInteractiveStage) {
                            exitInteractiveStage(safeW, safeH, toLpX, toLpY, touchable = true)
                        }
                    }
                })
                start()
            }
        }

        handle.setOnTouchListener { _, event ->
            if (isFloating || isHidden || isAnimating || isClosing || isExpandingToFullscreen) {
                return@setOnTouchListener true
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    elasticSnapAnim?.cancel()
                    elasticSnapAnim = null
                    cancelSpringAnimations()
                    cancelCoalescedLayout()
                    cancelCardAnimations()
                    hidePopupMenu()
                    if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)

                    val bounds = getScreenBounds()
                    startW = bounds.width().coerceAtLeast(2)
                    startH = bounds.height().coerceAtLeast(2)
                    startLeft = bounds.left.toFloat()
                    startRight = bounds.right.toFloat()
                    startTop = bounds.top.toFloat()
                    startLpX = (bounds.exactCenterX() - realScreenWidth / 2f).roundToInt()
                    startLpY = (bounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
                    lastTargetW = startW.toFloat()
                    lastTargetH = startH.toFloat()
                    lastTargetLeft = startLeft
                    lastTargetTop = startTop

                    activePointerId = event.getPointerId(0)
                    zone = ZONE_NONE
                    downRawX = event.rawX
                    downRawY = event.rawY

                    enterInteractiveStage(nonTouchable = false)

                    leftCornerHandle.setState(
                        if (isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
                        isLeft
                    )
                    rightCornerHandle.setState(
                        if (!isLeft) WindowChromeTheme.ARC_ACTIVE else WindowChromeTheme.ARC_IDLE,
                        !isLeft
                    )
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    return@setOnTouchListener true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ptrIdx = event.findPointerIndex(activePointerId)
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID || ptrIdx < 0) {
                        return@setOnTouchListener true
                    }

                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val outDx = if (isLeft) -dx else dx
                    val outDy = dy

                    val a = outDx / startW.toFloat().coerceAtLeast(1f)
                    val b = outDy / startH.toFloat().coerceAtLeast(1f)
                    val denom = abs(a) + abs(b)
                    val scaleDelta = if (denom > 1e-5f) (a * abs(a) + b * abs(b)) / denom else 0f
                    val rawNewW = startW * (1f + scaleDelta)

                    val ratio = contentAspectRatio()
                    val minW = (minNormalWidth() / 2) * 2
                    val maxEffectiveW = (min(maxNormalWidth(), (maxNormalHeight() * ratio).roundToInt()) / 2) * 2
                    val minTop = statusBarHeightPx.toFloat()
                    val maxBottom = realScreenHeight - navBarHeightPx - 4f * density

                    val visW: Float
                    val visH: Float
                    val newZone: Int
                    when {
                        rawNewW > maxEffectiveW -> {
                            val overMax = rawNewW - maxEffectiveW
                            val elasticCapH = (realScreenHeight - statusBarHeightPx - navBarHeightPx - 8f * density)
                                .coerceAtLeast(maxNormalHeight().toFloat())
                            val elasticCapW = min(
                                realScreenWidth * 0.97f,
                                elasticCapH * ratio
                            ).coerceAtLeast(maxEffectiveW.toFloat())
                            val maxExtraW = (elasticCapW - maxEffectiveW).coerceAtLeast(24f * density)
                            val dampedExtraW = maxExtraW * (overMax / (overMax + 110f * density))
                            visW = maxEffectiveW + dampedExtraW
                            visH = (visW / ratio).coerceAtMost(elasticCapH)
                            newZone = if (overMax >= overPullTriggerPx ||
                                (event.rawY >= realScreenHeight - 40f * density && overMax > 6f * density)
                            ) ZONE_FULLSCREEN else ZONE_NONE
                        }
                        rawNewW < minW -> {
                            val underMin = minW - rawNewW
                            val shrinkDelta = 0.24f * (underMin / (underMin + 76f * density))
                            val sc = (1f - shrinkDelta).coerceIn(0.76f, 1f)
                            visW = minW * sc
                            visH = (minW / ratio) * sc
                            newZone = if (underMin >= overPullTriggerPx) ZONE_MINI else ZONE_NONE
                        }
                        else -> {
                            visW = rawNewW
                            visH = (rawNewW / ratio).coerceAtMost(maxNormalHeight().toFloat())
                            newZone = ZONE_NONE
                        }
                    }

                    val sidePad = 8f * density
                    val desiredLeft = if (isLeft) startRight - visW else startLeft
                    val minLeft = min(startLeft, sidePad)
                    val maxLeft = (max(startRight, realScreenWidth - sidePad) - visW).coerceAtLeast(minLeft)
                    val visLeft = desiredLeft.coerceIn(minLeft, maxLeft)
                    var visTop = startTop
                    if (visTop + visH > maxBottom) {
                        visTop = (maxBottom - visH).coerceAtLeast(minTop)
                    }

                    lastTargetW = visW
                    lastTargetH = visH
                    lastTargetLeft = visLeft
                    lastTargetTop = visTop
                    applyZoneFeedback(newZone)
                    applyStageTransform(visLeft, visTop, visW, visH, onScreenRadiusPx = cornerRadiusPx)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) {
                        resetHandleColors()
                        val ratio = contentAspectRatio()
                        val minW = (minNormalWidth() / 2) * 2
                        val maxEffectiveW = (min(maxNormalWidth(), (maxNormalHeight() * ratio).roundToInt()) / 2) * 2
                        val clampedW = lastTargetW.roundToInt().coerceIn(minW, maxEffectiveW)
                        val clampedH = (clampedW / ratio).roundToInt().coerceAtMost(maxNormalHeight())
                        val finalLeft = if (isLeft) startRight - clampedW else startLeft
                        finishResizeToBounds(clampedW, clampedH, finalLeft, lastTargetTop, animate = true)
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        zone = ZONE_NONE
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@setOnTouchListener true
                    activePointerId = MotionEvent.INVALID_POINTER_ID

                    val ratio = contentAspectRatio()
                    val minW = (minNormalWidth() / 2) * 2
                    val maxEffectiveW = (min(maxNormalWidth(), (maxNormalHeight() * ratio).roundToInt()) / 2) * 2
                    val maxEffectiveH = ((((maxEffectiveW / ratio).roundToInt().coerceAtMost(maxNormalHeight())) + 1) / 2) * 2

                    when (zone) {
                        ZONE_MINI -> {
                            val visCenterX = stageVisLeft + stageVisW / 2f
                            enterMiniMode(
                                dockOnLeft = visCenterX <= realScreenWidth / 2f,
                                preserveNormalW = startW,
                                preserveNormalH = startH,
                                preserveNormalX = startLpX,
                                preserveNormalY = startLpY
                            )
                        }
                        ZONE_FULLSCREEN -> {
                            resetHandleColors()
                            savedNormalW = maxEffectiveW
                            savedNormalH = maxEffectiveH
                            isExpandingToFullscreen = true
                            isAnimating = true
                            startSurfaceControlledExpand()
                        }
                        else -> {
                            resetHandleColors()
                            if (stageVisW > maxEffectiveW) {
                                val rawToLeft = if (isLeft) startRight - maxEffectiveW else startLeft
                                finishResizeToBounds(maxEffectiveW, maxEffectiveH, rawToLeft, stageVisTop, animate = true)
                            } else if (stageVisW < minW) {
                                val minH = ((((minW / ratio).roundToInt()) + 1) / 2) * 2
                                val rawToLeft = if (isLeft) startRight - minW else startLeft
                                finishResizeToBounds(minW, minH, rawToLeft, stageVisTop, animate = true)
                            } else {
                                val finalW = (stageVisW.roundToInt() / 2) * 2
                                val finalH = (((finalW / ratio).roundToInt().coerceAtMost(maxNormalHeight())) / 2) * 2
                                finishResizeToBounds(finalW, finalH, stageVisLeft, stageVisTop, animate = false)
                            }
                        }
                    }
                    zone = ZONE_NONE
                }
                MotionEvent.ACTION_CANCEL -> {
                    elasticSnapAnim?.cancel()
                    elasticSnapAnim = null
                    resetHandleColors()
                    val ratio = contentAspectRatio()
                    val minW = (minNormalWidth() / 2) * 2
                    val maxEffectiveW = (min(maxNormalWidth(), (maxNormalHeight() * ratio).roundToInt()) / 2) * 2
                    val clampedW = stageVisW.roundToInt().coerceIn(minW, maxEffectiveW)
                    val clampedH = (clampedW / ratio).roundToInt().coerceAtMost(maxNormalHeight())
                    val finalLeft = if (isLeft) startRight - clampedW else startLeft
                    finishResizeToBounds(clampedW, clampedH, finalLeft, stageVisTop, animate = true)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    zone = ZONE_NONE
                }
            }
            true
        }
    }

    private fun animateAndCloseToBackground(slideDown: Boolean = false) {
        if (isDestroyed || isClosing) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        cancelCardAnimations()
        borderView.setAccentOverride(null, false)
        hidePopupMenu(immediate = true)
        hideActionHint()
        enterInteractiveStage(nonTouchable = true)
        isAnimating = true
        WindowRuntime.clearBackFocusIfMatches(displayId)

        val fromLeft = stageVisLeft
        val fromTop = stageVisTop
        val fromW = stageVisW.coerceAtLeast(2f)
        val fromH = stageVisH.coerceAtLeast(2f)
        val fromAlpha = cardContainer.alpha
        val scaleTarget = if (slideDown) 0.56f else 0.72f
        val toW = fromW * scaleTarget
        val toH = fromH * scaleTarget
        val cx = fromLeft + fromW / 2f
        val cy = fromTop + fromH / 2f
        val deltaY = if (slideDown) 88f * density else -48f * density
        val toLeft = cx - toW / 2f
        val toTop = cy + deltaY - toH / 2f

        closeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 175L
            interpolator = AccelerateInterpolator()
            addUpdateListener { anim ->
                if (!inInteractiveStage) return@addUpdateListener
                val f = anim.animatedValue as Float
                applyStageTransform(
                    lerp(fromLeft, toLeft, f),
                    lerp(fromTop, toTop, f),
                    lerp(fromW, toW, f),
                    lerp(fromH, toH, f),
                    onScreenRadiusPx = cornerRadiusPx,
                    cardAlpha = lerp(fromAlpha, 0f, f)
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    closeAnimator = null
                    isAnimating = false
                }
                override fun onAnimationEnd(animation: Animator) {
                    closeAnimator = null
                    isAnimating = false
                    if (!cancelled && !isDestroyed) {
                        AndroidTasks.closeWindowToBackground(this@WindowScene)
                    }
                }
            })
            start()
        }
    }

    // Mini mode & edge-hidden capsule (fixed: single WM resize + GPU scale + INVISIBLE edge hide)

    fun enterMiniMode(
        dockOnLeft: Boolean? = null,
        initialVx: Float = 0f,
        initialVy: Float = 0f,
        preserveNormalW: Int = -1,
        preserveNormalH: Int = -1,
        preserveNormalX: Int = Int.MIN_VALUE,
        preserveNormalY: Int = Int.MIN_VALUE
    ) {
        if (isDestroyed || isClosing || isFloating || isHidden || isExpandingToFullscreen) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        cancelCardAnimations()
        isAnimating = false
        hidePopupMenu(immediate = true)
        hideActionHint()
        borderView.setAccentOverride(null, false)

        val curBounds = getScreenBounds()
        val fromW = curBounds.width().coerceAtLeast(2).toFloat()
        val fromH = curBounds.height().coerceAtLeast(2).toFloat()
        val startCenterX = curBounds.exactCenterX() - realScreenWidth / 2f
        val startCenterY = curBounds.exactCenterY() - realScreenHeight / 2f

        savedNormalX = if (preserveNormalX != Int.MIN_VALUE) preserveNormalX else (startCenterX).roundToInt()
        savedNormalY = if (preserveNormalY != Int.MIN_VALUE) preserveNormalY else (curBounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
        savedNormalW = if (preserveNormalW > 0) preserveNormalW else curBounds.width().coerceAtLeast(2)
        savedNormalH = if (preserveNormalH > 0) preserveNormalH else curBounds.height().coerceAtLeast(2)

        val onLeft = dockOnLeft ?: (startCenterX <= 0f)
        val preferredY = if (abs(initialVy) > MINI_EDGE_VELOCITY) {
            if (initialVy < 0) miniTopY() else miniBottomY()
        } else {
            clampMiniY(startCenterY.roundToInt())
        }
        val target = resolveMiniSlot(onLeft, preferredY)
        lastMiniLocation = target.copyOf()

        isFloating = true
        WindowRuntime.clearBackFocusIfMatches(displayId)
        textureView.setOnTouchListener(miniTouchListener)

        // Fade normal chrome quickly during morph
        topPill.animate().cancel()
        leftCornerHandle.animate().cancel()
        rightCornerHandle.animate().cancel()
        topPill.animate().setStartDelay(0L).alpha(0f).setDuration(90L).withEndAction {
            if (isFloating) {
                topPill.visibility = View.GONE
                topPill.alpha = 1f
            }
        }.start()
        leftCornerHandle.animate().setStartDelay(0L).alpha(0f).setDuration(90L).withEndAction {
            if (isFloating) {
                leftCornerHandle.visibility = View.GONE
                leftCornerHandle.alpha = 1f
            }
        }.start()
        rightCornerHandle.animate().setStartDelay(0L).alpha(0f).setDuration(90L).withEndAction {
            if (isFloating) {
                rightCornerHandle.visibility = View.GONE
                rightCornerHandle.alpha = 1f
            }
        }.start()

        val startVisRadius = cornerRadiusPx
        val compactRadius = WindowChromeTheme.CORNER_RADIUS_COMPACT_DP * density
        val endW = hangUpViewWidth.toFloat()
        val endH = hangUpViewHeight.toFloat()

        applyDimPolicy(updateNow = false)
        enterInteractiveStage(nonTouchable = true)

        var curW = fromW
        var curH = fromH
        var curRadius = startVisRadius
        var curCx = startCenterX
        var curCy = startCenterY
        activeMiniSpringSettled = false
        activeMiniMorphSettled = false

        fun updateMiniStage() {
            if (!inInteractiveStage || isDestroyed || !isFloating || isHidden) return
            val left = realScreenWidth / 2f + curCx - curW / 2f
            val top = realScreenHeight / 2f + curCy - curH / 2f
            applyStageTransform(left, top, curW, curH, onScreenRadiusPx = curRadius, cardAlpha = 1f)
        }

        fun maybeFinishMiniStage() {
            if (!activeMiniSpringSettled || !activeMiniMorphSettled) return
            if (isDestroyed || !isFloating || isHidden) return
            applyMiniChromeLayout()
            exitInteractiveStage(hangUpViewWidth, hangUpViewHeight, target[0], target[1], touchable = true)
            lastMiniLocation = target.copyOf()
            textureView.invalidate()
        }

        miniMorphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = EXPAND_INTERPOLATOR
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curW = lerp(fromW, endW, f)
                curH = lerp(fromH, endH, f)
                curRadius = lerp(startVisRadius, compactRadius, f)
                updateMiniStage()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    miniMorphAnimator = null
                    activeMiniMorphSettled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    miniMorphAnimator = null
                    if (cancelled) return
                    curW = endW
                    curH = endH
                    curRadius = compactRadius
                    activeMiniMorphSettled = true
                    maybeFinishMiniStage()
                }
            })
            start()
        }

        springAnim = SpringAnimator(
            stiffness = 250f,
            dampingRatio = 0.82f,
            onUpdate = { sx, sy ->
                curCx = sx
                curCy = sy
                updateMiniStage()
            },
            onEnd = {
                springAnim = null
                curCx = target[0].toFloat()
                curCy = target[1].toFloat()
                activeMiniSpringSettled = true
                maybeFinishMiniStage()
            }
        ).also {
            it.start(startCenterX, target[0].toFloat(), initialVx * 0.35f, startCenterY, target[1].toFloat(), initialVy * 0.25f)
        }
    }

    fun restoreToNormalView(overrideAnchorX: Int = -1, overrideAnchorY: Int = -1) {
        if (isDestroyed || isClosing) return

        val wasHidden = isHidden
        val curBounds = getScreenBounds()
        val liveFromLeft = curBounds.left.toFloat()
        val liveFromTop = curBounds.top.toFloat()
        val liveFromW = curBounds.width().coerceAtLeast(2).toFloat()
        val liveFromH = curBounds.height().coerceAtLeast(2).toFloat()

        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        cancelCardAnimations()

        val fromW: Float
        val fromH: Float
        val fromCx: Float
        val fromCy: Float
        if (wasHidden) {
            HiddenDock.unregisterHiddenWindow(this, animateRetract = true)
            isHidden = false
            rootView.visibility = View.VISIBLE
            fromW = hangUpViewWidth * 0.55f
            fromH = hangUpViewHeight * 0.55f
            fromCx = ((realScreenWidth - hangUpViewWidth * 0.45f) / 2f) * if (hangUpPosition[0]) -1f else 1f
            fromCy = if (inInteractiveStage) (liveFromTop + liveFromH / 2f - realScreenHeight / 2f) else windowLayoutParams.y.toFloat()
        } else {
            if (!isFloating) {
                if (overrideAnchorX >= 0 && overrideAnchorY >= 0) {
                    moveToAnchor(overrideAnchorX, overrideAnchorY)
                }
                WindowRuntime.onWindowInteracted(displayId)
                return
            }
            fromW = liveFromW
            fromH = liveFromH
            fromCx = liveFromLeft + liveFromW / 2f - realScreenWidth / 2f
            fromCy = liveFromTop + liveFromH / 2f - realScreenHeight / 2f
        }

        val endW = (savedNormalW.takeIf { it > 0 } ?: normalWidth).coerceAtLeast(2)
        val endH = (savedNormalH.takeIf { it > 0 } ?: normalHeight).coerceAtLeast(2)
        val targetPos = if (overrideAnchorX >= 0 && overrideAnchorY >= 0) {
            clampInitialAnchorLp(overrideAnchorX, overrideAnchorY, endW, endH)
        } else {
            val savedCenterX = (realScreenWidth / 2f + savedNormalX).roundToInt()
            val savedCenterY = (realScreenHeight / 2f + savedNormalY).roundToInt()
            clampInitialAnchorLp(savedCenterX, savedCenterY, endW, endH)
        }

        isFloating = false
        normalWidth = endW
        normalHeight = endH
        savedNormalX = targetPos[0]
        savedNormalY = targetPos[1]

        applyNormalChromeLayout()
        updateTopPillWidth(endW)
        topPill.alpha = 0f
        leftCornerHandle.alpha = 0f
        rightCornerHandle.alpha = 0f
        attachNormalTouchHandlers()
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        applyDimPolicy(updateNow = false)

        val compactRadius = WindowChromeTheme.CORNER_RADIUS_COMPACT_DP * density
        val targetNormalRadius = computeEffectiveCornerRadius()

        // Switch rootView to fullscreen GPU stage laid out at endW x endH in ONE updateViewLayout.
        inInteractiveStage = true
        stageBaseW = endW
        stageBaseH = endH
        cardContainer.layoutParams = FrameLayout.LayoutParams(
            endW,
            endH,
            Gravity.TOP or physicalLeftGravity()
        )
        cardContainer.pivotX = 0f
        cardContainer.pivotY = 0f
        val startLeft = realScreenWidth / 2f + fromCx - fromW / 2f
        val startTop = realScreenHeight / 2f + fromCy - fromH / 2f
        applyStageTransform(startLeft, startTop, fromW, fromH, onScreenRadiusPx = compactRadius, cardAlpha = 1f)

        windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windowLayoutParams.width = realScreenWidth
        windowLayoutParams.height = realScreenHeight
        windowLayoutParams.x = 0
        windowLayoutParams.y = 0
        safeUpdateLayout(rootView, windowLayoutParams)
        textureView.invalidate()
        WindowRuntime.onWindowInteracted(displayId)

        topPill.animate().cancel()
        leftCornerHandle.animate().cancel()
        rightCornerHandle.animate().cancel()
        topPill.animate().setStartDelay(70L).alpha(1f).setDuration(140L).setInterpolator(DecelerateInterpolator()).start()
        leftCornerHandle.animate().setStartDelay(70L).alpha(1f).setDuration(140L).setInterpolator(DecelerateInterpolator()).start()
        rightCornerHandle.animate().setStartDelay(70L).alpha(1f).setDuration(140L).setInterpolator(DecelerateInterpolator()).start()

        var curW = fromW
        var curH = fromH
        var curRadius = compactRadius
        var curCx = fromCx
        var curCy = fromCy
        activeMiniSpringSettled = false
        activeMiniMorphSettled = false

        fun updateRestoreStage() {
            if (!inInteractiveStage || isDestroyed || isFloating || isHidden) return
            val left = realScreenWidth / 2f + curCx - curW / 2f
            val top = realScreenHeight / 2f + curCy - curH / 2f
            applyStageTransform(left, top, curW, curH, onScreenRadiusPx = curRadius, cardAlpha = 1f)
        }

        fun maybeFinishRestoreStage() {
            if (!activeMiniSpringSettled || !activeMiniMorphSettled) return
            if (isDestroyed || isClosing || isFloating || isHidden) return
            exitInteractiveStage(endW, endH, targetPos[0], targetPos[1], touchable = true)
            textureView.invalidate()
        }

        miniMorphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = EXPAND_INTERPOLATOR
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curW = lerp(fromW, endW.toFloat(), f)
                curH = lerp(fromH, endH.toFloat(), f)
                curRadius = lerp(compactRadius, targetNormalRadius, f)
                updateRestoreStage()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    miniMorphAnimator = null
                    activeMiniMorphSettled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    miniMorphAnimator = null
                    if (cancelled) return
                    curW = endW.toFloat()
                    curH = endH.toFloat()
                    curRadius = targetNormalRadius
                    activeMiniMorphSettled = true
                    maybeFinishRestoreStage()
                }
            })
            start()
        }

        springAnim = SpringAnimator(
            stiffness = 260f,
            dampingRatio = 0.82f,
            onUpdate = { sx, sy ->
                curCx = sx
                curCy = sy
                updateRestoreStage()
            },
            onEnd = {
                springAnim = null
                curCx = targetPos[0].toFloat()
                curCy = targetPos[1].toFloat()
                activeMiniSpringSettled = true
                maybeFinishRestoreStage()
            }
        ).also {
            it.start(fromCx, targetPos[0].toFloat(), 0f, fromCy, targetPos[1].toFloat(), 0f)
        }
    }

    private fun miniEdgeX(onLeft: Boolean): Int {
        return if (onLeft) (realScreenWidth - hangUpViewWidth - miniScreenPaddingX) / -2
        else (realScreenWidth - hangUpViewWidth - miniScreenPaddingX) / 2
    }

    private fun miniTopY(): Int = (hangUpViewHeight - realScreenHeight + miniScreenPaddingY) / 2
    private fun miniBottomY(): Int = (realScreenHeight - hangUpViewHeight - miniScreenPaddingY) / 2

    private fun clampMiniY(targetY: Int): Int {
        val t = miniTopY()
        val b = miniBottomY()
        return targetY.coerceIn(min(t, b), max(t, b))
    }

    private fun genFloatViewLocation(): IntArray = intArrayOf(
        miniEdgeX(hangUpPosition[0]),
        if (hangUpPosition[1]) miniTopY() else miniBottomY()
    )

    private fun normalizeMiniLocation(location: IntArray): IntArray {
        val minX = miniEdgeX(true)
        val maxX = miniEdgeX(false)
        return intArrayOf(
            location[0].coerceIn(min(minX, maxX), max(minX, maxX)),
            clampMiniY(location[1])
        )
    }

    private fun isPastEdgeTuckZone(lpX: Int): Boolean {
        val tuckedEdgeDist = (realScreenWidth - hangUpViewWidth * 0.62f) / 2f
        return abs(lpX.toFloat()) >= tuckedEdgeDist
    }

    private fun slideUpAndClose() {
        if (isDestroyed || isClosing || isAnimating) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        cancelCardAnimations()
        hidePopupMenu(immediate = true)
        hideActionHint()
        applyDimPolicy(updateNow = false, forceDisable = true)
        enterInteractiveStage(nonTouchable = true)
        isAnimating = true
        val fromLeft = stageVisLeft
        val fromTop = stageVisTop
        val fromW = stageVisW.coerceAtLeast(2f)
        val fromH = stageVisH.coerceAtLeast(2f)
        val fromAlpha = cardContainer.alpha
        val targetTop = -fromH - 24f * density
        closeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160L
            interpolator = AccelerateInterpolator()
            addUpdateListener { anim ->
                if (!inInteractiveStage) return@addUpdateListener
                val f = anim.animatedValue as Float
                applyStageTransform(
                    fromLeft,
                    lerp(fromTop, targetTop, f),
                    fromW,
                    fromH,
                    onScreenRadiusPx = cornerRadiusPx,
                    cardAlpha = lerp(fromAlpha, 0f, f)
                )
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    closeAnimator = null
                    isAnimating = false
                }
                override fun onAnimationEnd(animation: Animator) {
                    closeAnimator = null
                    isAnimating = false
                    if (!cancelled && !isDestroyed) {
                        AndroidTasks.closeWindowToBackground(this@WindowScene)
                    }
                }
            })
            start()
        }
    }

    private val miniTouchListener = object : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startLeft = 0f
        private var startTop = 0f
        private var curLpX = 0
        private var curLpY = 0
        private var isMoved = false
        private var tuckedPreview = false
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var velocityTracker: VelocityTracker? = null

        override fun onTouch(v: View?, event: MotionEvent): Boolean {
            if (isDestroyed || isClosing || isHidden) return true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    cancelCoalescedLayout()
                    cancelCardAnimations()
                    cardContainer.alpha = 1f
                    WindowRuntime.onWindowInteracted(displayId)
                    activePointerId = event.getPointerId(0)
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    trackRawMovement(velocityTracker, event)
                    val curBounds = getScreenBounds()
                    startLeft = curBounds.left.toFloat()
                    startTop = curBounds.top.toFloat()
                    curLpX = (curBounds.exactCenterX() - realScreenWidth / 2f).roundToInt()
                    curLpY = (curBounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isMoved = false
                    tuckedPreview = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID ||
                        event.findPointerIndex(activePointerId) < 0
                    ) return true
                    trackRawMovement(velocityTracker, event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isMoved && hypot(dx, dy) >= touchSlop) {
                        isMoved = true
                        enterInteractiveStage(nonTouchable = false)
                    }
                    if (isMoved) {
                        val left = startLeft + dx
                        val top = startTop + dy
                        curLpX = (left + hangUpViewWidth / 2f - realScreenWidth / 2f).roundToInt()
                        curLpY = (top + hangUpViewHeight / 2f - realScreenHeight / 2f).roundToInt()
                        val inTuck = isPastEdgeTuckZone(curLpX)
                        if (inTuck != tuckedPreview) {
                            tuckedPreview = inTuck
                            runCatching { rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                        }
                        applyStageTransform(
                            left,
                            top,
                            hangUpViewWidth.toFloat(),
                            hangUpViewHeight.toFloat(),
                            onScreenRadiusPx = cornerRadiusPx,
                            cardAlpha = if (tuckedPreview) 0.72f else 1f
                        )
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        if (isMoved && inInteractiveStage) {
                            val dest = resolveMiniSlot(curLpX <= 0, clampMiniY(curLpY))
                            exitInteractiveStage(hangUpViewWidth, hangUpViewHeight, dest[0], dest[1], touchable = true)
                            lastMiniLocation = dest
                        }
                        isMoved = false
                        tuckedPreview = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) return true
                    trackRawMovement(velocityTracker, event)
                    velocityTracker?.computeCurrentVelocity(
                        1000,
                        ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
                    )
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    cancelCardAnimations()

                    if (!isMoved) {
                        cardContainer.alpha = 1f
                        restoreToNormalView()
                        return true
                    }

                    // Drag mini window to top 10% -> keep-alive background close
                    if (event.rawY <= realScreenHeight * 0.10f) {
                        slideUpAndClose()
                        isMoved = false
                        tuckedPreview = false
                        return true
                    }

                    val targetY = when {
                        abs(vy) > MINI_EDGE_VELOCITY -> if (vy < 0) miniTopY() else miniBottomY()
                        else -> clampMiniY(curLpY)
                    }
                    val outwardLeft = (curLpX < 0 && vx < -EDGE_HIDE_FLING_VELOCITY)
                    val outwardRight = (curLpX > 0 && vx > EDGE_HIDE_FLING_VELOCITY)
                    val shouldHide = tuckedPreview || isPastEdgeTuckZone(curLpX) || outwardLeft || outwardRight

                    if (shouldHide) {
                        val onLeft = if (outwardLeft) true else if (outwardRight) false else curLpX <= 0
                        collapseToHidden(onLeft = onLeft, targetY = targetY)
                    } else {
                        val preferLeft = if (abs(vx) > MINI_EDGE_VELOCITY) vx < 0 else curLpX <= 0
                        val dest = resolveMiniSlot(preferLeft, targetY)
                        val targetX = dest[0]
                        val resolvedY = dest[1]
                        val startCx = curLpX.toFloat()
                        val startCy = curLpY.toFloat()
                        val startAlpha = cardContainer.alpha
                        springAnim = SpringAnimator(
                            onUpdate = { sx, sy ->
                                if (!inInteractiveStage) return@SpringAnimator
                                val left = realScreenWidth / 2f + sx - hangUpViewWidth / 2f
                                val top = realScreenHeight / 2f + sy - hangUpViewHeight / 2f
                                applyStageTransform(
                                    left, top,
                                    hangUpViewWidth.toFloat(), hangUpViewHeight.toFloat(),
                                    onScreenRadiusPx = cornerRadiusPx,
                                    cardAlpha = 1f
                                )
                            },
                            onEnd = {
                                springAnim = null
                                if (!isDestroyed && !isClosing && isFloating && !isHidden && inInteractiveStage) {
                                    exitInteractiveStage(hangUpViewWidth, hangUpViewHeight, targetX, resolvedY, touchable = true)
                                    lastMiniLocation = dest
                                }
                            }
                        ).also {
                            if (startAlpha != 1f) cardContainer.alpha = 1f
                            it.start(startCx, targetX.toFloat(), vx, startCy, resolvedY.toFloat(), vy)
                        }
                    }
                    isMoved = false
                    tuckedPreview = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    cancelCardAnimations()
                    if (isMoved && inInteractiveStage) {
                        val dest = resolveMiniSlot(curLpX <= 0, clampMiniY(curLpY))
                        exitInteractiveStage(hangUpViewWidth, hangUpViewHeight, dest[0], dest[1], touchable = true)
                        lastMiniLocation = dest
                    }
                    isMoved = false
                    tuckedPreview = false
                }
            }
            return true
        }

        private fun collapseToHidden(onLeft: Boolean, targetY: Int) {
            hangUpPosition[0] = onLeft
            hangUpPosition[1] = targetY <= 0
            lastMiniLocation = intArrayOf(miniEdgeX(onLeft), targetY)
            isHidden = true

            applyDimPolicy(updateNow = false)
            enterInteractiveStage(nonTouchable = true)
            val fromLeft = stageVisLeft
            val fromTop = stageVisTop
            val fromW = stageVisW.coerceAtLeast(2f)
            val fromH = stageVisH.coerceAtLeast(2f)
            val fromAlpha = cardContainer.alpha
            val toW = fromW * 0.86f
            val toH = fromH * 0.86f
            val toLeft = if (onLeft) -toW - 12f * density else realScreenWidth + 12f * density
            val toTop = realScreenHeight / 2f + targetY - toH / 2f

            closeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 165L
                interpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
                addUpdateListener { anim ->
                    if (!inInteractiveStage || !isHidden || isDestroyed) return@addUpdateListener
                    val f = anim.animatedValue as Float
                    applyStageTransform(
                        lerp(fromLeft, toLeft, f),
                        lerp(fromTop, toTop, f),
                        lerp(fromW, toW, f),
                        lerp(fromH, toH, f),
                        onScreenRadiusPx = cornerRadiusPx,
                        cardAlpha = lerp(fromAlpha, 0f, f)
                    )
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                        closeAnimator = null
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        closeAnimator = null
                        if (!cancelled && isHidden && !isDestroyed) {
                            rootView.visibility = View.INVISIBLE
                            exitInteractiveStage(
                                hangUpViewWidth,
                                hangUpViewHeight,
                                miniEdgeX(onLeft),
                                targetY,
                                touchable = false
                            )
                        }
                    }
                })
                start()
            }

            pendingHiddenCapsuleRunnable?.let(mainHandler::removeCallbacks)
            pendingHiddenCapsuleRunnable = Runnable {
                pendingHiddenCapsuleRunnable = null
                if (isHidden && !isDestroyed && !isClosing) {
                    HiddenDock.registerHiddenWindow(this@WindowScene, onRight = !onLeft, targetY = targetY)
                }
            }.also {
                mainHandler.postDelayed(it, 80L)
            }
        }
    }

    // Orientation rotation

    private fun toggleVirtualDisplayRotation() {
        virtualDisplayRotation = if (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_PORTRAIT) {
            VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        } else {
            VIRTUAL_DISPLAY_ROTATION_PORTRAIT
        }
        onFreeFormRotationChanged()
    }

    fun setVirtualDisplayRotation(rotation: Int) {
        if (isDestroyed || isClosing || config.manualRotation) return
        val target = when (rotation) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> VIRTUAL_DISPLAY_ROTATION_PORTRAIT
            else -> return
        }
        if (target != virtualDisplayRotation) {
            virtualDisplayRotation = target
            mainHandler.post { onFreeFormRotationChanged() }
        }
    }

    private fun onFreeFormRotationChanged() {
        if (isDestroyed || isClosing || isExpandingToFullscreen) return
        cancelSpringAnimations(finalizeMiniLayout = true)
        cancelCoalescedLayout()
        hidePopupMenu(immediate = true)
        cancelCardAnimations()
        val curBounds = getScreenBounds()
        val oldW = curBounds.width().coerceAtLeast(1)
        val oldH = curBounds.height().coerceAtLeast(1)
        if (inInteractiveStage) {
            val lpX = (curBounds.exactCenterX() - realScreenWidth / 2f).roundToInt()
            val lpY = (curBounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
            exitInteractiveStage(oldW, oldH, lpX, lpY, touchable = !isHidden)
        }
        session.cancelCapture()
        if (isFloating || isHidden || !textureView.isAvailable) {
            applyRotation(oldW, oldH)
            return
        }
        session.capture(oldW, oldH) { frame ->
            if (!active || isExpandingToFullscreen) {
                frame?.recycle()
                return@capture
            }
            if (frame != null && !isFloating && !isHidden) {
                snapshotBridgeView.animate().cancel()
                snapshotBridgeView.aspectRatio = oldW.toFloat() / oldH
                snapshotBridgeView.setSnapshot(frame, recycleOnClear = true)
            } else frame?.recycle()
            applyRotation(oldW, oldH)
        }
    }

    private fun applyRotation(oldW: Int, oldH: Int) {
        val longSide = max(displayWidth, displayHeight)
        val shortSide = min(displayWidth, displayHeight)
        if (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_PORTRAIT) {
            displayWidth = shortSide
            displayHeight = longSide
        } else {
            displayWidth = longSide
            displayHeight = shortSide
        }
        initMiniSize()
        computeInitialNormalSize()
        val clampedSaved = clampNormalLp(savedNormalX, savedNormalY, normalWidth, normalHeight)
        savedNormalW = normalWidth
        savedNormalH = normalHeight
        savedNormalX = clampedSaved[0]
        savedNormalY = clampedSaved[1]
        session.resize(displayWidth, displayHeight, displayDpi)
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
            ?: textureView.surfaceTexture?.setDefaultBufferSize(displayWidth, displayHeight)

        if (isFloating || isHidden) {
            cornerRadiusPx = WindowChromeTheme.CORNER_RADIUS_COMPACT_DP * density
            outlineRadiusPx = cornerRadiusPx
            cardContainer.invalidateOutline()
            val norm = normalizeMiniLocation(getMiniLocation())
            val target = if (isHidden) norm else resolveMiniSlot(hangUpPosition[0], norm[1])
            lastMiniLocation = target.copyOf()
            windowLayoutParams.width = hangUpViewWidth
            windowLayoutParams.height = hangUpViewHeight
            windowLayoutParams.x = target[0]
            windowLayoutParams.y = target[1]
            safeUpdateLayout(rootView, windowLayoutParams)
        } else {
            cornerRadiusPx = computeEffectiveCornerRadius()
            leftCornerHandle.setCornerRadiusPx(cornerRadiusPx)
            rightCornerHandle.setCornerRadiusPx(cornerRadiusPx)
            updateTopPillWidth(normalWidth)
            updateChromeStyle()
            val clamped = clampNormalLp(windowLayoutParams.x, windowLayoutParams.y, normalWidth, normalHeight)
            windowLayoutParams.width = normalWidth
            windowLayoutParams.height = normalHeight
            windowLayoutParams.x = clamped[0]
            windowLayoutParams.y = clamped[1]
            savedNormalW = normalWidth
            savedNormalH = normalHeight
            savedNormalX = clamped[0]
            savedNormalY = clamped[1]
            safeUpdateLayout(rootView, windowLayoutParams)

            cancelCardAnimations()
            cardContainer.pivotX = normalWidth / 2f
            cardContainer.pivotY = normalHeight / 2f
            cardContainer.scaleX = (oldW.toFloat() / normalWidth.coerceAtLeast(1)).coerceIn(0.65f, 1.35f)
            cardContainer.scaleY = (oldH.toFloat() / normalHeight.coerceAtLeast(1)).coerceIn(0.65f, 1.35f)
            cardContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(230L)
                .setInterpolator(EXPAND_INTERPOLATOR)
                .start()
            fadeOutSnapshotBridge(150L)
        }
    }

    private fun onScreenOrientationChanged() {
        if (isDestroyed || isClosing || isExpandingToFullscreen) return
        cancelSpringAnimations(finalizeMiniLayout = true)
        cancelCoalescedLayout()
        hidePopupMenu(immediate = true)
        cancelCardAnimations()
        if (inInteractiveStage) {
            val b = getScreenBounds()
            exitInteractiveStage(
                b.width().coerceAtLeast(2),
                b.height().coerceAtLeast(2),
                (b.exactCenterX() - realScreenWidth / 2f).roundToInt(),
                (b.exactCenterY() - realScreenHeight / 2f).roundToInt(),
                touchable = !isHidden
            )
        }
        refreshDisplayMetricsCache()
        initMiniSize()
        computeInitialNormalSize()
        if (isFloating || isHidden) {
            val clampedSaved = clampNormalLp(savedNormalX, savedNormalY, normalWidth, normalHeight)
            savedNormalW = normalWidth
            savedNormalH = normalHeight
            savedNormalX = clampedSaved[0]
            savedNormalY = clampedSaved[1]
            val norm = normalizeMiniLocation(getMiniLocation())
            val target = if (isHidden) norm else resolveMiniSlot(hangUpPosition[0], norm[1])
            lastMiniLocation = target.copyOf()
            windowLayoutParams.width = hangUpViewWidth
            windowLayoutParams.height = hangUpViewHeight
            windowLayoutParams.x = target[0]
            windowLayoutParams.y = target[1]
            safeUpdateLayout(rootView, windowLayoutParams)
        } else {
            val clamped = clampNormalLp(windowLayoutParams.x, windowLayoutParams.y, normalWidth, normalHeight)
            windowLayoutParams.width = normalWidth
            windowLayoutParams.height = normalHeight
            windowLayoutParams.x = clamped[0]
            windowLayoutParams.y = clamped[1]
            savedNormalW = normalWidth
            savedNormalH = normalHeight
            savedNormalX = clamped[0]
            savedNormalY = clamped[1]
            updateTopPillWidth(normalWidth)
            safeUpdateLayout(rootView, windowLayoutParams)
        }
    }

    // A task moves back to the primary display once. Transition completion and
    // cancellation share the same release path, including orientation changes.
    private var expansion: FullscreenTransition? = null

    private fun cancelExpandForOrientationChange() {
        if (!isExpandingToFullscreen || isDestroyed) return
        if (session.capturing) {
            // Rotation can preempt the preview before the task has moved.
            session.cancelCapture()
            if (!AndroidTasks.moveTaskFromDisplayToDefault(displayId, taskId)) return reopenFullscreen()
        }
        expansion?.complete() ?: finishAfterSurfaceExpand()
    }

    private fun startSurfaceControlledExpand() {
        refreshDisplayMetricsCache()
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        hidePopupMenu(immediate = true)
        clearExpandFreezeLayer()
        WindowRuntime.clearBackFocusIfMatches(displayId)
        session.cancelCapture()
        // A committed exit never returns to this input surface. Keep the already drawn
        // texture at its measured size and transform its parent, with no GPU readback.
        val heldW = textureView.width
        val heldH = textureView.height
        if (initFinish && session.attached && heldW > 0 && heldH > 0 &&
            fixedSurfaceTexture?.holdForExit(textureView, heldW, heldH) == true
        ) {
            expandHeldBaseW = heldW
            beginExpansion(ExitPreview.HELD, heldW, heldH)
            return
        }
        expandHeldBaseW = 0
        session.capture(heldW.coerceAtLeast(1), heldH.coerceAtLeast(1)) { frame ->
            if (!active || !isExpandingToFullscreen) {
                frame?.recycle()
                return@capture
            }
            if (frame != null) {
                snapshotBridgeView.aspectRatio = contentAspectRatio()
                snapshotBridgeView.setSnapshot(frame, recycleOnClear = true)
                textureView.alpha = 0f
            }
            beginExpansion(if (frame == null) ExitPreview.NONE else ExitPreview.COPIED, heldW, heldH)
        }
    }

    private enum class ExitPreview { NONE, COPIED, HELD }

    private fun beginExpansion(preview: ExitPreview, heldW: Int = 0, heldH: Int = 0) {
        val hasPreview = preview != ExitPreview.NONE
        val held = preview == ExitPreview.HELD
        val task = WindowRuntime.getTopTaskIdOnDisplay(displayId).takeIf { it > 0 } ?: taskId
        val bounds = getScreenBounds()
        if (task <= 0 || bounds.isEmpty || realScreenWidth < 1 || realScreenHeight < 1) {
            return reopenFullscreen()
        }
        val path = ExpansionPath(bounds.left, bounds.top, bounds.width(), bounds.height(),
            realScreenWidth, realScreenHeight, cornerRadiusPx, 36f * density)
        resetChromeInverseScale()
        topPill.alpha = 0f
        leftCornerHandle.alpha = 0f
        rightCornerHandle.alpha = 0f
        borderView.setAccentOverride(null, false)
        borderView.alpha = 0f
        hideActionHint()
        textureView.setOnTouchListener(null)
        val wasStaged = inInteractiveStage
        inInteractiveStage = false
        stageBaseW = 0
        stageBaseH = 0
        // ExpansionPath uses physical screen coordinates even when layout direction is RTL.
        val leftEdge = if (rootView.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
        cardContainer.layoutParams = FrameLayout.LayoutParams(
            if (held && heldW > 0) heldW else path.screenWidth,
            if (held && heldH > 0) heldH else path.initialCrop,
            Gravity.TOP or leftEdge,
        )
        cardContainer.pivotX = 0f
        cardContainer.pivotY = 0f
        // A slow/empty producer must not place an empty virtual display above
        // the live task. Animate only the real layer when no preview was ready.
        if (hasPreview) applyPreview(path, held) else cardContainer.alpha = 0f
        val needWmUpdate = !wasStaged ||
            windowLayoutParams.width != path.screenWidth ||
            windowLayoutParams.height != path.screenHeight ||
            windowLayoutParams.x != 0 ||
            windowLayoutParams.y != 0 ||
            (windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0
        windowLayoutParams.apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            width = path.screenWidth
            height = path.screenHeight
            x = 0
            y = 0
        }
        applyDimPolicy(updateNow = false, forceDisable = true)
        if (needWmUpdate) {
            safeUpdateLayout(rootView, windowLayoutParams)
        }
        if (!AndroidTasks.moveTaskFromDisplayToDefault(displayId, task)) return reopenFullscreen()
        if (held) session.stopOutputAfterMove()
        val rotating = (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE) == screenIsPortrait()
        if (rotating || AndroidTasks.isTaskInActiveTransition(task)) {
            // Shell already animates the task in this case. Fade only our preview.
            if (!hasPreview) {
                AndroidTasks.restoreTaskSurfaceLayerAndFocus(task)
                return finishAfterSurfaceExpand()
            }
            cancelCardAnimations()
            cardContainer.animate().alpha(0f).setDuration(140L).setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (!isDestroyed) {
                        AndroidTasks.restoreTaskSurfaceLayerAndFocus(task)
                        finishAfterSurfaceExpand()
                    }
                }.start()
            mainHandler.postDelayed(fadeDeadline, 400L)
            return
        }
        val transition = FullscreenTransition(
            acquire = { AndroidTasks.getTaskSurfaceForAnimation(task) },
            restore = { AndroidTasks.restoreTaskSurfaceLayerAndFocus(task) },
            path, { if (hasPreview) applyPreview(it, held) }, ::finishAfterSurfaceExpand
        )
        expansion = transition
        runCatching { transition.play() }.onFailure { transition.complete() }
    }

    private val fadeDeadline = Runnable { finishAfterSurfaceExpand() }

    private fun reopenFullscreen() {
        componentName?.let {
            runCatching { AndroidHost.launch(it, userId, Display.DEFAULT_DISPLAY) }
                .onFailure { failure -> HostLog.w("Fullscreen launch failed", failure) }
        }
        finishAfterSurfaceExpand()
    }

    private fun applyPreview(path: ExpansionPath, held: Boolean) {
        if (path.previewAlpha == 0f && cardContainer.alpha == 0f) return
        val scale = if (held && expandHeldBaseW > 0) {
            (path.scale * path.screenWidth) / expandHeldBaseW.toFloat()
        } else if (held) {
            path.heldScale
        } else {
            path.scale
        }
        cardContainer.translationX = path.x
        cardContainer.translationY = path.y
        cardContainer.scaleX = scale
        cardContainer.scaleY = scale
        cardContainer.alpha = path.previewAlpha
        setVisualCornerRadius(path.radius, scale)
    }

    private fun finishAfterSurfaceExpand() {
        if (isDestroyed) return
        expansion = null
        isAnimating = false
        realDestroy()
    }

    private fun clearExpandFreezeLayer() {
        if (::snapshotBridgeView.isInitialized) {
            snapshotBridgeView.animate().cancel()
            snapshotBridgeView.clear()
        }
    }

    // Touch forwarding

    private fun forwardMotionEvent(event: MotionEvent) {
        if (!normal || displayId <= 0 || !textureView.isAvailable) return
        val width = textureView.width
        val height = textureView.height
        if (width == 0 || height == 0) return
        val copy = MotionEvent.obtain(event)
        try {
            touchMatrix.setScale(displayWidth.toFloat() / width, displayHeight.toFloat() / height)
            copy.transform(touchMatrix)
            AndroidHost.sendToWindow(copy, displayId)
        } catch (failure: Exception) {
            HostLog.w("Touch dispatch failed for display $displayId", failure)
        } finally {
            copy.recycle()
        }
    }

    private fun trackRawMovement(tracker: VelocityTracker?, event: MotionEvent) {
        val dx = event.rawX - event.x
        val dy = event.rawY - event.y
        event.offsetLocation(dx, dy)
        tracker?.addMovement(event)
        event.offsetLocation(-dx, -dy)
    }

    // Teardown

    fun realDestroy() {
        if (isDestroyed) return
        isDestroyed = true
        isClosing = true
        isPreparedForHandoff = false
        mainHandler.removeCallbacks(fadeDeadline)
        expansion?.complete(notify = false)
        expansion = null
        pendingTaskMoveRetryRunnable?.let(mainHandler::removeCallbacks)
        pendingTaskMoveRetryRunnable = null
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCoalescedLayout()
        if (::topPill.isInitialized) topPill.animate().cancel()
        if (::leftCornerHandle.isInitialized) leftCornerHandle.animate().cancel()
        if (::rightCornerHandle.isInitialized) rightCornerHandle.animate().cancel()
        cancelCardAnimations()
        if (::popupMenu.isInitialized) popupMenu.animate().cancel()
        clearExpandFreezeLayer()
        ScreenMonitor.unwatch(this)
        pendingHiddenCapsuleRunnable?.let(mainHandler::removeCallbacks)
        pendingHiddenCapsuleRunnable = null
        postArrivalFallbackRunnable?.let(mainHandler::removeCallbacks)
        postArrivalFallbackRunnable = null
        HiddenDock.unregisterHiddenWindow(this, animateRetract = false)
        if (::rootView.isInitialized) {
            rootView.removeCallbacks(initTimeoutRunnable)
            if (rootView.isAttachedToWindow) {
                val removedImmediate = runCatching {
                    AndroidHost.windowManager.removeViewImmediate(rootView)
                    true
                }.getOrDefault(false)
                if (!removedImmediate) {
                    runCatching { AndroidHost.windowManager.removeView(rootView) }
                }
            }
        }
        WindowRuntime.detach(this)
        session.release()
        val consumer = fixedSurfaceTexture
        fixedSurfaceTexture = null
        if (consumer != null && !consumer.isReleased &&
            (!::textureView.isInitialized || !textureView.isAttachedToWindow)
        ) runCatching { consumer.release() }
    }

    private fun cancelCardAnimations() {
        if (::cardContainer.isInitialized) {
            cardContainer.animate().setUpdateListener(null).setListener(null).cancel()
            cardContainer.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun cancelSpringAnimations(finalizeMiniLayout: Boolean = true) {
        springAnim?.cancel()
        springAnim = null
        elasticSnapAnim?.cancel()
        elasticSnapAnim = null
        topPreviewSizeAnim?.cancel()
        topPreviewSizeAnim = null
        topExpandEntryAnim?.cancel()
        topExpandEntryAnim = null
        bottomCloseEntryAnim?.cancel()
        bottomCloseEntryAnim = null
        stageSettleAnim?.cancel()
        stageSettleAnim = null
        closeAnimator?.cancel()
        closeAnimator = null
        activeMiniSpringSettled = true
        activeMiniMorphSettled = true
        miniMorphAnimator?.let { anim ->
            miniMorphAnimator = null
            anim.cancel()
            if (finalizeMiniLayout && !isDestroyed && isFloating && !isHidden) {
                applyMiniChromeLayout()
                val dest = lastMiniLocation.takeIf { it[0] != -1 || it[1] != -1 } ?: genFloatViewLocation()
                exitInteractiveStage(hangUpViewWidth, hangUpViewHeight, dest[0], dest[1], touchable = true)
            }
        }
        pendingHiddenCapsuleRunnable?.let(mainHandler::removeCallbacks)
        pendingHiddenCapsuleRunnable = null
    }

    private fun scheduleCoalescedLayout(w: Int, h: Int, x: Int, y: Int) {
        if (!pendingLayoutUpdate &&
            windowLayoutParams.width == w &&
            windowLayoutParams.height == h &&
            windowLayoutParams.x == x &&
            windowLayoutParams.y == y
        ) return
        pendingLpW = w
        pendingLpH = h
        pendingLpX = x
        pendingLpY = y
        if (!pendingLayoutUpdate) {
            pendingLayoutUpdate = true
            choreographer.postFrameCallback(layoutFrameCallback)
        }
    }

    private fun flushCoalescedLayout() {
        if (!pendingLayoutUpdate) return
        choreographer.removeFrameCallback(layoutFrameCallback)
        pendingLayoutUpdate = false
        if (isDestroyed || !::rootView.isInitialized || !rootView.isAttachedToWindow) return
        if (windowLayoutParams.width != pendingLpW ||
            windowLayoutParams.height != pendingLpH ||
            windowLayoutParams.x != pendingLpX ||
            windowLayoutParams.y != pendingLpY
        ) {
            windowLayoutParams.width = pendingLpW
            windowLayoutParams.height = pendingLpH
            windowLayoutParams.x = pendingLpX
            windowLayoutParams.y = pendingLpY
            safeUpdateLayout(rootView, windowLayoutParams)
        }
    }

    private fun cancelCoalescedLayout() {
        if (pendingLayoutUpdate) {
            choreographer.removeFrameCallback(layoutFrameCallback)
            pendingLayoutUpdate = false
        }
    }

    private fun safeUpdateLayout(view: View, lp: WindowManager.LayoutParams) {
        if (!isDestroyed && view.isAttachedToWindow) {
            runCatching { AndroidHost.windowManager.updateViewLayout(view, lp) }
        }
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

    // TextureView.SurfaceTextureListener

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        ensureVirtualDisplayAttached(surface)
    }

    fun attachPreparedSnapshot(bitmap: Bitmap) {
        if (!active || isExpandingToFullscreen || initFinish || !::snapshotBridgeView.isInitialized) {
            if (bitmap.config != Bitmap.Config.HARDWARE) bitmap.recycle()
            return
        }
        if (bitmap.isRecycled) return
        snapshotBridgeView.aspectRatio = contentAspectRatio()
        snapshotBridgeView.setSnapshot(bitmap)
        if (::textureView.isInitialized) {
            textureView.alpha = 1f
        }
    }

    /**
     * Flips cardContainer visible at exact Quickstep target bounds with zero WMS relayout,
     * so Launcher can tear down its Recents app leash behind an already-opaque frame.
     */
    fun revealPreparedOverlay(bounds: Rect?): Boolean {
        if (!active || !isPreparedForHandoff || !::rootView.isInitialized || !rootView.isAttachedToWindow) {
            return false
        }
        if (bounds != null && !bounds.isEmpty) {
            val ew = (bounds.width() / 2) * 2
            val eh = (bounds.height() / 2) * 2
            val lx = (bounds.centerX() - realScreenWidth / 2f).roundToInt()
            val ly = (bounds.centerY() - realScreenHeight / 2f).roundToInt()
            if (abs(windowLayoutParams.width - ew) > 1 ||
                abs(windowLayoutParams.height - eh) > 1 ||
                abs(windowLayoutParams.x - lx) > 1 ||
                abs(windowLayoutParams.y - ly) > 1
            ) {
                normalWidth = ew.coerceAtLeast(2)
                normalHeight = eh.coerceAtLeast(2)
                savedNormalW = normalWidth
                savedNormalH = normalHeight
                savedNormalX = lx
                savedNormalY = ly
                windowLayoutParams.width = normalWidth
                windowLayoutParams.height = normalHeight
                windowLayoutParams.x = lx
                windowLayoutParams.y = ly
                updateTopPillWidth(normalWidth)
                safeUpdateLayout(rootView, windowLayoutParams)
            }
        }
        if (::snapshotBridgeView.isInitialized && snapshotBridgeView.visibility != View.VISIBLE && taskId > 0) {
            AndroidTasks.captureLiveTaskPreview(taskId, userId)?.let { preview ->
                attachPreparedSnapshot(preview.bitmap)
            }
        }
        cardContainer.alpha = 1f
        cardContainer.scaleX = 1f
        cardContainer.scaleY = 1f
        isRevealedForHandoff = true
        cardContainer.invalidate()
        rootView.invalidate()
        return true
    }

    fun awaitRevealedFrame(onCommitted: () -> Unit) {
        if (isDestroyed || !::rootView.isInitialized || !rootView.isAttachedToWindow) {
            onCommitted()
            return
        }
        // postOnAnimation runs on the next VSYNC before ViewRootImpl traversal;
        // posting once from there ensures performDraw has submitted our frame to RenderThread.
        rootView.postOnAnimation {
            if (isDestroyed || !rootView.isAttachedToWindow) {
                onCommitted()
            } else {
                rootView.post { onCommitted() }
            }
        }
    }

    fun commitPreparedSwipeWindow() {
        if (isDestroyed || isClosing || !isPreparedForHandoff) return
        isPreparedForHandoff = false
        isFocusedWindow = true
        windowLayoutParams.alpha = 1f
        cardContainer.alpha = 1f
        windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        applyDimPolicy(updateNow = false)
        updateChromeStyle()
        safeUpdateLayout(rootView, windowLayoutParams)
        isRevealedForHandoff = true

        topPill.animate().cancel()
        leftCornerHandle.animate().cancel()
        rightCornerHandle.animate().cancel()
        topPill.animate().setStartDelay(0L).alpha(1f).setDuration(110L).setInterpolator(DecelerateInterpolator()).start()
        leftCornerHandle.animate().setStartDelay(0L).alpha(1f).setDuration(110L).setInterpolator(DecelerateInterpolator()).start()
        rightCornerHandle.animate().setStartDelay(0L).alpha(1f).setDuration(110L).setInterpolator(DecelerateInterpolator()).start()
        isAnimating = false

        if (session.attached) dispatchInitialTaskLaunch()
    }

    private fun dispatchInitialTaskLaunch() {
        if (WindowRuntime.getWindow(displayId) === this) return
        if (!WindowRuntime.attach(this)) return realDestroy()
        textureView.postDelayed(initTimeoutRunnable, 500L)

        if (taskId > 0) {
            val initialDelay = if (directToMini) MINI_TASK_MOVE_DELAY_MS else 0L
            val moveAction = {
                if (!isDestroyed && !isClosing && displayId >= 0) {
                    WindowRuntime.moveTaskToDisplay(taskId, displayId)
                }
            }
            if (initialDelay > 0L) mainHandler.postDelayed(moveAction, initialDelay) else moveAction()
            // Safety retry if task still hasn't moved and isn't currently waiting on a Shell Transition
            pendingTaskMoveRetryRunnable?.let(mainHandler::removeCallbacks)
            pendingTaskMoveRetryRunnable = Runnable {
                pendingTaskMoveRetryRunnable = null
                if (!isDestroyed && !isClosing && displayId >= 0 &&
                    !WindowRuntime.hasTaskOnDisplay(displayId) &&
                    !WindowRuntime.hasPendingMove(taskId)
                ) {
                    HostLog.d("$TAG: Retry moveTaskToDisplay($taskId -> $displayId) after transition settle")
                    WindowRuntime.moveTaskToDisplay(taskId, displayId)
                }
            }.also {
                mainHandler.postDelayed(it, initialDelay + 600L)
            }
        } else if (componentName != null && userId >= 0) {
            WindowRuntime.startComponent(this)
        }
    }

    private fun ensureVirtualDisplayAttached(surface: SurfaceTexture) {
        if (session.attached || !active) return
        runCatching {
            fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
                ?: surface.setDefaultBufferSize(displayWidth, displayHeight)
            displayId = session.connect(surface, displayWidth, displayHeight, displayDpi)
            if (!isPreparedForHandoff) dispatchInitialTaskLaunch()
        }.onFailure {
            HostLog.e("MiniWindow could not create its display", it)
            realDestroy()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        // Restore native VirtualDisplay buffer size immediately because TextureView.onSizeChanged
        // automatically overwrites SurfaceTexture default buffer size with the View dimensions.
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
            ?: if (displayWidth > 0 && displayHeight > 0) {
                surface.setDefaultBufferSize(displayWidth, displayHeight)
            } else Unit
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (::textureView.isInitialized) textureView.removeCallbacks(initTimeoutRunnable)
        postArrivalFallbackRunnable?.let(mainHandler::removeCallbacks)
        postArrivalFallbackRunnable = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        (surface as? WindowTexture)?.presented()
        if (!initFinish) {
            if (taskId > 0 && taskArrivedAtMs == 0L) {
                if (WindowRuntime.hasTaskOnDisplay(displayId)) {
                    markTaskArrivedOnDisplay()
                } else {
                    // Ignore blank/black SurfaceFlinger frames emitted before task arrives on this VD.
                    return
                }
            }
            updateFrameCount++
            postArrivalFrameCount++
            val elapsed = if (taskArrivedAtMs > 0L) SystemClock.uptimeMillis() - taskArrivedAtMs else 100L
            if (postArrivalFrameCount >= 2 || (postArrivalFrameCount >= 1 && elapsed >= 28L) || (taskId <= 0 && updateFrameCount >= 2)) {
                finishInitialReveal()
            }
        }
    }

    /**
     * Hardware-friendly aspect-matched snapshot bridge layer eliminating Frame-0 black flashes
     * and smoothing crossfades during swipe-up handoff, rotation, and fullscreen expand.
     */
    private class SnapshotBridgeView(
        context: Context,
        var aspectRatio: Float
    ) : View(context) {
        private var snapshot: Bitmap? = null
        private var recycleOwnedBitmap = false
        private val srcRect = Rect()
        private val dstRect = Rect()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setSnapshot(bmp: Bitmap, recycleOnClear: Boolean = false) {
            val prev = snapshot
            val prevOwned = recycleOwnedBitmap
            snapshot = bmp
            recycleOwnedBitmap = recycleOnClear
            alpha = 1f
            visibility = VISIBLE
            invalidate()
            if (prevOwned && prev != null && prev !== bmp && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
                prev.recycle()
            }
        }

        fun clear() {
            val prev = snapshot
            val prevOwned = recycleOwnedBitmap
            snapshot = null
            recycleOwnedBitmap = false
            visibility = GONE
            alpha = 0f
            invalidate()
            if (prevOwned && prev != null && !prev.isRecycled && prev.config != Bitmap.Config.HARDWARE) {
                prev.recycle()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = snapshot ?: return
            if (bmp.isRecycled || width <= 0 || height <= 0) return
            val targetRatio = aspectRatio.coerceAtLeast(0.2f)
            val bmpRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
            if (bmpRatio > targetRatio * 1.02f) {
                val cropW = min(bmp.width, (bmp.height * targetRatio).roundToInt()).coerceAtLeast(1)
                val cropLeft = ((bmp.width - cropW) / 2).coerceAtLeast(0)
                srcRect.set(cropLeft, 0, cropLeft + cropW, bmp.height)
            } else {
                val cropH = min(bmp.height, (bmp.width / targetRatio).roundToInt()).coerceAtLeast(1)
                srcRect.set(0, 0, bmp.width, cropH)
            }
            dstRect.set(0, 0, width, height)
            runCatching { canvas.drawBitmap(bmp, srcRect, dstRect, paint) }
        }
    }
}
