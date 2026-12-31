package com.jiushuin.miniwindow.host.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import com.jiushuin.miniwindow.core.FullscreenGeometry
import com.jiushuin.miniwindow.core.WindowFrameRole
import com.jiushuin.miniwindow.core.WindowGeometry
import com.jiushuin.miniwindow.core.WindowOptions
import com.jiushuin.miniwindow.core.targetFps
import com.jiushuin.miniwindow.host.hook.HostLog
import com.jiushuin.miniwindow.host.hook.TaskMigrationHook
import com.jiushuin.miniwindow.host.runtime.AndroidHostServices
import com.jiushuin.miniwindow.host.runtime.DisplayChangeObserver
import com.jiushuin.miniwindow.host.runtime.FrameRateController
import com.jiushuin.miniwindow.host.runtime.FullscreenTransition
import com.jiushuin.miniwindow.host.runtime.HiddenDockController
import com.jiushuin.miniwindow.host.runtime.HostStrings
import com.jiushuin.miniwindow.host.runtime.WindowLaunchController
import com.jiushuin.miniwindow.host.runtime.OverlayLayout
import com.jiushuin.miniwindow.host.runtime.SwipeWindowTransition
import com.jiushuin.miniwindow.host.runtime.SystemTaskController
import com.jiushuin.miniwindow.host.runtime.VirtualDisplaySession
import com.jiushuin.miniwindow.host.runtime.WindowCard
import com.jiushuin.miniwindow.host.runtime.WindowRotationTransition
import com.jiushuin.miniwindow.host.runtime.WindowRuntime
import com.jiushuin.miniwindow.host.runtime.WindowSurfaceTexture
import com.jiushuin.miniwindow.host.runtime.active
import com.jiushuin.miniwindow.host.runtime.hostTrace
import com.jiushuin.miniwindow.host.runtime.normal
import com.jiushuin.miniwindow.host.runtime.windowExpandCurve
import com.jiushuin.miniwindow.platform.systemDimenPx
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-immersive floating freeform window running in system_server:
 *  - Full-bleed TextureView (no opaque top/bottom bars; top/bottom decor = 0)
 *  - Centered translucent top "..." pill overlaid on app content (tap -> menu, double-tap/fling -> mini, drag -> move)
 *  - Top handle drag to expand, minimize or send the app to the background
 *  - Bottom corners resize around the opposite top corner, with over-pull to fullscreen or mini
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

        private const val VIRTUAL_DISPLAY_ROTATION_PORTRAIT = 1
        private const val VIRTUAL_DISPLAY_ROTATION_LANDSCAPE = 0

        private const val MINI_TASK_MOVE_DELAY_MS = 120L
        private val EXPAND_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }

    private val context: Context = baseContext
    private val density: Float = context.resources.displayMetrics.density
    private val mainHandler = com.jiushuin.miniwindow.host.runtime.mainHandler

    // Programmatic immersive views
    private lateinit var rootView: FrameLayout
    private var rootRegistered = false
    private lateinit var cardContainer: WindowCard
    private lateinit var textureView: TextureView
    private lateinit var snapshotBridgeView: SnapshotBridgeView
    // Used only by the swipe preview until the incoming texture takes over.
    private var centeredPreview = false
    private var turningSwipeHome: Rect? = null
    private var enterWideOnFrame = false
    private var openingAnimator: AnimatorSet? = null
    private var revealingMini = false
    private lateinit var controls: WindowControls
    private var miniTransition: MiniTransition? = null
    private var elasticSnapAnim: ValueAnimator? = null
    private var dragFeedback: DragFeedbackMotion? = null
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

    private val session = VirtualDisplaySession()
    private var fixedSurfaceTexture: WindowSurfaceTexture? = null
    private var windowLayoutParams = WindowManager.LayoutParams()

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
    var isMiniWindow = false
        private set
    @Volatile
    var isHidden = false
        private set
    @Volatile
    var isPreparedForHandoff = startHiddenForHandoff
        private set

    private var isAnimating = false
    private var isFocusedWindow = true

    private lateinit var firstFrame: SwipeWindowTransition
    val hasLiveContent get() = ::firstFrame.isInitialized && firstFrame.live

    fun markTaskArrivedOnDisplay() {
        if (!active || !::firstFrame.isInitialized) return
        pendingTaskMoveRetryRunnable?.let(mainHandler::removeCallbacks)
        pendingTaskMoveRetryRunnable = null
        firstFrame.taskArrived()
    }

    private fun showLiveContent(fadeMs: Long) {
        WindowLaunchController.cancelPreview(this)
        if (!active || isExpandingToFullscreen) return
        if (startHiddenForHandoff) {
            turningSwipeHome?.let { home ->
                val target = swipeBounds(home)
                positionAfterTurn(target.centerX(), target.centerY())
                layoutSwipePreview(null)
            }
            windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            applyDimPolicy(updateNow = false)
            updateChromeStyle()
            safeUpdateLayout(rootView, windowLayoutParams)
            if (!isMiniWindow && !isHidden) controls.revealHandles()
        }
        if (landscapeSwipe && fadeMs == 0L) {
            snapshotBridgeView.settleLandscape(previewStatusTop, displayHeight, releaseOnEnd = true)
        } else fadeOutSnapshotBridge(fadeMs)
        if (enterWideOnFrame) {
            cardContainer.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(230L).setInterpolator(windowExpandCurve)
                .withEndAction {
                    enterWideOnFrame = false
                    isAnimating = false
                    resumeLayout()
                }.start()
        }
        updatePresentation()
        resumeLayout()
        WindowLaunchController.presented(this)
    }

    fun frameRole(): WindowFrameRole = when {
        !active || isExpandingToFullscreen || isPreparedForHandoff -> WindowFrameRole.BYPASS
        isHidden -> WindowFrameRole.HIDDEN
        isMiniWindow && miniTransition != null -> WindowFrameRole.BYPASS
        isMiniWindow -> WindowFrameRole.MINI
        isFocusedWindow -> WindowFrameRole.FOCUSED
        else -> WindowFrameRole.UNFOCUSED
    }

    /** Visible windows keep their native buffer size while applying role-based frame pacing. */
    fun updatePresentation() {
        if (!active || !::firstFrame.isInitialized || !firstFrame.live) return
        val paused = DisplayChangeObserver.screenOff || rootView.visibility != View.VISIBLE
        val role = frameRole()
        val mini = role == WindowFrameRole.MINI
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            // Keep a small, passively updating texture out of primary display rate selection.
            val rate = if (mini) View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
                else View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            if (textureView.requestedFrameRate.toBits() != rate.toBits()) textureView.requestedFrameRate = rate
        }
        fixedSurfaceTexture?.apply {
            setPresentationPaused(paused)
            setTargetFrameRate(if (paused) 0 else config.targetFps(role), mini = mini && !paused)
        }
    }

    // Orientation & dimensions
    private var screenRotation: Int =
        AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    private var lastLandscapeRotation = screenRotation
    private val landscapeSwipe = startHiddenForHandoff && initialLandscape == true
    // Only the full-size preview can contain a status strip. The compact
    // task has no status bar, including its first layout during handoff.
    private var previewStatusTop = 0
    private var virtualDisplayRotation: Int = when (initialLandscape) {
        true -> VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        false -> VIRTUAL_DISPLAY_ROTATION_PORTRAIT
        null -> if (screenRotation == Surface.ROTATION_0 || screenRotation == Surface.ROTATION_180) {
            VIRTUAL_DISPLAY_ROTATION_PORTRAIT
        } else {
            VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        }
    }

    private var cachedViewport: WindowGeometry.Viewport? = null
    private val viewport get() = cachedViewport ?: refreshDisplayMetricsCache()
    private val realScreenWidth get() = viewport.width
    private val realScreenHeight get() = viewport.height

    private fun refreshDisplayMetricsCache(): WindowGeometry.Viewport {
        val b = resolveRealDisplayBounds()
        val isPortrait = screenIsPortrait()
        val width = if (isPortrait) min(b.width(), b.height()) else max(b.width(), b.height())
        val height = if (isPortrait) max(b.width(), b.height()) else min(b.width(), b.height())
        val current = WindowGeometry.Viewport(width, height, density, statusBarHeightPx, navBarHeightPx, topPillHeightPx)
        cachedViewport = current.takeIf { width > 0 && height > 0 }
        cornerFraction = WindowGeometry.cornerFraction(width, height, density)
        return current
    }

    private fun resolveRealDisplayBounds(): Rect {
        val bounds = runCatching { AndroidHostServices.windowManager.maximumWindowMetrics.bounds }.getOrNull()
        if (bounds != null && !bounds.isEmpty) return bounds
        val size = android.graphics.Point()
        val displayOk = runCatching {
            @Suppress("DEPRECATION")
            AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
            size.x > 0 && size.y > 0
        }.getOrDefault(false)
        if (displayOk) {
            return Rect(0, 0, size.x, size.y)
        }
        val dm = context.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private val topPillHeightPx: Int = (28f * density).roundToInt()
    private val statusBarHeightPx: Int = context.systemDimenPx("status_bar_height", 32f)
    private val navBarHeightPx: Int = context.systemDimenPx("navigation_bar_height", 24f)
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

    private var miniWidth = 0
    private var miniHeight = 0
    private class MiniDockPosition(var onLeft: Boolean = false, var atTop: Boolean = true)
    private val miniDockPosition = MiniDockPosition()
    private var miniPosition = intArrayOf(-1, -1)

    private var cornerFraction = 0f
    private var outlineRadiusPx = 0f

    private fun radius(w: Int, h: Int) =
        WindowGeometry.radius(w.toFloat(), h.toFloat(), cornerFraction)

    private val touchMatrix = Matrix()
    private var springAnim: SpringAnimator? = null

    fun screenTurned(rotation: Int) {
        if (screenRotation == rotation || isDestroyed) return
        val portrait = screenIsPortrait()
        if (!portrait) lastLandscapeRotation = screenRotation
        screenRotation = rotation
        if (portrait == screenIsPortrait()) return
        if (!isExpandingToFullscreen) onScreenOrientationChanged()
        else if (screenIsPortrait() || expansion?.awaitingLandscape != true) {
            session.cancelCapture()
            expansion?.complete()
        }
    }

    fun start() {
        runCatching {
            DisplayChangeObserver.watch(this)
            hostTrace("MiniWindow.buildViews") {
                initConfig()
                buildViews()
            }
            firstFrame = SwipeWindowTransition(
                cardContainer, textureView, startHiddenForHandoff,
                waitingForTask = { WindowRuntime.hasPendingMove(taskId) },
                onReady = ::showLiveContent,
                recoverTask = { WindowRuntime.recoverTask(this) },
                onEmpty = { if (active && !isExpandingToFullscreen) realDestroy() },
                wideTargetDrawn = if (landscapeSwipe) {
                    { SystemTaskController.taskDrawnOnDisplay(taskId, displayId, expectWide = true) }
                } else null,
            )
            if (directToMini) initWindowAsMini() else initWindowNormal()
        }.onFailure {
            HostLog.e("MiniWindow could not attach its root", it)
            realDestroy()
        }
    }

    private fun screenIsPortrait(): Boolean =
        screenRotation == Surface.ROTATION_0 || screenRotation == Surface.ROTATION_180

    private fun contentAspectRatio(): Float =
        displayWidth.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)

    private fun initConfig() {
        refreshDisplayMetricsCache()
        displayDpi = if (config.dpi > 100) config.dpi else context.resources.displayMetrics.densityDpi
        val shortSide = min(realScreenWidth, realScreenHeight)
        val longSide = (shortSide / WindowGeometry.PORTRAIT_ASPECT).roundToInt()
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
            miniWidth = (base * factor).roundToInt().coerceAtLeast((140f * density).roundToInt())
            miniHeight = (miniWidth / ratio).roundToInt().coerceAtLeast((88f * density).roundToInt())
        } else {
            miniHeight = (base * factor).roundToInt().coerceAtLeast((156f * density).roundToInt())
            miniWidth = (miniHeight * ratio).roundToInt().coerceAtLeast((92f * density).roundToInt())
        }
    }

    private fun computeInitialNormalSize() {
        val wide = virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        val preferred = if (!wide && screenIsPortrait()) WindowRuntime.preferredPortraitWidthPx else 0
        val size = WindowGeometry.initialSize(realScreenWidth, realScreenHeight, density, wide, config, preferred)
        normalWidth = size.width
        normalHeight = size.height
    }

    private fun computeCascadeLp(w: Int, h: Int): IntArray {
        val xOffsets = intArrayOf(0, -1, 1, -2)
        val yOffsets = intArrayOf(0, -1, 1, 2)
        val idx = cascadeIndex.coerceAtLeast(0) % 4
        val ax = (realScreenWidth / 2f + xOffsets[idx] * 22f * density).roundToInt()
        val ay = (realScreenHeight * 0.46f + yOffsets[idx] * 26f * density).roundToInt()
        return viewport.clampLaunchAnchor(ax, ay, w, h)
    }

    private fun buildViews() {
        rootView = object : FrameLayout(context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                turningSwipeHome?.let { alignSwipePreview(it, width, height) }
            }

            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                if (isAttachedToWindow && active) {
                    DisplayChangeObserver.windowConfigured(newConfig.orientation, display?.rotation)
                }
            }
        }

        outlineRadiusPx = radius(normalWidth, normalHeight)
        cardContainer = WindowCard(context).apply {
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
        val fixedSt = WindowSurfaceTexture(displayWidth, displayHeight)
        fixedSurfaceTexture = fixedSt
        textureView = TextureView(context).apply {
            alpha = 0f
            setSurfaceTexture(fixedSt)
            surfaceTextureListener = this@WindowScene
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    firstFrame.previewAttached(trackRotation = turningSwipeHome != null)
                    ensureVirtualDisplayAttached(fixedSt)
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
        snapshotBridgeView = SnapshotBridgeView(context, contentAspectRatio()).apply {
            visibility = View.GONE
            alpha = 0f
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
        controls = WindowControls(cardContainer, topPillHeightPx, normalWidth, outlineRadiusPx, ::onWindowAction)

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
        applyStageTransform(visLeft, visTop, visW, visH, cardAlpha = cardContainer.alpha)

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
        cardAlpha: Float = cardContainer.alpha,
    ) {
        val baseW = stageBaseW.coerceAtLeast(1).toFloat()
        val baseH = stageBaseH.coerceAtLeast(1).toFloat()
        val safeW = visW.coerceAtLeast(1f)
        val safeH = visH.coerceAtLeast(1f)
        // The geometry is already bounded. Clamping the transform separately makes
        // a tiny docked window jump as it returns to its normal-size layout.
        val sx = safeW / baseW
        val sy = safeH / baseH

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
        controls.applyInverseScale(sx, sy)
        setVisualCornerRadius(WindowGeometry.radius(safeW, safeH, cornerFraction), sx)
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

        controls.resetInverseScale()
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
        controls.updateTopPillWidth(safeW)
        updateChromeStyle()
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        safeUpdateLayout(rootView, windowLayoutParams)
        resumeLayout()
    }

    private fun initWindowNormal() {
        val pos = if (explicitBounds != null && !explicitBounds.isEmpty) {
            val initial = swipeBounds(explicitBounds)
            val ew = (initial.width() / 2) * 2
            val eh = (initial.height() / 2) * 2
            normalWidth = ew.coerceAtLeast(2)
            normalHeight = eh.coerceAtLeast(2)
            intArrayOf(
                (initial.centerX() - realScreenWidth / 2f).roundToInt(),
                (initial.centerY() - realScreenHeight / 2f).roundToInt()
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
            viewport.clampLaunchAnchor(mappedAnchorX, mappedAnchorY, normalWidth, normalHeight)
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
            layoutSwipePreview(explicitBounds)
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
            controls.setHandleAlpha(0f)
            registerRoot()
            isAnimating = false
            return
        }

        applyDimPolicy(updateNow = false)
        updateChromeStyle()
        attachNormalTouchHandlers()

        val fromGesture = anchorX >= 0 && anchorY >= 0
        // Let a direct landscape launch draw at least one submitted task
        // frame before scaling in. An empty display must not be visible.
        enterWideOnFrame = !fromGesture && displayWidth > displayHeight
        if (fromGesture) {
            cardContainer.alpha = 1f
            cardContainer.scaleX = 1f
            cardContainer.scaleY = 1f
            controls.setHandleAlpha(0f)
        } else {
            cardContainer.alpha = if (enterWideOnFrame) .01f else 0f
            cardContainer.scaleX = 0.90f
            cardContainer.scaleY = 0.90f
        }
        registerRoot()

        isAnimating = !fromGesture
        if (enterWideOnFrame) return
        if (fromGesture) {
            rootView.post {
                if (normal && rootView.isAttachedToWindow) controls.revealHandles()
            }
            return
        }

        // A mode change can arrive between addView and the first traversal.
        val motion = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(cardContainer, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(cardContainer, View.SCALE_X, 0.90f, 1f),
                ObjectAnimator.ofFloat(cardContainer, View.SCALE_Y, 0.90f, 1f)
            )
            duration = 200L
            interpolator = EXPAND_INTERPOLATOR
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (openingAnimator !== animation) return
                    openingAnimator = null
                    isAnimating = false
                    resumeLayout()
                }
            })
        }
        openingAnimator = motion
        rootView.post {
            if (openingAnimator !== motion) return@post
            if (normal && rootView.isAttachedToWindow) motion.start() else cancelOpening()
        }
    }

    private fun cancelOpening(keepPendingWide: Boolean = false) {
        val motion = openingAnimator
        if (motion == null && (!enterWideOnFrame || keepPendingWide && !hasLiveContent)) return
        openingAnimator = null
        motion?.cancel()
        if (enterWideOnFrame) {
            enterWideOnFrame = false
            cardContainer.animate().cancel()
        }
        isAnimating = false
        cardContainer.alpha = 1f
        cardContainer.scaleX = 1f
        cardContainer.scaleY = 1f
    }

    private fun initWindowAsMini() {
        screenRotation = AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: screenRotation
        val preferLeft = miniDockPosition.onLeft
        val preferredY = if (miniDockPosition.atTop) miniTopY() else miniBottomY()
        isFocusedWindow = false
        isMiniWindow = true
        val location = resolveMiniSlot(preferLeft, preferredY)
        miniPosition = location.copyOf()

        val pos = computeCascadeLp(normalWidth, normalHeight)
        savedNormalX = pos[0]
        savedNormalY = pos[1]
        savedNormalW = normalWidth
        savedNormalH = normalHeight

        windowLayoutParams = buildBaseLayoutParams(miniWidth, miniHeight, location[0], location[1])
        applyControlMode()
        textureView.setOnTouchListener(miniTouchListener)
        registerRoot()
    }

    private fun registerRoot() {
        hostTrace("MiniWindow.addView") {
            AndroidHostServices.windowManager.addView(rootView, windowLayoutParams)
        }
        // The gesture may be cancelled before the first traversal attaches this view.
        rootRegistered = true
    }

    private fun applyControlMode(width: Int = windowLayoutParams.width) {
        controls.setMiniMode(isMiniWindow, width)
        updateChromeStyle()
    }

    private fun setVisualCornerRadius(onScreenRadiusPx: Float, currentScale: Float = cardContainer.scaleX) {
        val scale = currentScale.coerceAtLeast(.001f)
        val target = onScreenRadiusPx / scale
        val strokeScale = (1f / scale).coerceIn(0.4f, 3.0f)
        if (abs(outlineRadiusPx - target) * scale >= .25f || (target == 0f && outlineRadiusPx != 0f)) {
            outlineRadiusPx = target
            cardContainer.invalidateOutline()
        }
        controls.borderView.setStyle(target, isFocusedWindow && !isMiniWindow && !isHidden, strokeScale)
        // The resize handles are inverse-scaled to keep their hit area in screen pixels.
        if (!isMiniWindow && !isHidden && !isExpandingToFullscreen) {
            controls.updateCornerRadius(onScreenRadiusPx)
        }
    }

    private fun fadeOutSnapshotBridge(durationMs: Long) {
        if (!::snapshotBridgeView.isInitialized || snapshotBridgeView.visibility != View.VISIBLE) return
        snapshotBridgeView.animate().cancel()
        if (durationMs <= 0L) {
            if (centeredPreview || snapshotBridgeView.hasCenteredArtwork) snapshotBridgeView.panToCenter()
            else snapshotBridgeView.clear()
            return
        }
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
        controls.topPill.setFocusedState(isFocusedWindow)
        if (inInteractiveStage) {
            setVisualCornerRadius(WindowGeometry.radius(stageVisW, stageVisH, cornerFraction))
        } else if (turningSwipeHome != null) {
            setVisualCornerRadius(radius(normalWidth, normalHeight), 1f)
        } else {
            setVisualCornerRadius(radius(windowLayoutParams.width, windowLayoutParams.height), 1f)
        }
    }

    // Runtime updates and screen geometry

    private fun applyDimPolicy(updateNow: Boolean = true, forceDisable: Boolean = false) {
        val shouldDim = !forceDisable && !isDestroyed && !isClosing && !isMiniWindow && !isHidden &&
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

    // A drag or turn owns the current bounds. Coalesce settings changes until its final layout.
    private var deferredOptions: WindowOptions? = null
    private var deferredReset = false
    private val applyDeferredOptions = Runnable {
        deferredOptions?.let { applyRuntimeConfig(it, deferredReset) }
    }

    private fun resumeLayout() {
        if (!active || isExpandingToFullscreen || isPreparedForHandoff || inInteractiveStage || isAnimating) return
        if (deferredOptions != null && !mainHandler.hasCallbacks(applyDeferredOptions)) {
            mainHandler.post(applyDeferredOptions)
        }
        resumeRequestedTurn()
    }

    fun applyRuntimeConfig(next: WindowOptions, reset: Boolean) {
        if (!active || isExpandingToFullscreen) return
        val resetSize = reset || deferredReset
        val fpsChanged = !next.sameFrameRatesAs(config)
        val layoutChanged = resetSize || !next.sameLayoutAs(config)
        if (layoutChanged && (isPreparedForHandoff || turningSwipeHome != null || inInteractiveStage || isAnimating)) {
            deferredOptions = next
            deferredReset = resetSize
            if (fpsChanged) {
                config = config.copy(focusedFps = next.focusedFps, unfocusedFps = next.unfocusedFps, miniFps = next.miniFps)
                updatePresentation()
            }
            return
        }
        deferredOptions = null
        deferredReset = false
        val sizeChanged = resetSize || next.portrait != config.portrait || next.landscape != config.landscape
        val floatSizeChanged = next.miniature != config.miniature
        val dimChanged = next.dim != config.dim
        config = next
        if (fpsChanged) updatePresentation()
        if (!layoutChanged) return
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

        if (isMiniWindow || isHidden) {
            if (sizeChanged) {
                val clampedSaved = viewport.clampDragOffset(savedNormalX, savedNormalY, normalWidth, normalHeight)
                savedNormalW = normalWidth
                savedNormalH = normalHeight
                savedNormalX = clampedSaved[0]
                savedNormalY = clampedSaved[1]
            }
            if (floatSizeChanged && !isHidden) {
                val norm = normalizeMiniLocation(getMiniLocation())
                val target = resolveMiniSlot(miniDockPosition.onLeft, norm[1])
                miniPosition = target.copyOf()
                windowLayoutParams.width = miniWidth
                windowLayoutParams.height = miniHeight
                windowLayoutParams.x = target[0]
                windowLayoutParams.y = target[1]
                updateChromeStyle()
                fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
                applyDimPolicy(updateNow = true)
            }
        } else if (sizeChanged) {
            val clamped = viewport.clampDragOffset(windowLayoutParams.x, windowLayoutParams.y, normalWidth, normalHeight)
            windowLayoutParams.width = normalWidth
            windowLayoutParams.height = normalHeight
            windowLayoutParams.x = clamped[0]
            windowLayoutParams.y = clamped[1]
            savedNormalW = normalWidth
            savedNormalH = normalHeight
            savedNormalX = clamped[0]
            savedNormalY = clamped[1]
            controls.updateTopPillWidth(normalWidth)
            updateChromeStyle()
            fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
            applyDimPolicy(updateNow = true)
        } else if (dimChanged) {
            applyDimPolicy(updateNow = true)
        }
    }

    fun setFocusedHighlight(focused: Boolean, transitioning: Boolean = false) {
        if (isFocusedWindow == focused) return
        isFocusedWindow = focused
        if (::controls.isInitialized) {
            if (!focused) controls.hidePopupMenu()
            updateChromeStyle()
        }
        // The mode change will submit its own combined geometry, dim and frame policy.
        if (transitioning) return
        updatePresentation()
        val flags = windowLayoutParams.flags
        val dim = windowLayoutParams.dimAmount
        applyDimPolicy(updateNow = false)
        if (flags != windowLayoutParams.flags || dim != windowLayoutParams.dimAmount) {
            safeUpdateLayout(rootView, windowLayoutParams)
        }
    }

    fun getScreenBounds(): Rect {
        turningSwipeHome?.let { return swipeBounds(it) }
        if (inInteractiveStage && stageVisW > 0f && stageVisH > 0f) {
            val left = stageVisLeft.roundToInt()
            val top = stageVisTop.roundToInt()
            return Rect(left, top, left + stageVisW.roundToInt(), top + stageVisH.roundToInt())
        }
        val left = (realScreenWidth / 2f + windowLayoutParams.x - windowLayoutParams.width / 2f).roundToInt()
        val top = (realScreenHeight / 2f + windowLayoutParams.y - windowLayoutParams.height / 2f).roundToInt()
        return Rect(left, top, left + windowLayoutParams.width, top + windowLayoutParams.height)
    }

    private fun getMiniLocation(): IntArray {
        if (isHidden) {
            return intArrayOf(miniEdgeX(miniDockPosition.onLeft), windowLayoutParams.y)
        }
        return intArrayOf(windowLayoutParams.x, windowLayoutParams.y)
    }

    fun getMiniSlotMetrics(): Triple<Boolean, Int, Int> {
        val targetY = miniPosition[1].takeIf { it != -1 } ?: windowLayoutParams.y
        return Triple(miniDockPosition.onLeft, targetY, miniHeight)
    }

    private fun resolveMiniSlot(preferLeft: Boolean, preferredY: Int): IntArray {
        val (resolvedLeft, resolvedY) = WindowRuntime.resolveNonOverlappingMiniSlot(
            requester = this,
            preferLeft = preferLeft,
            preferredY = preferredY,
            reqHeight = miniHeight,
            minY = miniTopY(),
            maxY = miniBottomY()
        )
        miniDockPosition.onLeft = resolvedLeft
        miniDockPosition.atTop = resolvedY <= 0
        return intArrayOf(miniEdgeX(resolvedLeft), resolvedY)
    }

    fun syncHiddenDockState(onLeft: Boolean, dockY: Int) {
        miniDockPosition.onLeft = onLeft
        miniDockPosition.atTop = dockY <= 0
        miniPosition[0] = miniEdgeX(onLeft)
        miniPosition[1] = dockY
        if (isHidden && !isDestroyed) {
            windowLayoutParams.x = miniPosition[0]
            windowLayoutParams.y = dockY
        }
    }

    fun revealFromHidden(onLeft: Boolean = miniDockPosition.onLeft, preferredY: Int = miniPosition[1]) {
        if (!active || !isHidden) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations()
        HiddenDockController.unregisterHiddenWindow(this, animateRetract = true)
        isMiniWindow = true
        isHidden = false
        val target = resolveMiniSlot(onLeft, preferredY)
        val resolvedLeft = miniDockPosition.onLeft
        miniPosition = target.copyOf()

        applyControlMode()
        textureView.setOnTouchListener(miniTouchListener)
        // The capsule can be tapped while the host still covers the screen.
        exitInteractiveStage(miniWidth, miniHeight, target[0], target[1])

        val startTx = if (resolvedLeft) -miniWidth * 0.82f else miniWidth * 0.82f
        cardContainer.pivotX = miniWidth / 2f
        cardContainer.pivotY = miniHeight / 2f
        cardContainer.scaleX = 0.90f
        cardContainer.scaleY = 0.90f
        cardContainer.alpha = 0.35f
        cardContainer.translationX = startTx
        cardContainer.translationY = 0f
        rootView.visibility = View.VISIBLE
        updatePresentation()
        textureView.invalidate()
        revealingMini = true
        cardContainer.animate()
            .setUpdateListener(null)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(210L)
            .setInterpolator(EXPAND_INTERPOLATOR)
            .withEndAction {
                finishMiniReveal()
                textureView.invalidate()
            }
            .start()
    }

    private fun finishMiniReveal() {
        revealingMini = false
        cardContainer.scaleX = 1f
        cardContainer.scaleY = 1f
        cardContainer.alpha = 1f
        cardContainer.translationX = 0f
        cardContainer.translationY = 0f
    }

    private fun moveToAnchor(ax: Int, ay: Int) {
        if (!normal) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        val curBounds = getScreenBounds()
        val targetW = curBounds.width().coerceAtLeast(2)
        val targetH = curBounds.height().coerceAtLeast(2)
        val clamped = viewport.clampLaunchAnchor(ax, ay, targetW, targetH)
        savedNormalX = clamped[0]
        savedNormalY = clamped[1]
        val startCx = curBounds.exactCenterX() - realScreenWidth / 2f
        val startCy = curBounds.exactCenterY() - realScreenHeight / 2f
        if (abs(clamped[0] - startCx) < 1f && abs(clamped[1] - startCy) < 1f) {
            // A cancelled spring no longer owns the final WindowManager resize.
            if (inInteractiveStage) exitInteractiveStage(targetW, targetH, clamped[0], clamped[1])
            return
        }
        cancelOpening()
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

    private fun onWindowAction(action: WindowControls.Action) {
        when (action) {
            WindowControls.Action.MAXIMIZE -> if (!isMiniWindow && !isHidden && !isClosing && !isExpandingToFullscreen) {
                isExpandingToFullscreen = true
                isAnimating = true
                startSurfaceControlledExpand()
            }
            WindowControls.Action.MINIMIZE -> enterMiniMode()
            WindowControls.Action.CLOSE -> animateAndCloseToBackground()
            WindowControls.Action.ROTATE -> toggleVirtualDisplayRotation()
        }
    }

    // Normal mode touch handlers

    private val normalTouchListener = View.OnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            controls.hidePopupMenu()
            if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)
        }
        forwardMotionEvent(event)
        true
    }

    private fun attachNormalTouchHandlers() {
        textureView.setOnTouchListener(normalTouchListener)
        // Only the texture changes listener in mini mode. The controls stay attached.
        if (dragFeedback != null) return
        setupTopPillTouch()
        setupCornerHandleTouch(controls.leftCornerHandle, isLeft = true)
        setupCornerHandleTouch(controls.rightCornerHandle, isLeft = false)
    }

    private fun setupTopPillTouch() {
        val drag = TopDrag(context, density, statusBarHeightPx, navBarHeightPx, topPillHeightPx)
        var startLpX = 0
        var startLpY = 0
        var doubleTapHandled = false
        var topZone = DragZone.NONE
        val feedback = DragFeedbackMotion(EXPAND_INTERPOLATOR) {
            if (!inInteractiveStage || drag.width <= 0 || drag.height <= 0) return@DragFeedbackMotion
            drag.render(realScreenWidth, realScreenHeight, topExpandFactor, bottomCloseFactor) { x, y, w, h, alpha ->
                applyStageTransform(x, y, w, h, cardAlpha = alpha)
            }
        }
        dragFeedback = feedback

        fun settleDragToStageExit(targetLpX: Int, targetLpY: Int) {
            if (!inInteractiveStage || drag.width <= 0 || drag.height <= 0) {
                savedNormalX = targetLpX
                savedNormalY = targetLpY
                return
            }
            val fromLeft = stageVisLeft
            val fromTop = stageVisTop
            val fromW = stageVisW
            val fromH = stageVisH
            val fromAlpha = cardContainer.alpha
            val toLeft = realScreenWidth / 2f + targetLpX - drag.width / 2f
            val toTop = realScreenHeight / 2f + targetLpY - drag.height / 2f
            val toW = drag.width.toFloat()
            val toH = drag.height.toFloat()
            if (abs(fromLeft - toLeft) < 1f && abs(fromTop - toTop) < 1f &&
                abs(fromW - toW) < 1f && abs(fromH - toH) < 1f && abs(fromAlpha - 1f) < 0.01f
            ) {
                exitInteractiveStage(drag.width, drag.height, targetLpX, targetLpY, touchable = true)
                savedNormalW = drag.width
                savedNormalH = drag.height
                savedNormalX = targetLpX
                savedNormalY = targetLpY
                return
            }
            stageSettleAnim?.cancel()
            stageSettleAnim = animateWindowSettle(
                curve = EXPAND_INTERPOLATOR,
                onFrame = { f ->
                    if (!inInteractiveStage) return@animateWindowSettle
                    applyStageTransform(
                        lerp(fromLeft, toLeft, f),
                        lerp(fromTop, toTop, f),
                        lerp(fromW, toW, f),
                        lerp(fromH, toH, f),
                        cardAlpha = lerp(fromAlpha, 1f, f)
                    )
                },
                onRelease = { stageSettleAnim = null },
                onFinish = {
                    if (!isDestroyed && !isClosing && inInteractiveStage) {
                        exitInteractiveStage(drag.width, drag.height, targetLpX, targetLpY, touchable = true)
                        savedNormalW = drag.width
                        savedNormalH = drag.height
                        savedNormalX = targetLpX
                        savedNormalY = targetLpY
                    }
                },
            )
        }

        fun applyTopZone(newZone: DragZone) {
            if (newZone == topZone) return
            val prevZone = topZone
            topZone = newZone
            if (prevZone == DragZone.FULLSCREEN && newZone != DragZone.FULLSCREEN) {
                feedback.expandTo(0f)
            }
            if (prevZone == DragZone.CLOSE && newZone != DragZone.CLOSE) {
                feedback.closeTo(0f)
            }
            when (topZone) {
                DragZone.FULLSCREEN -> {
                    controls.borderView.setAccentOverride(WindowChromeTheme.ARC_FULLSCREEN, thick = true)
                    feedback.expandTo(1f)
                    controls.showTopHint(HostStrings.hintReleaseFullscreen(context))
                }
                DragZone.CLOSE -> {
                    controls.borderView.setAccentOverride(0xE0FF5A5F.toInt(), thick = true)
                    feedback.closeTo(1f)
                    controls.showTopHint(HostStrings.hintReleaseBackground(context))
                }
                DragZone.MINI -> {
                    controls.borderView.setAccentOverride(null, false)
                    controls.showTopHint(HostStrings.hintReleaseMini(context))
                }
                else -> {
                    controls.borderView.setAccentOverride(null, false)
                    controls.hideActionHint()
                }
            }
        }

        fun settleTopDrag() {
            val clamped = viewport.clampDragOffset(
                (drag.centerX - realScreenWidth / 2f).roundToInt(),
                (drag.top + drag.height / 2f - realScreenHeight / 2f).roundToInt(),
                drag.width, drag.height
            )
            settleDragToStageExit(clamped[0], clamped[1])
        }

        fun cancelTopDrag() {
            controls.hideActionHint()
            feedback.cancel()
            controls.borderView.setAccentOverride(null, false)
            if (inInteractiveStage && drag.active) settleTopDrag()
            drag.cancel()
            topZone = DragZone.NONE
        }

        val topGestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!isMiniWindow && !isHidden && !isAnimating && !isClosing && !isDestroyed) {
                    controls.togglePopupMenu()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isMiniWindow && !isHidden && !isAnimating && !isClosing) {
                    doubleTapHandled = true
                    topZone = DragZone.NONE
                    feedback.cancel()
                    controls.borderView.setAccentOverride(null, false)
                    drag.cancel()
                    controls.hidePopupMenu()
                    controls.hideActionHint()
                    enterMiniMode()
                }
                return true
            }
        })

        controls.topPill.setOnTouchListener { _, event ->
            if (isMiniWindow || isHidden || isExpandingToFullscreen || isClosing) {
                topZone = DragZone.NONE
                feedback.cancel()
                controls.borderView.setAccentOverride(null, false)
                drag.cancel()
                controls.hideActionHint()
                return@setOnTouchListener true
            }

            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                doubleTapHandled = false
                topZone = DragZone.NONE
            } else if (!drag.active || action == MotionEvent.ACTION_POINTER_DOWN) {
                return@setOnTouchListener true
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                if (drag.pointerLifted(event)) cancelTopDrag()
                return@setOnTouchListener true
            } else if (action != MotionEvent.ACTION_CANCEL && !drag.containsPointer(event)) {
                return@setOnTouchListener true
            }

            topGestureDetector.onTouchEvent(event)
            if (doubleTapHandled || isMiniWindow || isHidden) {
                drag.cancel()
                topZone = DragZone.NONE
                controls.hideActionHint()
                return@setOnTouchListener true
            }

            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    controls.borderView.setAccentOverride(null, false)
                    drag.position(getScreenBounds())
                    feedback.reset()
                    if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)
                    drag.begin(event)
                    startLpX = (drag.centerX - realScreenWidth / 2f).roundToInt()
                    startLpY = (drag.top + drag.height / 2f - realScreenHeight / 2f).roundToInt()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (drag.move(event)) {
                        controls.hidePopupMenu()
                        cancelOpening()
                        enterInteractiveStage(nonTouchable = false)
                    }
                    if (drag.dragging) {
                        applyTopZone(drag.update(event.rawY, realScreenWidth, realScreenHeight, topZone))
                        feedback.render()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    controls.hideActionHint()
                    val moved = drag.finish(event)
                    val released = if (moved) {
                        drag.releaseZone(event.rawY, realScreenWidth, realScreenHeight, topZone)
                    } else DragZone.NONE
                    topZone = DragZone.NONE
                    feedback.cancel()
                    if (released != DragZone.CLOSE) controls.borderView.setAccentOverride(null, false)
                    when (released) {
                        DragZone.FULLSCREEN -> {
                            if (drag.width > 0 && drag.height > 0) {
                                savedNormalW = drag.width
                                savedNormalH = drag.height
                            }
                            isExpandingToFullscreen = true
                            isAnimating = true
                            startSurfaceControlledExpand()
                        }
                        DragZone.CLOSE -> animateAndCloseToBackground(slideDown = true)
                        DragZone.MINI -> enterMiniMode(
                            dockOnLeft = drag.dockLeft(realScreenWidth),
                            initialVx = drag.vx,
                            initialVy = drag.vy,
                            preserveNormalW = drag.width,
                            preserveNormalH = drag.height,
                            preserveNormalX = startLpX,
                            preserveNormalY = startLpY
                        )
                        DragZone.NONE -> if (inInteractiveStage) settleTopDrag()
                    }
                }
                MotionEvent.ACTION_CANCEL -> cancelTopDrag()
            }
            true
        }
    }

    private fun setupCornerHandleTouch(handle: CornerArcHandleView, isLeft: Boolean) {
        val resize = CornerResize(isLeft, density, statusBarHeightPx, navBarHeightPx)
        var zone = DragZone.NONE
        var startLpX = 0
        var startLpY = 0

        fun applyZoneFeedback(newZone: DragZone) {
            if (newZone == zone) return
            zone = newZone
            controls.showCornerFeedback(zone, isLeft)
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
            elasticSnapAnim = animateWindowSettle(
                curve = OvershootInterpolator(0.85f),
                onFrame = { f ->
                    if (!inInteractiveStage) return@animateWindowSettle
                    applyStageTransform(
                        lerp(fromLeft, toLeft, f),
                        lerp(fromTop, toTop, f),
                        lerp(fromW, safeW.toFloat(), f),
                        lerp(fromH, safeH.toFloat(), f),
                    )
                },
                onRelease = { elasticSnapAnim = null },
                onFinish = {
                    if (!isDestroyed && !isClosing && inInteractiveStage) {
                        exitInteractiveStage(safeW, safeH, toLpX, toLpY, touchable = true)
                    }
                },
            )
        }

        fun finishInterruptedResize(width: Float, top: Float) {
            controls.resetCorners()
            val ratio = contentAspectRatio()
            resize.limits(realScreenWidth, realScreenHeight, ratio)
            val w = width.roundToInt().coerceIn(resize.minWidth, resize.maxWidth)
            val h = (w / ratio).roundToInt().coerceAtMost(resize.maxHeight)
            finishResizeToBounds(w, h, resize.anchoredLeft(w), top, animate = true)
            resize.finish()
            zone = DragZone.NONE
        }

        handle.setOnTouchListener { _, event ->
            if (isMiniWindow || isHidden || isAnimating || isClosing || isExpandingToFullscreen) {
                return@setOnTouchListener true
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    cancelCardAnimations()
                    controls.hidePopupMenu()
                    if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)

                    val bounds = getScreenBounds()
                    resize.begin(event, bounds)
                    startLpX = (bounds.exactCenterX() - realScreenWidth / 2f).roundToInt()
                    startLpY = (bounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
                    zone = DragZone.NONE

                    enterInteractiveStage(nonTouchable = false)

                    controls.activateCorner(isLeft)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    return@setOnTouchListener true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!resize.containsPointer(event)) return@setOnTouchListener true
                    applyZoneFeedback(resize.update(event, realScreenWidth, realScreenHeight, contentAspectRatio()))
                    applyStageTransform(resize.left, resize.top, resize.width, resize.height)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (resize.pointerLifted(event)) finishInterruptedResize(resize.width, resize.top)
                }
                MotionEvent.ACTION_UP -> {
                    if (!resize.active) return@setOnTouchListener true
                    resize.finish()

                    val ratio = contentAspectRatio()
                    resize.limits(realScreenWidth, realScreenHeight, ratio)
                    val minW = resize.minWidth
                    val maxEffectiveW = resize.maxWidth
                    val maxEffectiveH = ((((maxEffectiveW / ratio).roundToInt().coerceAtMost(resize.maxHeight)) + 1) / 2) * 2

                    when (zone) {
                        DragZone.MINI -> {
                            val visCenterX = stageVisLeft + stageVisW / 2f
                            enterMiniMode(
                                dockOnLeft = visCenterX <= realScreenWidth / 2f,
                                preserveNormalW = resize.startWidth,
                                preserveNormalH = resize.startHeight,
                                preserveNormalX = startLpX,
                                preserveNormalY = startLpY
                            )
                        }
                        DragZone.FULLSCREEN -> {
                            controls.resetCorners()
                            savedNormalW = maxEffectiveW
                            savedNormalH = maxEffectiveH
                            isExpandingToFullscreen = true
                            isAnimating = true
                            startSurfaceControlledExpand()
                        }
                        else -> {
                            controls.resetCorners()
                            if (stageVisW > maxEffectiveW) {
                                val rawToLeft = resize.anchoredLeft(maxEffectiveW)
                                finishResizeToBounds(maxEffectiveW, maxEffectiveH, rawToLeft, stageVisTop, animate = true)
                            } else if (stageVisW < minW) {
                                val minH = ((((minW / ratio).roundToInt()) + 1) / 2) * 2
                                val rawToLeft = resize.anchoredLeft(minW)
                                finishResizeToBounds(minW, minH, rawToLeft, stageVisTop, animate = true)
                            } else {
                                val finalW = (stageVisW.roundToInt() / 2) * 2
                                val finalH = (((finalW / ratio).roundToInt().coerceAtMost(resize.maxHeight)) / 2) * 2
                                finishResizeToBounds(finalW, finalH, stageVisLeft, stageVisTop, animate = false)
                            }
                        }
                    }
                    zone = DragZone.NONE
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (!resize.active) return@setOnTouchListener true
                    elasticSnapAnim?.cancel()
                    elasticSnapAnim = null
                    finishInterruptedResize(stageVisW, stageVisTop)
                }
            }
            true
        }
    }

    private fun animateAndCloseToBackground(slideDown: Boolean = false) {
        if (isDestroyed || isClosing) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations()
        controls.borderView.setAccentOverride(null, false)
        controls.hidePopupMenu(immediate = true)
        controls.hideActionHint()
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
                        SystemTaskController.closeWindowToBackground(this@WindowScene)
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
        if (isDestroyed || isClosing || isMiniWindow || isHidden || isExpandingToFullscreen) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations(keepPendingWide = false)
        isAnimating = false
        controls.hidePopupMenu(immediate = true)
        controls.hideActionHint()
        controls.borderView.setAccentOverride(null, false)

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
        val preferredY = if (MiniDrag.flingToEdge(initialVy)) {
            if (initialVy < 0) miniTopY() else miniBottomY()
        } else {
            clampMiniY(startCenterY.roundToInt())
        }
        val target = resolveMiniSlot(onLeft, preferredY)
        miniPosition = target.copyOf()

        isMiniWindow = true
        val motion = MiniTransition(fromW, fromH, miniWidth, miniHeight, target)
        miniTransition = motion
        WindowRuntime.clearBackFocusIfMatches(displayId, transitioning = true)
        updatePresentation()
        if (FrameRateController.hasActiveOverrides) FrameRateController.reconcile()
        textureView.setOnTouchListener(miniTouchListener)

        controls.fadeHandlesForMini { isMiniWindow }

        applyDimPolicy(updateNow = false)
        enterInteractiveStage(nonTouchable = true)
        motion.start(startCenterX, startCenterY, initialVx * 0.35f, initialVy * 0.25f)
    }

    fun restoreToNormalView(overrideAnchorX: Int = -1, overrideAnchorY: Int = -1) {
        if (isDestroyed || isClosing) return

        val wasHidden = isHidden
        if (!wasHidden && !isMiniWindow) {
            if (overrideAnchorX >= 0 && overrideAnchorY >= 0) {
                miniTransition?.finish()
                moveToAnchor(overrideAnchorX, overrideAnchorY)
            }
            WindowRuntime.onWindowInteracted(displayId)
            return
        }
        val curBounds = getScreenBounds()
        val liveFromLeft = curBounds.left.toFloat()
        val liveFromTop = curBounds.top.toFloat()
        val liveFromW = curBounds.width().coerceAtLeast(2).toFloat()
        val liveFromH = curBounds.height().coerceAtLeast(2).toFloat()

        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations()

        val fromW: Float
        val fromH: Float
        val fromCx: Float
        val fromCy: Float
        if (wasHidden) {
            HiddenDockController.unregisterHiddenWindow(this, animateRetract = true)
            isHidden = false
            rootView.visibility = View.VISIBLE
            fromW = miniWidth * 0.55f
            fromH = miniHeight * 0.55f
            fromCx = ((realScreenWidth - miniWidth * 0.45f) / 2f) * if (miniDockPosition.onLeft) -1f else 1f
            fromCy = if (inInteractiveStage) (liveFromTop + liveFromH / 2f - realScreenHeight / 2f) else windowLayoutParams.y.toFloat()
        } else {
            fromW = liveFromW
            fromH = liveFromH
            fromCx = liveFromLeft + liveFromW / 2f - realScreenWidth / 2f
            fromCy = liveFromTop + liveFromH / 2f - realScreenHeight / 2f
        }

        val endW = (savedNormalW.takeIf { it > 0 } ?: normalWidth).coerceAtLeast(2)
        val endH = (savedNormalH.takeIf { it > 0 } ?: normalHeight).coerceAtLeast(2)
        val targetPos = if (overrideAnchorX >= 0 && overrideAnchorY >= 0) {
            viewport.clampLaunchAnchor(overrideAnchorX, overrideAnchorY, endW, endH)
        } else {
            val savedCenterX = (realScreenWidth / 2f + savedNormalX).roundToInt()
            val savedCenterY = (realScreenHeight / 2f + savedNormalY).roundToInt()
            viewport.clampLaunchAnchor(savedCenterX, savedCenterY, endW, endH)
        }

        isMiniWindow = false
        WindowRuntime.onWindowInteracted(displayId, restoring = true)
        updatePresentation()
        normalWidth = endW
        normalHeight = endH
        savedNormalX = targetPos[0]
        savedNormalY = targetPos[1]

        applyControlMode(endW)
        controls.setHandleAlpha(0f)
        attachNormalTouchHandlers()
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
        applyDimPolicy(updateNow = false)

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
        applyStageTransform(startLeft, startTop, fromW, fromH, cardAlpha = 1f)

        windowLayoutParams.flags = windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windowLayoutParams.width = realScreenWidth
        windowLayoutParams.height = realScreenHeight
        windowLayoutParams.x = 0
        windowLayoutParams.y = 0
        safeUpdateLayout(rootView, windowLayoutParams)
        textureView.invalidate()

        controls.revealHandles(delay = 70L, duration = 140L)

        val motion = MiniTransition(fromW, fromH, endW, endH, targetPos)
        miniTransition = motion
        motion.start(fromCx, fromCy, 0f, 0f)
    }

    private inner class MiniTransition(
        fromW: Float, fromH: Float, endW: Int, endH: Int, target: IntArray,
    ) : MiniWindowMotion(rootView, isMiniWindow, fromW, fromH, endW, endH, target, EXPAND_INTERPOLATOR) {
        override val canDraw get() = inInteractiveStage && active && !isHidden && miniTransition === this

        override fun render(cx: Float, cy: Float, w: Float, h: Float) {
            applyStageTransform(realScreenWidth / 2f + cx - w / 2f,
                realScreenHeight / 2f + cy - h / 2f, w, h, cardAlpha = 1f)
        }

        override fun finish(settle: Boolean) {
            if (miniTransition !== this) return
            miniTransition = null
            stop()
            if (!settle || !active || isHidden || isMiniWindow != shrinking) return
            if (shrinking) applyControlMode()
            exitInteractiveStage(if (shrinking) miniWidth else endW,
                if (shrinking) miniHeight else endH, target[0], target[1])
            if (shrinking) {
                updatePresentation()
                FrameRateController.reconcile()
            }
            textureView.invalidate()
        }
    }

    private fun miniEdgeX(onLeft: Boolean): Int {
        return if (onLeft) (realScreenWidth - miniWidth - miniScreenPaddingX) / -2
        else (realScreenWidth - miniWidth - miniScreenPaddingX) / 2
    }

    private fun miniTopY(): Int = (miniHeight - realScreenHeight + miniScreenPaddingY) / 2
    private fun miniBottomY(): Int = (realScreenHeight - miniHeight - miniScreenPaddingY) / 2

    private fun clampMiniY(targetY: Int): Int {
        val t = miniTopY()
        val b = miniBottomY()
        return targetY.coerceIn(min(t, b), max(t, b))
    }

    private fun normalizeMiniLocation(location: IntArray): IntArray {
        val minX = miniEdgeX(true)
        val maxX = miniEdgeX(false)
        return intArrayOf(
            location[0].coerceIn(min(minX, maxX), max(minX, maxX)),
            clampMiniY(location[1])
        )
    }

    private fun slideUpAndClose() {
        if (isDestroyed || isClosing || isAnimating) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations()
        controls.hidePopupMenu(immediate = true)
        controls.hideActionHint()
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
                        SystemTaskController.closeWindowToBackground(this@WindowScene)
                    }
                }
            })
            start()
        }
    }

    private val miniTouchListener = object : View.OnTouchListener {
        private val drag = MiniDrag(context)
        private var startLeft = 0f
        private var startTop = 0f
        private var curLpX = 0
        private var curLpY = 0
        private var tuckedPreview = false

        private fun cancelMiniDrag() {
            // The down event may have interrupted a previous docking spring.
            if (drag.active && inInteractiveStage) {
                val dest = resolveMiniSlot(curLpX <= 0, clampMiniY(curLpY))
                exitInteractiveStage(miniWidth, miniHeight, dest[0], dest[1], touchable = true)
                miniPosition = dest
            }
            drag.cancel()
            tuckedPreview = false
        }

        override fun onTouch(v: View?, event: MotionEvent): Boolean {
            if (isDestroyed || isClosing || isHidden) return true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    cancelCardAnimations()
                    cardContainer.alpha = 1f
                    WindowRuntime.onWindowInteracted(displayId)
                    drag.begin(event)
                    val curBounds = getScreenBounds()
                    startLeft = curBounds.left.toFloat()
                    startTop = curBounds.top.toFloat()
                    curLpX = (curBounds.exactCenterX() - realScreenWidth / 2f).roundToInt()
                    curLpY = (curBounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
                    tuckedPreview = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!drag.containsPointer(event)) return true
                    if (drag.move(event)) enterInteractiveStage(nonTouchable = false)
                    if (drag.dragging) {
                        val left = startLeft + drag.dx
                        val top = startTop + drag.dy
                        curLpX = (left + miniWidth / 2f - realScreenWidth / 2f).roundToInt()
                        curLpY = (top + miniHeight / 2f - realScreenHeight / 2f).roundToInt()
                        val inTuck = drag.pastEdge(curLpX, realScreenWidth, miniWidth)
                        if (inTuck != tuckedPreview) {
                            tuckedPreview = inTuck
                            runCatching { rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                        }
                        applyStageTransform(
                            left,
                            top,
                            miniWidth.toFloat(),
                            miniHeight.toFloat(),
                            cardAlpha = if (tuckedPreview) 0.72f else 1f
                        )
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (drag.pointerLifted(event)) cancelMiniDrag()
                }
                MotionEvent.ACTION_UP -> {
                    if (!drag.active) return true
                    val moved = drag.finish(event)
                    cancelCardAnimations()

                    if (!moved) {
                        cardContainer.alpha = 1f
                        restoreToNormalView()
                        return true
                    }
                    if (drag.close(event.rawY, realScreenHeight)) {
                        slideUpAndClose()
                        tuckedPreview = false
                        return true
                    }

                    val vx = drag.vx
                    val vy = drag.vy
                    val targetY = if (MiniDrag.flingToEdge(vy)) {
                        if (vy < 0) miniTopY() else miniBottomY()
                    } else clampMiniY(curLpY)
                    if (tuckedPreview || drag.pastEdge(curLpX, realScreenWidth, miniWidth) || drag.flungOut(curLpX)) {
                        collapseToHidden(onLeft = curLpX <= 0, targetY = targetY)
                    } else {
                        val dest = resolveMiniSlot(drag.dockLeft(curLpX), targetY)
                        val targetX = dest[0]
                        val resolvedY = dest[1]
                        val startCx = curLpX.toFloat()
                        val startCy = curLpY.toFloat()
                        val startAlpha = cardContainer.alpha
                        springAnim = SpringAnimator(
                            onUpdate = { sx, sy ->
                                if (!inInteractiveStage) return@SpringAnimator
                                val left = realScreenWidth / 2f + sx - miniWidth / 2f
                                val top = realScreenHeight / 2f + sy - miniHeight / 2f
                                applyStageTransform(
                                    left, top,
                                    miniWidth.toFloat(), miniHeight.toFloat(),
                                    cardAlpha = 1f
                                )
                            },
                            onEnd = {
                                springAnim = null
                                if (!isDestroyed && !isClosing && isMiniWindow && !isHidden && inInteractiveStage) {
                                    exitInteractiveStage(miniWidth, miniHeight, targetX, resolvedY, touchable = true)
                                    miniPosition = dest
                                }
                            }
                        ).also {
                            if (startAlpha != 1f) cardContainer.alpha = 1f
                            it.start(startCx, targetX.toFloat(), vx, startCy, resolvedY.toFloat(), vy)
                        }
                    }
                    tuckedPreview = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelCardAnimations()
                    cancelMiniDrag()
                }
            }
            return true
        }

        private fun collapseToHidden(onLeft: Boolean, targetY: Int) {
            miniDockPosition.onLeft = onLeft
            miniDockPosition.atTop = targetY <= 0
            miniPosition = intArrayOf(miniEdgeX(onLeft), targetY)
            isHidden = true
            FrameRateController.reconcile()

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
                        if (!cancelled) finishHiding()
                    }
                })
                start()
            }

            pendingHiddenCapsuleRunnable?.let(mainHandler::removeCallbacks)
            pendingHiddenCapsuleRunnable = Runnable {
                pendingHiddenCapsuleRunnable = null
                if (isHidden && !isDestroyed && !isClosing) {
                    HiddenDockController.registerHiddenWindow(this@WindowScene, onRight = !onLeft, targetY = targetY)
                }
            }.also {
                mainHandler.postDelayed(it, 80L)
            }
        }
    }

    private fun finishHiding() {
        if (!isHidden || !active || rootView.visibility != View.VISIBLE) return
        rootView.visibility = View.INVISIBLE
        updatePresentation()
        exitInteractiveStage(miniWidth, miniHeight,
            miniPosition[0], miniPosition[1], touchable = false)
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
        if (!active || isExpandingToFullscreen || config.manualRotation) return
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
            mainHandler.removeCallbacks(applyRequestedTurn)
            mainHandler.post(applyRequestedTurn)
        }
    }

    private var rotationTransition: WindowRotationTransition? = null
    private val applyRequestedTurn = Runnable { onFreeFormRotationChanged() }

    private fun onFreeFormRotationChanged() {
        if (!active || isExpandingToFullscreen || rotationTransition != null || turningSwipeHome != null) return
        // The active gesture will resume the latest orientation when it releases its bounds.
        if (inInteractiveStage) return
        session.cancelCapture()
        val wide = virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE
        if (wide == (displayWidth > displayHeight)) return
        cancelSpringAnimations()
        controls.hidePopupMenu(immediate = true)
        cancelCardAnimations()
        val from = getScreenBounds()
        if (!firstFrame.live || isHidden || !textureView.isAvailable ||
            DisplayChangeObserver.screenOff || !ValueAnimator.areAnimatorsEnabled()
        ) {
            applyRotation(from, null, animate = false)
            return
        }
        session.capture(from.width(), from.height()) { frame ->
            if (!active || isExpandingToFullscreen || isHidden || inInteractiveStage ||
                wide != (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE)
            ) {
                frame?.recycle()
                return@capture
            }
            applyRotation(from, frame, animate = true)
        }
    }

    private fun applyRotation(from: Rect, frame: Bitmap?, animate: Boolean) {
        val oldWidth = displayWidth
        displayWidth = displayHeight
        displayHeight = oldWidth
        centeredPreview = false
        fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
            ?: textureView.surfaceTexture?.setDefaultBufferSize(displayWidth, displayHeight)
        session.resize(displayWidth, displayHeight, displayDpi)
        initMiniSize()
        computeInitialNormalSize()
        val target = positionAfterTurn(from.centerX(), from.centerY())
        if (!animate || !rootView.isAttachedToWindow) {
            frame?.recycle()
            placeAfterTurn(target)
            return
        }

        clearExpandFreezeLayer()
        if (frame != null) {
            snapshotBridgeView.aspectRatio = frame.width.toFloat() / frame.height
            snapshotBridgeView.setSnapshot(frame, recycleOnClear = true)
        }
        isAnimating = true
        enterInteractiveStage(nonTouchable = true)
        val w = if (isMiniWindow) miniWidth else normalWidth
        val h = if (isMiniWindow) miniHeight else normalHeight
        val left = (realScreenWidth - w) / 2 + target[0]
        val top = (realScreenHeight - h) / 2 + target[1]
        val to = Rect(left, top, left + w, top + h)
        val turn = WindowRotationTransition(
            cardContainer, textureView, if (frame == null) null else snapshotBridgeView,
            from, to, cornerFraction, ::updateTurningBounds,
        ) {
            rotationTransition = null
            isAnimating = false
            clearExpandFreezeLayer()
            controls.finishRotation()
            if (active) {
                exitInteractiveStage(w, h, target[0], target[1], touchable = !isHidden)
            }
        }
        rotationTransition = turn
        stageBaseW = turn.width
        stageBaseH = turn.height
        cardContainer.layoutParams = FrameLayout.LayoutParams(turn.width, turn.height, Gravity.TOP or physicalLeftGravity())
        cardContainer.scaleX = 1f
        cardContainer.scaleY = 1f
        cardContainer.alpha = 1f
        controls.borderView.alpha = 0f
        turn.play()
    }

    private fun updateTurningBounds(w: Int, h: Int, radius: Float) {
        stageVisLeft = cardContainer.translationX
        stageVisTop = cardContainer.translationY
        stageVisW = w.toFloat()
        stageVisH = h.toFloat()
        if (isMiniWindow) return
        controls.positionForRotation(w - stageBaseW, h - stageBaseH, radius)
    }

    private fun positionAfterTurn(cx: Int, cy: Int): IntArray {
        val normal = if (isMiniWindow || isHidden) {
            viewport.clampDragOffset(savedNormalX, savedNormalY, normalWidth, normalHeight)
        } else viewport.clampLaunchAnchor(cx, cy, normalWidth, normalHeight)
        savedNormalW = normalWidth
        savedNormalH = normalHeight
        savedNormalX = normal[0]
        savedNormalY = normal[1]
        if (!isMiniWindow && !isHidden) return normal
        val loc = normalizeMiniLocation(getMiniLocation())
        val target = if (isHidden) loc else resolveMiniSlot(miniDockPosition.onLeft, loc[1])
        miniPosition = target.copyOf()
        return target
    }

    private fun placeAfterTurn(target: IntArray) {
        val mini = isMiniWindow || isHidden
        windowLayoutParams.width = if (mini) miniWidth else normalWidth
        windowLayoutParams.height = if (mini) miniHeight else normalHeight
        windowLayoutParams.x = target[0]
        windowLayoutParams.y = target[1]
        if (!mini) controls.updateTopPillWidth(normalWidth)
        cardContainer.resetPivot()
        updateChromeStyle()
        safeUpdateLayout(rootView, windowLayoutParams)
        resumeLayout()
    }

    private fun onScreenOrientationChanged() {
        if (!active || isExpandingToFullscreen) return
        // A close in progress must still return its task to the background after rotation.
        if (!isHidden && closeAnimator?.isStarted == true) return
        if (turningSwipeHome != null) {
            // WMS may still be presenting landscape frames. The preview changes
            // axes only in the layout pass for the new buffer.
            refreshDisplayMetricsCache()
            initMiniSize()
            return
        }
        session.cancelCapture()
        cancelSpringAnimations()
        controls.hidePopupMenu(immediate = true)
        cancelCardAnimations()
        val previous = getScreenBounds()
        val oldW = realScreenWidth
        val oldH = realScreenHeight
        if (inInteractiveStage) {
            exitInteractiveStage(previous.width(), previous.height(),
                previous.centerX() - oldW / 2, previous.centerY() - oldH / 2, !isHidden)
        }
        refreshDisplayMetricsCache()
        initMiniSize()
        computeInitialNormalSize()
        val cx = (previous.exactCenterX() * realScreenWidth / oldW).roundToInt()
        val cy = (previous.exactCenterY() * realScreenHeight / oldH).roundToInt()
        placeAfterTurn(positionAfterTurn(cx, cy))
    }

    private fun resumeRequestedTurn() {
        if ((displayWidth > displayHeight) != (virtualDisplayRotation == VIRTUAL_DISPLAY_ROTATION_LANDSCAPE)) {
            mainHandler.removeCallbacks(applyRequestedTurn)
            mainHandler.post(applyRequestedTurn)
        }
    }

    // Keep the non-touchable overlay at a fixed origin through the display
    // change. Resizing a card-sized WMS surface here can expose the new
    // wide buffer at the old tall surface's top-left for one frame.
    private fun layoutSwipePreview(home: Rect?) {
        val wasTurning = turningSwipeHome != null
        turningSwipeHome = home?.takeIf {
            initialLandscape == true && it.width() < it.height() && (wasTurning || !screenIsPortrait())
        }
        val turning = turningSwipeHome != null
        windowLayoutParams.apply {
            width = if (turning) WindowManager.LayoutParams.MATCH_PARENT else normalWidth
            height = if (turning) WindowManager.LayoutParams.MATCH_PARENT else normalHeight
            x = if (turning) 0 else savedNormalX
            y = if (turning) 0 else savedNormalY
        }
        if (turning) {
            if (!screenIsPortrait()) lastLandscapeRotation = screenRotation
            cardContainer.layoutParams = FrameLayout.LayoutParams(normalWidth, normalHeight, Gravity.CENTER)
        } else if (wasTurning) {
            cardContainer.rotation = 0f
            cardContainer.translationX = 0f
            cardContainer.translationY = 0f
            cardContainer.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
    }

    private fun alignSwipePreview(home: Rect, width: Int, height: Int) {
        WindowGeometry.swipePreviewPose(home.centerX(), home.centerY(), width, height,
            lastLandscapeRotation == Surface.ROTATION_270) { x, y, angle ->
            cardContainer.rotation = angle
            cardContainer.translationX = x - width * .5f
            cardContainer.translationY = y - height * .5f
        }
    }

    private fun swipeBounds(home: Rect): Rect {
        if (initialLandscape != true || home.width() >= home.height()) return home
        val halfW = home.height() / 2
        val halfH = home.width() / 2
        return WindowGeometry.swipePreviewPose(home.centerX(), home.centerY(), realScreenWidth, realScreenHeight,
            screenRotation == Surface.ROTATION_270) { x, y, _ ->
            Rect(x - halfW, y - halfH, x + halfW, y + halfH)
        }
    }

    // A task moves back to the primary display once. Transition completion and
    // cancellation share the same release path, including orientation changes.
    private var expansion: FullscreenTransition? = null

    private fun startSurfaceControlledExpand() {
        refreshDisplayMetricsCache()
        cancelSpringAnimations(finalizeMiniLayout = false)
        cancelCardAnimations()
        controls.hidePopupMenu(immediate = true)
        WindowRuntime.clearBackFocusIfMatches(displayId, transitioning = true)
        fixedSurfaceTexture?.setTargetFrameRate(0)
        FrameRateController.reconcile(immediate = true)
        session.cancelCapture()
        var task = WindowRuntime.getTopTaskIdOnDisplay(displayId).takeIf { it > 0 } ?: taskId
        val bounds = getScreenBounds()
        val width = textureView.width
        val height = textureView.height
        fun finish(moved: Boolean) {
            if (isDestroyed) return
            expansion = null
            if (!moved) componentName?.let {
                runCatching { AndroidHostServices.launch(it, userId, Display.DEFAULT_DISPLAY) }
                    .onFailure { error -> HostLog.w("Fullscreen launch failed", error) }
            }
            realDestroy()
        }
        fun move(coveredTurn: Boolean = false): Boolean {
            if (isDestroyed || task <= 0) return false
            // A child task may have come forward during the zoom. Watch the task we actually move.
            val previous = task
            task = WindowRuntime.getTopTaskIdOnDisplay(displayId).takeIf { it > 0 } ?: task
            val moved = SystemTaskController.moveTaskFromDisplayToDefault(
                displayId, task, coveredTurn && task == previous,
            )
            if (moved) session.stopOutputAfterMove()
            return moved
        }

        if (task <= 0 || bounds.isEmpty || width <= 0 || height <= 0 || !firstFrame.live ||
            !session.attached || SystemTaskController.isTaskInActiveTransition(task)) {
            // An existing Shell transition still owns the task. Never move it twice.
            finish(move())
            return
        }

        clearExpandFreezeLayer()
        val target = SystemTaskController.fullscreenTarget(
            task, screenIsPortrait() && width > height, lastLandscapeRotation == Surface.ROTATION_270,
        )
        val turn = target.quarterTurn
        val fullWidth = if (turn == 0) realScreenWidth else realScreenHeight
        val fullHeight = if (turn == 0) realScreenHeight else realScreenWidth
        val primaryDpi = context.resources.displayMetrics.densityDpi
        val topInset = target.statusInset(screenRotation, statusBarHeightPx).coerceIn(0, fullHeight - 1)
        val path = FullscreenGeometry(bounds.left, bounds.top, bounds.width(), bounds.height(),
            fullWidth, fullHeight - topInset, radius(bounds.width(), bounds.height()), 0f,
            contentTop = topInset, quarterTurn = turn)
        controls.resetInverseScale()
        controls.setHandleAlpha(0f)
        controls.borderView.alpha = 0f
        controls.hideActionHint()
        textureView.setOnTouchListener(null)
        inInteractiveStage = false
        // Keep the producer at its measured size. Only the card and its outline move.
        val gravity = if (turn != 0) Gravity.CENTER else Gravity.TOP or physicalLeftGravity()
        cardContainer.layoutParams = FrameLayout.LayoutParams(width, height, gravity)
        windowLayoutParams.apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            this.width = if (turn != 0) WindowManager.LayoutParams.MATCH_PARENT else realScreenWidth
            this.height = if (turn != 0) WindowManager.LayoutParams.MATCH_PARENT else realScreenHeight
            x = 0
            y = 0
        }
        applyDimPolicy(updateNow = false, forceDisable = true)
        safeUpdateLayout(rootView, windowLayoutParams)

        val transition = FullscreenTransition(
            card = cardContainer, path = path,
            freeze = { ready ->
                if (fixedSurfaceTexture?.holdForExit(textureView, width, height) == true) ready(true)
                else session.capture(width, height) { frame ->
                    if (!active || !isExpandingToFullscreen) {
                        frame?.recycle()
                        return@capture
                    }
                    if (frame != null) {
                        snapshotBridgeView.aspectRatio = contentAspectRatio()
                        snapshotBridgeView.setSnapshot(frame, recycleOnClear = true)
                        textureView.alpha = 0f
                    }
                    ready(frame != null)
                }
            },
            transfer = ::move,
            targetDrawn = {
                SystemTaskController.taskDrawnOnDisplay(task, Display.DEFAULT_DISPLAY, path.wideToWide, target.showStatus)
            },
            finish = ::finish,
            immersive = target.showStatus == false,
        )
        expansion = transition
        if (topInset > 0 || displayWidth != fullWidth || displayHeight != fullHeight || displayDpi != primaryDpi) {
            TaskMigrationHook.markTaskTracked(task)
            runCatching { transition.prepareLayout(session, primaryDpi) }
                .onFailure { HostLog.d("Fullscreen relayout unavailable", it) }
        }
        runCatching { transition.play() }.onFailure { transition.complete() }
    }

    private fun clearExpandFreezeLayer() {
        if (::snapshotBridgeView.isInitialized) {
            snapshotBridgeView.animate().cancel()
            snapshotBridgeView.clear()
        }
    }

    // Touch forwarding

    private fun forwardMotionEvent(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) snapshotBridgeView.finishPan()
        if (!normal || displayId <= 0 || !textureView.isAvailable) return
        val width = textureView.width
        val height = textureView.height
        if (width == 0 || height == 0) return
        val copy = MotionEvent.obtain(event)
        try {
            touchMatrix.setScale(displayWidth.toFloat() / width, displayHeight.toFloat() / height)
            copy.transform(touchMatrix)
            AndroidHostServices.sendToWindow(copy, displayId)
        } catch (failure: Exception) {
            HostLog.w("Touch dispatch failed for display $displayId", failure)
        } finally {
            copy.recycle()
        }
    }

    // Teardown

    fun realDestroy() {
        if (isDestroyed) return
        val prewarmOnly = isPreparedForHandoff
        isDestroyed = true
        isClosing = true
        isPreparedForHandoff = false
        mainHandler.removeCallbacks(applyRequestedTurn)
        mainHandler.removeCallbacks(applyDeferredOptions)
        deferredOptions = null
        expansion?.cancel()
        expansion = null
        pendingTaskMoveRetryRunnable?.let(mainHandler::removeCallbacks)
        pendingTaskMoveRetryRunnable = null
        cancelSpringAnimations(finalizeMiniLayout = false)
        if (::controls.isInitialized) controls.cancelAnimations()
        cancelCardAnimations()
        clearExpandFreezeLayer()
        DisplayChangeObserver.unwatch(this)
        if (::firstFrame.isInitialized) firstFrame.cancel()
        HiddenDockController.unregisterHiddenWindow(this, animateRetract = false)
        if (rootRegistered) {
            rootRegistered = false
            runCatching { AndroidHostServices.windowManager.removeViewImmediate(rootView) }
                .onFailure { runCatching { AndroidHostServices.windowManager.removeView(rootView) } }
        }
        WindowRuntime.detach(this)
        session.release(prewarmOnly = prewarmOnly)
        val consumer = fixedSurfaceTexture
        fixedSurfaceTexture = null
        consumer?.setTargetFrameRate(0)
        if (consumer != null && !consumer.isReleased &&
            (!::textureView.isInitialized || !textureView.isAttachedToWindow)
        ) runCatching { consumer.release() }
    }

    private fun cancelCardAnimations(keepPendingWide: Boolean = active && !isMiniWindow) {
        if (::cardContainer.isInitialized) {
            cancelOpening(keepPendingWide)
            cardContainer.animate().setUpdateListener(null).setListener(null).cancel()
            if (revealingMini) finishMiniReveal()
            cardContainer.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun cancelSpringAnimations(finalizeMiniLayout: Boolean = true) {
        rotationTransition?.finish()
        springAnim?.cancel()
        springAnim = null
        elasticSnapAnim?.cancel()
        elasticSnapAnim = null
        dragFeedback?.cancel()
        stageSettleAnim?.cancel()
        stageSettleAnim = null
        closeAnimator?.cancel()
        closeAnimator = null
        miniTransition?.finish(settle = finalizeMiniLayout)
        val pendingDock = pendingHiddenCapsuleRunnable
        pendingDock?.let(mainHandler::removeCallbacks)
        pendingHiddenCapsuleRunnable = null
        if (finalizeMiniLayout && isHidden && active) {
            // Rotation can cancel the slide before the delayed capsule is registered.
            finishHiding()
            pendingDock?.run()
        }
    }

    private fun safeUpdateLayout(view: View, lp: WindowManager.LayoutParams) {
        if (!isDestroyed && view.isAttachedToWindow) {
            runCatching { AndroidHostServices.windowManager.updateViewLayout(view, lp) }
        }
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

    // TextureView.SurfaceTextureListener

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        ensureVirtualDisplayAttached(surface)
    }

    fun attachPreparedSnapshot(bitmap: Bitmap) {
        if (!active || isExpandingToFullscreen || !::firstFrame.isInitialized || !firstFrame.acceptsPreview) {
            if (bitmap.config != Bitmap.Config.HARDWARE) bitmap.recycle()
            return
        }
        if (bitmap.isRecycled) return
        // Recents may have changed bar visibility since prewarming. Read
        // the source layout when the preview arrives, before moving the task.
        if (landscapeSwipe && isPreparedForHandoff && !screenIsPortrait()) {
            previewStatusTop = SystemTaskController.fullscreenTarget(taskId, false, false, entering = true)
                .statusInset(screenRotation, statusBarHeightPx)
        }
        val w = if (startHiddenForHandoff) normalWidth else windowLayoutParams.width
        val h = if (startHiddenForHandoff) normalHeight else windowLayoutParams.height
        val anchor = WindowGeometry.swipeAnchor(realScreenWidth, realScreenHeight, w, h, statusBarHeightPx)
        snapshotBridgeView.aspectRatio = w.toFloat() / h.coerceAtLeast(1)
        val start = WindowGeometry.swipeAnchorX(landscapeSwipe, rootView.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        snapshotBridgeView.setSnapshot(bitmap, recycleOnClear = bitmap.config != Bitmap.Config.HARDWARE,
            anchorY = anchor, anchorX = start)
        firstFrame.previewReady()
    }

    fun updatePreparedBounds(bounds: Rect?) {
        if (!active || !isPreparedForHandoff || !::rootView.isInitialized) return
        if (bounds != null && !bounds.isEmpty) {
            val mapped = swipeBounds(bounds)
            val ew = (mapped.width() / 2) * 2
            val eh = (mapped.height() / 2) * 2
            val lx = (mapped.centerX() - realScreenWidth / 2f).roundToInt()
            val ly = (mapped.centerY() - realScreenHeight / 2f).roundToInt()
            if (abs(normalWidth - ew) > 1 || abs(normalHeight - eh) > 1 ||
                abs(savedNormalX - lx) > 1 || abs(savedNormalY - ly) > 1 ||
                (turningSwipeHome != null && turningSwipeHome != bounds)
            ) {
                normalWidth = ew.coerceAtLeast(2)
                normalHeight = eh.coerceAtLeast(2)
                savedNormalW = normalWidth
                savedNormalH = normalHeight
                savedNormalX = lx
                savedNormalY = ly
                layoutSwipePreview(bounds)
                controls.updateTopPillWidth(normalWidth)
                updateChromeStyle()
                safeUpdateLayout(rootView, windowLayoutParams)
            }
        }
    }

    val hasSubmittedPreview: Boolean
        get() = ::firstFrame.isInitialized && firstFrame.previewSubmitted

    fun revealPreparedOverlay() {
        if (!active || !isPreparedForHandoff) return
        firstFrame.requestPreview()
        if (landscapeSwipe) {
            // Begin matching the compact layout as soon as the launcher
            // reveals the preview. Commit may follow several frames later.
            snapshotBridgeView.settleLandscape(previewStatusTop, displayHeight, releaseOnEnd = false)
        }
    }

    fun commitPreparedSwipeWindow() {
        if (!active || !isPreparedForHandoff) return
        revealPreparedOverlay()
        isPreparedForHandoff = false
        isFocusedWindow = true
        if (!landscapeSwipe && snapshotBridgeView.hasCenteredArtwork) {
            centeredPreview = true
            snapshotBridgeView.panToCenter(releaseOnEnd = false)
        }
        if (session.attached) dispatchInitialTaskLaunch()
    }

    private fun dispatchInitialTaskLaunch() {
        if (WindowRuntime.getWindow(displayId) === this) return
        if (!WindowRuntime.attach(this)) return realDestroy()
        firstFrame.beginMove(::launchOnDisplay)
    }

    private fun launchOnDisplay() {
        if (!active || WindowRuntime.getWindow(displayId) !== this) return
        if (taskId > 0) {
            val initialDelay = if (directToMini) MINI_TASK_MOVE_DELAY_MS else 0L
            val moveAction = {
                if (!isDestroyed && !isClosing && displayId >= 0) {
                    WindowRuntime.moveTaskToDisplay(taskId, displayId)
                }
            }
            // Register before moving. The task listener can run inline on this thread.
            pendingTaskMoveRetryRunnable?.let(mainHandler::removeCallbacks)
            pendingTaskMoveRetryRunnable = Runnable {
                pendingTaskMoveRetryRunnable = null
                if (!isDestroyed && !isClosing && displayId >= 0 &&
                    !WindowRuntime.hasPendingMove(taskId) &&
                    !WindowRuntime.recoverTask(this)
                ) {
                    HostLog.d("$TAG: Retry moveTaskToDisplay($taskId -> $displayId) after transition settle")
                    WindowRuntime.moveTaskToDisplay(taskId, displayId)
                }
            }.also {
                mainHandler.postDelayed(it, initialDelay + 600L)
            }
            if (initialDelay > 0L) mainHandler.postDelayed(moveAction, initialDelay) else moveAction()
        } else if (componentName != null && userId >= 0) {
            WindowRuntime.startComponent(this)
        }
    }

    private fun ensureVirtualDisplayAttached(surface: SurfaceTexture) {
        if (session.attached || !active) return
        runCatching {
            fixedSurfaceTexture?.applyFixedSize(displayWidth, displayHeight)
                ?: surface.setDefaultBufferSize(displayWidth, displayHeight)
            displayId = session.connect(
                surface,
                displayWidth,
                displayHeight,
                displayDpi,
                minRefreshRateHz = maxOf(config.focusedFps, config.unfocusedFps, config.miniFps).toFloat(),
            )
            if (landscapeSwipe && !screenIsPortrait()) session.alignLandscapeCutout()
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

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        val produced = (surface as? WindowSurfaceTexture)?.presented() == true
        if (produced) rotationTransition?.frameArrived()
        if (!::firstFrame.isInitialized || firstFrame.live || !firstFrame.frameUpdated(produced)) return
        snapshotBridgeView.checkFirstFrame(session) { centered ->
            if (active && !firstFrame.live && !isExpandingToFullscreen) centeredPreview = centered
        }
    }
}
