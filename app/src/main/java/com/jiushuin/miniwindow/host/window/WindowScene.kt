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
import com.jiushuin.miniwindow.core.producerFps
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
import kotlin.math.abs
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
    cascadeIndex: Int = 0,
    private val initialLandscape: Boolean? = null,
    private val startHiddenForHandoff: Boolean = false,
    private val explicitBounds: Rect? = null
) : TextureView.SurfaceTextureListener {

    /** Coordinates are physical pixels on the default display. */
    fun imeTarget(): Pair<Rect, Int>? {
        if (!normal || sizes.displayHeight <= 0) return null
        return getScreenBounds() to sizes.displayHeight
    }

    companion object {
        private const val TAG = "WindowScene"

        private const val MINI_TASK_MOVE_DELAY_MS = 120L
        private val EXPAND_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }

    private val context: Context = baseContext
    private var density: Float = context.resources.displayMetrics.density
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
                val target = sizes.swipeBounds(home)
                positionAfterTurn(target.centerX(), target.centerY())
                layoutSwipePreview(null)
            }
            if (!isHidden && miniTransition == null && rotationTransition == null) {
                windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            applyDimPolicy(updateNow = false)
            updateChromeStyle()
            safeUpdateLayout(rootView, windowLayoutParams)
            if (!isMiniWindow && !isHidden) controls.revealHandles()
        }
        if (landscapeSwipe && fadeMs == 0L) {
            snapshotBridgeView.settleLandscape(previewStatusTop, sizes.displayHeight, releaseOnEnd = true)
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
        if (presentationPaused) FrameRateController.reconcile()
        resumeLayout()
        WindowLaunchController.presented(this)
    }

    private fun frameRole(): WindowFrameRole = when {
        !active || isExpandingToFullscreen || isPreparedForHandoff -> WindowFrameRole.BYPASS
        isHidden -> WindowFrameRole.HIDDEN
        isMiniWindow && miniTransition != null -> WindowFrameRole.BYPASS
        isMiniWindow -> WindowFrameRole.MINI
        isFocusedWindow -> WindowFrameRole.FOCUSED
        else -> WindowFrameRole.UNFOCUSED
    }

    // isHidden changes at the beginning of the exit animation, while the card is still visible.
    private val presentationPaused get() =
        DisplayChangeObserver.screenOff || rootView.visibility != View.VISIBLE

    fun producerRate(options: WindowOptions): Int =
        options.producerFps(frameRole(), paused = hasLiveContent && presentationPaused)

    /** Visible windows keep their native buffer size while applying role-based frame pacing. */
    fun updatePresentation() {
        if (!active || !::firstFrame.isInitialized || !firstFrame.live) return
        val paused = presentationPaused
        val role = frameRole()
        val mini = role == WindowFrameRole.MINI
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            // Keep a small, passively updating texture out of primary display rate selection.
            val rate = when {
                paused || mini || role == WindowFrameRole.HIDDEN -> View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
                (role == WindowFrameRole.FOCUSED || role == WindowFrameRole.UNFOCUSED) &&
                    config.targetFps(role) == 0 -> View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                else -> View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
            if (textureView.requestedFrameRate.toBits() != rate.toBits()) textureView.requestedFrameRate = rate
        }
        fixedSurfaceTexture?.apply {
            setPresentationPaused(paused)
            setTargetFrameRate(if (paused) 0 else config.targetFps(role), mini = mini && !paused)
        }
    }

    private val sizes = WindowLayout(context, initialLandscape, cascadeIndex)
    private val realScreenWidth get() = sizes.viewport.width
    private val realScreenHeight get() = sizes.viewport.height
    private val landscapeSwipe = startHiddenForHandoff && initialLandscape == true
    // Only the full-size preview can contain a status strip. The compact
    // task has no status bar, including its first layout during handoff.
    private var previewStatusTop = 0

    private class MiniDockPosition(var onLeft: Boolean = false, var atTop: Boolean = true)
    private val miniDockPosition = MiniDockPosition()
    private var miniPosition = intArrayOf(-1, -1)

    private var outlineRadiusPx = 0f

    private val touchMatrix = Matrix()
    private var springAnim: SpringAnimator? = null

    fun screenTurned(rotation: Int) {
        if (sizes.screenRotation == rotation || isDestroyed) return
        val portrait = sizes.screenIsPortrait()
        if (!portrait) sizes.lastLandscapeRotation = sizes.screenRotation
        sizes.screenRotation = rotation
        if (portrait == sizes.screenIsPortrait()) return
        if (!isExpandingToFullscreen) onScreenOrientationChanged()
        else if (sizes.screenIsPortrait() || expansion?.awaitingLandscape != true) {
            session.cancelCapture()
            expansion?.complete()
        }
    }

    fun start() {
        runCatching {
            DisplayChangeObserver.watch(this)
            hostTrace("MiniWindow.buildViews") {
                sizes.initConfig(config)
                buildViews()
            }
            firstFrame = SwipeWindowTransition(
                cardContainer, textureView, startHiddenForHandoff,
                waitingForTask = { pendingTaskMoveRetryRunnable != null || WindowRuntime.hasPendingMove(taskId) },
                onReady = ::showLiveContent,
                recoverTask = { WindowRuntime.recoverTask(this) },
                onEmpty = { if (active && !isExpandingToFullscreen) realDestroy() },
                wideTargetDrawn = if (landscapeSwipe) {
                    { SystemTaskController.taskDrawnOnDisplay(taskId, displayId, expectWide = true) }
                } else null,
                portraitTargetDrawn = if (!landscapeSwipe && taskId > 0) {
                    { SystemTaskController.taskDrawnOnDisplay(taskId, displayId) }
                } else null,
            )
            if (directToMini) initWindowAsMini() else initWindowNormal()
        }.onFailure {
            HostLog.e("MiniWindow could not attach its root", it)
            realDestroy()
        }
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

        outlineRadiusPx = sizes.radius(sizes.normalWidth, sizes.normalHeight)
        cardContainer = WindowCard(context).apply {
            // Keep all fingers on the initial target. The app still receives
            // multi-touch, but two different controls cannot own the same drag.
            isMotionEventSplittingEnabled = false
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
        val fixedSt = WindowSurfaceTexture(sizes.displayWidth, sizes.displayHeight)
        fixedSurfaceTexture = fixedSt
        textureView = TextureView(context).apply {
            alpha = 0f
            setSurfaceTexture(fixedSt)
            surfaceTextureListener = this@WindowScene
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    firstFrame.previewAttached(trackRotation = turningSwipeHome != null)
                    // A fast display can finish before the first traversal. Do not
                    // move a task or evict another window from inside that traversal.
                    if (session.attached && !isPreparedForHandoff) v.post { dispatchInitialTaskLaunch() }
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
        snapshotBridgeView = SnapshotBridgeView(context, sizes.contentAspectRatio()).apply {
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
        controls = WindowControls(cardContainer, sizes.topPillHeightPx, sizes.normalWidth, outlineRadiusPx, ::onWindowAction)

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
            val nextFlags = if (nonTouchable) {
                windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            if (nextFlags != windowLayoutParams.flags) {
                windowLayoutParams.flags = nextFlags
                safeUpdateLayout(rootView, windowLayoutParams)
            }
            return
        }
        sizes.refreshDisplayMetricsCache()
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

        cardContainer.layoutParams = FrameLayout.LayoutParams(
            stageBaseW,
            stageBaseH,
            Gravity.TOP or physicalLeftGravity()
        )
        applyStageTransform(visLeft, visTop, visW, visH, cardAlpha = cardContainer.alpha)

        windowLayoutParams.width = realScreenWidth
        windowLayoutParams.height = realScreenHeight
        windowLayoutParams.x = 0
        windowLayoutParams.y = 0
        windowLayoutParams.flags = if (nonTouchable) {
            windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        safeUpdateLayout(rootView, windowLayoutParams)
    }

    // Pointer moves and docking springs often change only position. Stage entry, rotation
    // and mode changes still establish the pivot, inverse scale and chrome explicitly.
    private fun moveStage(
        left: Float, top: Float, width: Float, height: Float, cardAlpha: Float = cardContainer.alpha,
    ) {
        if (width != stageVisW || height != stageVisH) {
            applyStageTransform(left, top, width, height, cardAlpha)
            return
        }
        translateStage(left, top, cardAlpha)
    }

    private fun translateStage(left: Float, top: Float, alpha: Float) {
        stageVisLeft = left
        stageVisTop = top
        cardContainer.translationX = left
        cardContainer.translationY = top
        if (cardContainer.alpha != alpha) cardContainer.alpha = alpha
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

        stageVisW = safeW
        stageVisH = safeH

        cardContainer.pivotX = 0f
        cardContainer.pivotY = 0f
        translateStage(visLeft, visTop, cardAlpha)
        cardContainer.scaleX = sx
        cardContainer.scaleY = sy
        controls.applyInverseScale(sx, sy)
        setVisualCornerRadius(WindowGeometry.radius(safeW, safeH, sizes.cornerFraction), sx)
    }

    private fun normalizeStageVisualState() {
        if (!inInteractiveStage || stageBaseW <= 0 || stageBaseH <= 0) return
        if (abs(stageVisW - stageBaseW) < 0.5f && abs(stageVisH - stageBaseH) < 0.5f &&
            abs(cardContainer.alpha - 1f) < 0.01f
        ) return
        val cx = stageVisLeft + stageVisW / 2f
        val cy = stageVisTop + stageVisH / 2f
        applyStageTransform(
            cx - stageBaseW / 2f,
            cy - stageBaseH / 2f,
            stageBaseW.toFloat(),
            stageBaseH.toFloat(),
            cardAlpha = 1f,
        )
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
        fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
        safeUpdateLayout(rootView, windowLayoutParams)
        resumeLayout()
    }

    private fun initWindowNormal() {
        val pos = sizes.initialPosition(explicitBounds, anchorX, anchorY)
        sizes.saveNormal(pos[0], pos[1])

        windowLayoutParams = buildBaseLayoutParams(sizes.normalWidth, sizes.normalHeight, pos[0], pos[1])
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
        enterWideOnFrame = !fromGesture && sizes.displayWidth > sizes.displayHeight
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
        sizes.screenRotation = AndroidHostServices.displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: sizes.screenRotation
        val preferLeft = miniDockPosition.onLeft
        val preferredY = if (miniDockPosition.atTop) sizes.miniTopY() else sizes.miniBottomY()
        isFocusedWindow = false
        isMiniWindow = true
        val location = resolveMiniSlot(preferLeft, preferredY)
        miniPosition = location.copyOf()

        val pos = sizes.cascadePosition()
        sizes.saveNormal(pos[0], pos[1])

        windowLayoutParams = buildBaseLayoutParams(sizes.miniWidth, sizes.miniHeight, location[0], location[1])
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
        // The producer can start while WMS lays out the overlay. Do not wait for
        // TextureView's first traversal to make synchronous display-manager calls.
        fixedSurfaceTexture?.let(::ensureVirtualDisplayAttached)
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
            setVisualCornerRadius(WindowGeometry.radius(stageVisW, stageVisH, sizes.cornerFraction))
        } else if (turningSwipeHome != null) {
            setVisualCornerRadius(sizes.radius(sizes.normalWidth, sizes.normalHeight), 1f)
        } else {
            setVisualCornerRadius(sizes.radius(windowLayoutParams.width, windowLayoutParams.height), 1f)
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

    private var metricsPending = false
    private val applyMetrics = Runnable { if (metricsPending) screenMetricsChanged() }

    fun screenMetricsChanged() {
        if (!active || isExpandingToFullscreen) return
        metricsPending = true
        if (!hasLiveContent || inInteractiveStage || isAnimating || revealingMini ||
            turningSwipeHome != null || rotationTransition != null
        ) return
        metricsPending = false
        val previous = getScreenBounds()
        val old = sizes.viewport
        session.cancelCapture()
        controls.hidePopupMenu(immediate = true)
        val statusBar = sizes.statusBarHeightPx
        val navigationBar = sizes.navBarHeightPx
        sizes.initConfig(config)
        val currentDensity = context.resources.displayMetrics.density
        if (density != currentDensity || statusBar != sizes.statusBarHeightPx || navigationBar != sizes.navBarHeightPx) {
            if (density != currentDensity) controls.updateDensity(sizes.topPillHeightPx)
            density = currentDensity
            dragFeedback?.cancel()
            dragFeedback = null
            if (!isMiniWindow) attachNormalTouchHandlers()
        }
        fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
            ?: textureView.surfaceTexture?.setDefaultBufferSize(sizes.displayWidth, sizes.displayHeight)
        session.resize(sizes.displayWidth, sizes.displayHeight, sizes.displayDpi)
        val cx = (previous.exactCenterX() * realScreenWidth / old.width.coerceAtLeast(1)).roundToInt()
        val cy = (previous.exactCenterY() * realScreenHeight / old.height.coerceAtLeast(1)).roundToInt()
        placeAfterTurn(positionAfterTurn(cx, cy))
    }

    private fun resumeLayout() {
        if (!active || isExpandingToFullscreen || isPreparedForHandoff || inInteractiveStage || isAnimating) return
        if (metricsPending && !mainHandler.hasCallbacks(applyMetrics)) mainHandler.post(applyMetrics)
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
        if (resolvedDpi != sizes.displayDpi) {
            sizes.displayDpi = resolvedDpi
            session.resize(sizes.displayWidth, sizes.displayHeight, sizes.displayDpi)
            fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
        }

        if (floatSizeChanged) {
            sizes.initMiniSize(config)
        }
        if (sizeChanged) {
            sizes.computeInitialNormalSize(config)
        }

        if (isMiniWindow || isHidden) {
            if (sizeChanged) {
                val clampedSaved = sizes.viewport.clampDragOffset(sizes.savedNormalX, sizes.savedNormalY, sizes.normalWidth, sizes.normalHeight)
                sizes.saveNormal(clampedSaved[0], clampedSaved[1])
            }
            if (floatSizeChanged && !isHidden) {
                val norm = sizes.normalizeMiniLocation(getMiniLocation())
                val target = resolveMiniSlot(miniDockPosition.onLeft, norm[1])
                miniPosition = target.copyOf()
                windowLayoutParams.width = sizes.miniWidth
                windowLayoutParams.height = sizes.miniHeight
                windowLayoutParams.x = target[0]
                windowLayoutParams.y = target[1]
                updateChromeStyle()
                fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
                applyDimPolicy(updateNow = true)
            }
        } else if (sizeChanged) {
            val clamped = sizes.viewport.clampDragOffset(windowLayoutParams.x, windowLayoutParams.y, sizes.normalWidth, sizes.normalHeight)
            windowLayoutParams.width = sizes.normalWidth
            windowLayoutParams.height = sizes.normalHeight
            windowLayoutParams.x = clamped[0]
            windowLayoutParams.y = clamped[1]
            sizes.saveNormal(clamped[0], clamped[1])
            controls.updateTopPillWidth(sizes.normalWidth)
            updateChromeStyle()
            fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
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
        turningSwipeHome?.let { return sizes.swipeBounds(it) }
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
            return intArrayOf(sizes.miniEdgeX(miniDockPosition.onLeft), windowLayoutParams.y)
        }
        return intArrayOf(windowLayoutParams.x, windowLayoutParams.y)
    }

    fun getMiniSlotMetrics(): Triple<Boolean, Int, Int> {
        val targetY = miniPosition[1].takeIf { it != -1 } ?: windowLayoutParams.y
        return Triple(miniDockPosition.onLeft, targetY, sizes.miniHeight)
    }

    private fun resolveMiniSlot(preferLeft: Boolean, preferredY: Int): IntArray {
        val (resolvedLeft, resolvedY) = WindowRuntime.resolveNonOverlappingMiniSlot(
            requester = this,
            preferLeft = preferLeft,
            preferredY = preferredY,
            reqHeight = sizes.miniHeight,
            minY = sizes.miniTopY(),
            maxY = sizes.miniBottomY()
        )
        miniDockPosition.onLeft = resolvedLeft
        miniDockPosition.atTop = resolvedY <= 0
        return intArrayOf(sizes.miniEdgeX(resolvedLeft), resolvedY)
    }

    fun syncHiddenDockState(onLeft: Boolean, dockY: Int) {
        miniDockPosition.onLeft = onLeft
        miniDockPosition.atTop = dockY <= 0
        miniPosition[0] = sizes.miniEdgeX(onLeft)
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
        exitInteractiveStage(sizes.miniWidth, sizes.miniHeight, target[0], target[1])

        val startTx = if (resolvedLeft) -sizes.miniWidth * 0.82f else sizes.miniWidth * 0.82f
        cardContainer.pivotX = sizes.miniWidth / 2f
        cardContainer.pivotY = sizes.miniHeight / 2f
        cardContainer.scaleX = 0.90f
        cardContainer.scaleY = 0.90f
        cardContainer.alpha = 0.35f
        cardContainer.translationX = startTx
        cardContainer.translationY = 0f
        rootView.visibility = View.VISIBLE
        FrameRateController.reconcile(immediate = true)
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
        if (metricsPending) resumeLayout()
    }

    private fun moveToAnchor(ax: Int, ay: Int) {
        if (!normal) return
        cancelSpringAnimations(finalizeMiniLayout = false)
        val curBounds = getScreenBounds()
        val targetW = curBounds.width().coerceAtLeast(2)
        val targetH = curBounds.height().coerceAtLeast(2)
        val clamped = sizes.viewport.clampLaunchAnchor(ax, ay, targetW, targetH)
        sizes.savedNormalX = clamped[0]
        sizes.savedNormalY = clamped[1]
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
            restOffset = 0.75,
            restVelocity = 15.0,
            onUpdate = { sx, sy ->
                if (!inInteractiveStage) return@SpringAnimator
                val left = realScreenWidth / 2f + sx - targetW / 2f
                val top = realScreenHeight / 2f + sy - targetH / 2f
                moveStage(left, top, targetW.toFloat(), targetH.toFloat())
            },
            onEnd = {
                springAnim = null
                if (!isDestroyed && !isClosing && inInteractiveStage) {
                    exitInteractiveStage(targetW, targetH, clamped[0], clamped[1], touchable = true)
                    sizes.savedNormalX = clamped[0]
                    sizes.savedNormalY = clamped[1]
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
        val drag = TopDrag(context, density, sizes.statusBarHeightPx, sizes.navBarHeightPx, sizes.topPillHeightPx)
        var startLpX = 0
        var startLpY = 0
        var doubleTapHandled = false
        var topZone = DragZone.NONE
        val feedback = DragFeedbackMotion(EXPAND_INTERPOLATOR) {
            if (!inInteractiveStage || drag.width <= 0 || drag.height <= 0) return@DragFeedbackMotion
            drag.render(realScreenWidth, realScreenHeight, topExpandFactor, bottomCloseFactor) { x, y, w, h, alpha ->
                moveStage(x, y, w, h, cardAlpha = alpha)
            }
        }
        dragFeedback = feedback

        fun settleTopDrag(withInertia: Boolean = false) {
            if (drag.width <= 0 || drag.height <= 0) return
            if (!inInteractiveStage) {
                val clamped = sizes.viewport.clampDragOffset(
                    (drag.centerX - realScreenWidth / 2f).roundToInt(),
                    (drag.top + drag.height / 2f - realScreenHeight / 2f).roundToInt(),
                    drag.width, drag.height
                )
                sizes.saveNormal(clamped[0], clamped[1])
                return
            }
            val fromLeft = stageVisLeft
            val fromTop = stageVisTop
            val fromW = stageVisW
            val fromH = stageVisH
            val fromAlpha = cardContainer.alpha
            val toW = drag.width.toFloat()
            val toH = drag.height.toFloat()
            val startCx = fromLeft + fromW / 2f - realScreenWidth / 2f
            val startCy = fromTop + fromH / 2f - realScreenHeight / 2f
            val glide = if (withInertia && ValueAnimator.areAnimatorsEnabled()) {
                sizes.viewport.projectDragGlide(
                    startCx, startCy, drag.width, drag.height, drag.vx, drag.vy,
                    blockedTop = drag.overTop > 0f,
                    blockedBottom = drag.overBottom > 0f,
                )
            } else {
                val clamped = sizes.viewport.clampDragOffset(
                    (drag.centerX - realScreenWidth / 2f).roundToInt(),
                    (drag.top + drag.height / 2f - realScreenHeight / 2f).roundToInt(),
                    drag.width, drag.height
                )
                WindowGeometry.DragGlide(clamped[0], clamped[1], 0f, 0f)
            }
            val toLeft = realScreenWidth / 2f + glide.targetX - drag.width / 2f
            val toTop = realScreenHeight / 2f + glide.targetY - drag.height / 2f
            val needsVisualSettle =
                abs(fromW - toW) >= 0.5f || abs(fromH - toH) >= 0.5f || abs(fromAlpha - 1f) >= 0.01f

            fun finishStageExit() {
                if (normal && inInteractiveStage) {
                    exitInteractiveStage(drag.width, drag.height, glide.targetX, glide.targetY, touchable = true)
                    sizes.saveNormal(glide.targetX, glide.targetY, drag.width, drag.height)
                }
            }

            if (!glide.hasVelocity && !needsVisualSettle &&
                abs(fromLeft - toLeft) < 1f && abs(fromTop - toTop) < 1f
            ) {
                finishStageExit()
                return
            }
            stageSettleAnim?.cancel()
            springAnim?.cancel()
            springAnim = null
            if (!glide.hasVelocity) {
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
                    onFinish = ::finishStageExit,
                )
                return
            }

            var curCx = startCx
            var curCy = startCy
            var curW = fromW
            var curH = fromH
            var curAlpha = fromAlpha
            var springDone = false
            var visualDone = !needsVisualSettle

            fun renderFrame() {
                if (!inInteractiveStage) return
                sizes.viewport.cushionDragOffset(
                    curCx, curCy, startCx, startCy, glide.targetX, glide.targetY, drag.width, drag.height
                ) { sx, sy ->
                    moveStage(
                        realScreenWidth / 2f + sx - curW / 2f,
                        realScreenHeight / 2f + sy - curH / 2f,
                        curW,
                        curH,
                        cardAlpha = curAlpha,
                    )
                }
            }

            if (needsVisualSettle) {
                stageSettleAnim = animateWindowSettle(
                    curve = EXPAND_INTERPOLATOR,
                    onFrame = { f ->
                        curW = lerp(fromW, toW, f)
                        curH = lerp(fromH, toH, f)
                        curAlpha = lerp(fromAlpha, 1f, f)
                        renderFrame()
                    },
                    onRelease = { stageSettleAnim = null },
                    onFinish = {
                        curW = toW
                        curH = toH
                        curAlpha = 1f
                        visualDone = true
                        if (springDone) finishStageExit() else renderFrame()
                    },
                )
            }

            springAnim = SpringAnimator(
                stiffness = WindowGeometry.DRAG_INERTIA_STIFFNESS,
                dampingRatio = WindowGeometry.DRAG_INERTIA_DAMPING,
                restOffset = 0.4,
                restVelocity = 6.0,
                onUpdate = { sx, sy ->
                    curCx = sx
                    curCy = sy
                    renderFrame()
                },
                onEnd = {
                    springAnim = null
                    curCx = glide.targetX.toFloat()
                    curCy = glide.targetY.toFloat()
                    springDone = true
                    if (visualDone) finishStageExit() else renderFrame()
                },
            ).also {
                it.start(startCx, glide.targetX.toFloat(), glide.vx, startCy, glide.targetY.toFloat(), glide.vy)
            }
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

        fun cancelTopDrag() {
            controls.hideActionHint()
            feedback.cancel()
            controls.borderView.setAccentOverride(null, false)
            if (inInteractiveStage && drag.active) settleTopDrag(withInertia = false)
            drag.cancel()
            topZone = DragZone.NONE
        }

        val topGestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (normal && !isAnimating && dragFeedback === feedback) {
                    controls.togglePopupMenu(::shouldShowRotateAction)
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

        var trackingTap = false
        fun cancelTap(event: MotionEvent) {
            if (!trackingTap) return
            trackingTap = false
            val cancel = MotionEvent.obtainNoHistory(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                topGestureDetector.onTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }

        controls.topPill.setOnTouchListener { _, event ->
            if (isMiniWindow || isHidden || isExpandingToFullscreen || isClosing) {
                cancelTap(event)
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
                trackingTap = true
            } else if (!drag.active || action == MotionEvent.ACTION_POINTER_DOWN) {
                cancelTap(event)
                return@setOnTouchListener true
            } else if (action == MotionEvent.ACTION_POINTER_UP) {
                cancelTap(event)
                if (drag.pointerLifted(event)) cancelTopDrag()
                return@setOnTouchListener true
            } else if (action != MotionEvent.ACTION_CANCEL && !drag.containsPointer(event)) {
                cancelTap(event)
                cancelTopDrag()
                return@setOnTouchListener true
            }

            if (trackingTap) {
                topGestureDetector.onTouchEvent(event)
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) trackingTap = false
            }
            if (doubleTapHandled || isMiniWindow || isHidden) {
                cancelTap(event)
                drag.cancel()
                topZone = DragZone.NONE
                controls.hideActionHint()
                return@setOnTouchListener true
            }

            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    controls.borderView.setAccentOverride(null, false)
                    normalizeStageVisualState()
                    drag.position(getScreenBounds())
                    feedback.reset()
                    if (displayId > 0) WindowRuntime.onWindowInteracted(displayId)
                    drag.begin(event)
                    startLpX = (drag.centerX - realScreenWidth / 2f).roundToInt()
                    startLpY = (drag.top + drag.height / 2f - realScreenHeight / 2f).roundToInt()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (drag.move(event)) {
                        // A moving pill can keep local coordinates almost stationary.
                        // Cancel the delayed tap as soon as screen-space drag begins.
                        cancelTap(event)
                        controls.hidePopupMenu()
                        cancelOpening()
                        enterInteractiveStage(nonTouchable = false)
                    }
                    if (drag.dragging) {
                        applyTopZone(drag.update(drag.pointerY, realScreenWidth, realScreenHeight, topZone))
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
                                sizes.savedNormalW = drag.width
                                sizes.savedNormalH = drag.height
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
                        DragZone.NONE -> if (inInteractiveStage) settleTopDrag(withInertia = moved)
                    }
                }
                MotionEvent.ACTION_CANCEL -> cancelTopDrag()
            }
            true
        }
    }

    private fun setupCornerHandleTouch(handle: CornerArcHandleView, isLeft: Boolean) {
        val resize = CornerResize(isLeft, density, sizes.statusBarHeightPx, sizes.navBarHeightPx)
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
                sizes.statusBarHeightPx.toFloat(),
                (realScreenHeight - sizes.navBarHeightPx - 4f * density - safeH).coerceAtLeast(sizes.statusBarHeightPx.toFloat())
            )
            val toLpX = (toLeft + safeW / 2f - realScreenWidth / 2f).roundToInt()
            val toLpY = (toTop + safeH / 2f - realScreenHeight / 2f).roundToInt()
            sizes.normalWidth = safeW
            sizes.normalHeight = safeH
            sizes.saveNormal(toLpX, toLpY)
            if (sizes.screenIsPortrait() && !sizes.taskLandscape) {
                WindowRuntime.preferredPortraitWidthPx = sizes.normalWidth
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
            val ratio = sizes.contentAspectRatio()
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

                    normalizeStageVisualState()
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
                    if (!resize.containsPointer(event)) {
                        if (resize.active) finishInterruptedResize(resize.width, resize.top)
                        return@setOnTouchListener true
                    }
                    applyZoneFeedback(resize.update(event, realScreenWidth, realScreenHeight, sizes.contentAspectRatio()))
                    applyStageTransform(resize.left, resize.top, resize.width, resize.height)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (resize.pointerLifted(event)) finishInterruptedResize(resize.width, resize.top)
                }
                MotionEvent.ACTION_UP -> {
                    if (!resize.active) return@setOnTouchListener true
                    if (!resize.containsPointer(event)) {
                        finishInterruptedResize(resize.width, resize.top)
                        return@setOnTouchListener true
                    }
                    resize.finish()

                    val ratio = sizes.contentAspectRatio()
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
                            sizes.savedNormalW = maxEffectiveW
                            sizes.savedNormalH = maxEffectiveH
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

        sizes.savedNormalX = if (preserveNormalX != Int.MIN_VALUE) preserveNormalX else (startCenterX).roundToInt()
        sizes.savedNormalY = if (preserveNormalY != Int.MIN_VALUE) preserveNormalY else (curBounds.exactCenterY() - realScreenHeight / 2f).roundToInt()
        sizes.savedNormalW = if (preserveNormalW > 0) preserveNormalW else curBounds.width().coerceAtLeast(2)
        sizes.savedNormalH = if (preserveNormalH > 0) preserveNormalH else curBounds.height().coerceAtLeast(2)

        val onLeft = dockOnLeft ?: (startCenterX <= 0f)
        val preferredY = if (MiniDrag.flingToEdge(initialVy)) {
            if (initialVy < 0) sizes.miniTopY() else sizes.miniBottomY()
        } else {
            sizes.clampMiniY(startCenterY.roundToInt())
        }
        val target = resolveMiniSlot(onLeft, preferredY)
        miniPosition = target.copyOf()

        isMiniWindow = true
        val motion = MiniTransition(fromW, fromH, sizes.miniWidth, sizes.miniHeight, target)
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
            fromW = sizes.miniWidth * 0.55f
            fromH = sizes.miniHeight * 0.55f
            fromCx = ((realScreenWidth - sizes.miniWidth * 0.45f) / 2f) * if (miniDockPosition.onLeft) -1f else 1f
            fromCy = if (inInteractiveStage) (liveFromTop + liveFromH / 2f - realScreenHeight / 2f) else windowLayoutParams.y.toFloat()
        } else {
            fromW = liveFromW
            fromH = liveFromH
            fromCx = liveFromLeft + liveFromW / 2f - realScreenWidth / 2f
            fromCy = liveFromTop + liveFromH / 2f - realScreenHeight / 2f
        }

        val endW = (sizes.savedNormalW.takeIf { it > 0 } ?: sizes.normalWidth).coerceAtLeast(2)
        val endH = (sizes.savedNormalH.takeIf { it > 0 } ?: sizes.normalHeight).coerceAtLeast(2)
        val targetPos = if (overrideAnchorX >= 0 && overrideAnchorY >= 0) {
            sizes.viewport.clampLaunchAnchor(overrideAnchorX, overrideAnchorY, endW, endH)
        } else {
            val savedCenterX = (realScreenWidth / 2f + sizes.savedNormalX).roundToInt()
            val savedCenterY = (realScreenHeight / 2f + sizes.savedNormalY).roundToInt()
            sizes.viewport.clampLaunchAnchor(savedCenterX, savedCenterY, endW, endH)
        }

        isMiniWindow = false
        WindowRuntime.onWindowInteracted(displayId, restoring = true)
        updatePresentation()
        sizes.normalWidth = endW
        sizes.normalHeight = endH
        sizes.savedNormalX = targetPos[0]
        sizes.savedNormalY = targetPos[1]

        applyControlMode(endW)
        controls.setHandleAlpha(0f)
        attachNormalTouchHandlers()
        fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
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

        windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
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
            exitInteractiveStage(if (shrinking) sizes.miniWidth else endW,
                if (shrinking) sizes.miniHeight else endH, target[0], target[1])
            if (shrinking) {
                updatePresentation()
                FrameRateController.reconcile()
            }
            textureView.invalidate()
        }
    }

    private val miniTouchListener = object : View.OnTouchListener {
        private val drag = MiniDrag(context)

        private fun cancelMiniDrag() {
            // The down event may have interrupted a previous docking spring.
            if (drag.active && inInteractiveStage) {
                val dest = resolveMiniSlot(drag.offsetX <= 0, sizes.clampMiniY(drag.offsetY))
                exitInteractiveStage(sizes.miniWidth, sizes.miniHeight, dest[0], dest[1], touchable = true)
                miniPosition = dest
            }
            drag.cancel()
        }

        override fun onTouch(v: View?, event: MotionEvent): Boolean {
            if (isDestroyed || isClosing || isHidden) return true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringAnimations()
                    cancelCardAnimations()
                    cardContainer.alpha = 1f
                    WindowRuntime.onWindowInteracted(displayId)
                    drag.begin(event, getScreenBounds(), sizes.viewport)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!drag.containsPointer(event)) {
                        cancelMiniDrag()
                        return true
                    }
                    if (drag.move(event)) enterInteractiveStage(nonTouchable = false)
                    if (drag.dragging) {
                        if (drag.updatePosition(sizes)) {
                            runCatching { rootView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                        }
                        moveStage(
                            drag.left, drag.top, sizes.miniWidth.toFloat(), sizes.miniHeight.toFloat(),
                            cardAlpha = if (drag.tucked) 0.72f else 1f
                        )
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (drag.pointerLifted(event)) cancelMiniDrag()
                }
                MotionEvent.ACTION_UP -> {
                    if (!drag.containsPointer(event)) {
                        cancelMiniDrag()
                        return true
                    }
                    val moved = drag.finish(event)
                    cancelCardAnimations()

                    if (!moved) {
                        cardContainer.alpha = 1f
                        restoreToNormalView()
                        return true
                    }

                    val vx = drag.vx
                    val vy = drag.vy
                    val targetY = if (MiniDrag.flingToEdge(vy)) {
                        if (vy < 0) sizes.miniTopY() else sizes.miniBottomY()
                    } else sizes.clampMiniY(drag.offsetY)
                    if (drag.shouldHide(sizes)) {
                        collapseToHidden(onLeft = drag.offsetX <= 0, targetY = targetY)
                    } else {
                        val dest = resolveMiniSlot(drag.dockLeft(drag.offsetX), targetY)
                        val targetX = dest[0]
                        val resolvedY = dest[1]
                        val startCx = drag.offsetX.toFloat()
                        val startCy = drag.offsetY.toFloat()
                        val startAlpha = cardContainer.alpha
                        springAnim = SpringAnimator(
                            restOffset = 0.75,
                            restVelocity = 15.0,
                            onUpdate = { sx, sy ->
                                if (!inInteractiveStage) return@SpringAnimator
                                val left = realScreenWidth / 2f + sx - sizes.miniWidth / 2f
                                val top = realScreenHeight / 2f + sy - sizes.miniHeight / 2f
                                moveStage(
                                    left, top,
                                    sizes.miniWidth.toFloat(), sizes.miniHeight.toFloat(),
                                    cardAlpha = 1f
                                )
                            },
                            onEnd = {
                                springAnim = null
                                if (!isDestroyed && !isClosing && isMiniWindow && !isHidden && inInteractiveStage) {
                                    exitInteractiveStage(sizes.miniWidth, sizes.miniHeight, targetX, resolvedY, touchable = true)
                                    miniPosition = dest
                                }
                            }
                        ).also {
                            if (startAlpha != 1f) cardContainer.alpha = 1f
                            it.start(startCx, targetX.toFloat(), vx, startCy, resolvedY.toFloat(), vy)
                        }
                    }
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
            miniPosition = intArrayOf(sizes.miniEdgeX(onLeft), targetY)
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
        FrameRateController.reconcile()
        exitInteractiveStage(sizes.miniWidth, sizes.miniHeight,
            miniPosition[0], miniPosition[1], touchable = false)
    }

    // Orientation rotation

    private fun shouldShowRotateAction(): Boolean {
        if (WindowRuntime.options.alwaysShowRotate) return true
        val activeTask = WindowRuntime.getTopTaskIdOnDisplay(displayId).takeIf { it > 0 } ?: taskId
        if (activeTask <= 0) return true
        return !SystemTaskController.isTaskFixedOrientation(activeTask)
    }

    private fun toggleVirtualDisplayRotation() {
        sizes.taskLandscape = !sizes.taskLandscape
        onFreeFormRotationChanged()
    }

    fun setVirtualDisplayRotation(rotation: Int) {
        if (!active || isExpandingToFullscreen) return
        val target = when (rotation) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> true
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT -> false
            else -> return
        }
        if (target != sizes.taskLandscape) {
            sizes.taskLandscape = target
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
        val wide = sizes.taskLandscape
        if (wide == (sizes.displayWidth > sizes.displayHeight)) return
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
                wide != sizes.taskLandscape
            ) {
                frame?.recycle()
                return@capture
            }
            applyRotation(from, frame, animate = true)
        }
    }

    private fun applyRotation(from: Rect, frame: Bitmap?, animate: Boolean) {
        sizes.swapDisplayAxes()
        centeredPreview = false
        fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
            ?: textureView.surfaceTexture?.setDefaultBufferSize(sizes.displayWidth, sizes.displayHeight)
        session.resize(sizes.displayWidth, sizes.displayHeight, sizes.displayDpi)
        sizes.initMiniSize(config)
        sizes.computeInitialNormalSize(config)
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
        enterInteractiveStage(nonTouchable = isMiniWindow || isHidden)
        val w = if (isMiniWindow) sizes.miniWidth else sizes.normalWidth
        val h = if (isMiniWindow) sizes.miniHeight else sizes.normalHeight
        val left = (realScreenWidth - w) / 2 + target[0]
        val top = (realScreenHeight - h) / 2 + target[1]
        val to = Rect(left, top, left + w, top + h)
        val turn = WindowRotationTransition(
            cardContainer, textureView, if (frame == null) null else snapshotBridgeView,
            from, to, sizes.cornerFraction, ::updateTurningBounds,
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
            sizes.viewport.clampDragOffset(sizes.savedNormalX, sizes.savedNormalY, sizes.normalWidth, sizes.normalHeight)
        } else sizes.viewport.clampLaunchAnchor(cx, cy, sizes.normalWidth, sizes.normalHeight)
        sizes.saveNormal(normal[0], normal[1])
        if (!isMiniWindow && !isHidden) return normal
        val loc = sizes.normalizeMiniLocation(getMiniLocation())
        val target = if (isHidden) loc else resolveMiniSlot(miniDockPosition.onLeft, loc[1])
        miniPosition = target.copyOf()
        return target
    }

    private fun placeAfterTurn(target: IntArray) {
        val mini = isMiniWindow || isHidden
        windowLayoutParams.width = if (mini) sizes.miniWidth else sizes.normalWidth
        windowLayoutParams.height = if (mini) sizes.miniHeight else sizes.normalHeight
        windowLayoutParams.x = target[0]
        windowLayoutParams.y = target[1]
        if (!mini) controls.updateTopPillWidth(sizes.normalWidth)
        cardContainer.resetPivot()
        updateChromeStyle()
        if (!isPreparedForHandoff && turningSwipeHome == null && !inInteractiveStage) {
            windowLayoutParams.flags = if (isHidden) {
                windowLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
        }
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
            sizes.refreshDisplayMetricsCache()
            sizes.initMiniSize(config)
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
        sizes.refreshDisplayMetricsCache()
        sizes.initMiniSize(config)
        sizes.computeInitialNormalSize(config)
        val cx = (previous.exactCenterX() * realScreenWidth / oldW).roundToInt()
        val cy = (previous.exactCenterY() * realScreenHeight / oldH).roundToInt()
        placeAfterTurn(positionAfterTurn(cx, cy))
    }

    private fun resumeRequestedTurn() {
        if ((sizes.displayWidth > sizes.displayHeight) != sizes.taskLandscape) {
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
            initialLandscape == true && it.width() < it.height() && (wasTurning || !sizes.screenIsPortrait())
        }
        val turning = turningSwipeHome != null
        windowLayoutParams.apply {
            width = if (turning) WindowManager.LayoutParams.MATCH_PARENT else sizes.normalWidth
            height = if (turning) WindowManager.LayoutParams.MATCH_PARENT else sizes.normalHeight
            x = if (turning) 0 else sizes.savedNormalX
            y = if (turning) 0 else sizes.savedNormalY
        }
        if (turning) {
            if (!sizes.screenIsPortrait()) sizes.lastLandscapeRotation = sizes.screenRotation
            cardContainer.layoutParams = FrameLayout.LayoutParams(sizes.normalWidth, sizes.normalHeight, Gravity.CENTER)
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
            sizes.lastLandscapeRotation == Surface.ROTATION_270) { x, y, angle ->
            cardContainer.rotation = angle
            cardContainer.translationX = x - width * .5f
            cardContainer.translationY = y - height * .5f
        }
    }

    // A task moves back to the primary display once. Transition completion and
    // cancellation share the same release path, including orientation changes.
    private var expansion: FullscreenTransition? = null

    private fun startSurfaceControlledExpand() {
        sizes.refreshDisplayMetricsCache()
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
            task, sizes.screenIsPortrait() && width > height, sizes.lastLandscapeRotation == Surface.ROTATION_270,
        )
        val turn = target.quarterTurn
        val fullWidth = if (turn == 0) realScreenWidth else realScreenHeight
        val fullHeight = if (turn == 0) realScreenHeight else realScreenWidth
        val primaryDpi = context.resources.displayMetrics.densityDpi
        val topInset = target.statusInset(sizes.screenRotation, sizes.statusBarHeightPx).coerceIn(0, fullHeight - 1)
        val path = FullscreenGeometry(bounds.left, bounds.top, bounds.width(), bounds.height(),
            fullWidth, fullHeight - topInset, sizes.radius(bounds.width(), bounds.height()), 0f,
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
                        snapshotBridgeView.aspectRatio = sizes.contentAspectRatio()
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
        if (topInset > 0 || sizes.displayWidth != fullWidth || sizes.displayHeight != fullHeight || sizes.displayDpi != primaryDpi) {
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

    private var forwardingTouch = false

    private fun forwardMotionEvent(event: MotionEvent) {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            forwardingTouch = false
            snapshotBridgeView.finishPan()
        } else if (!forwardingTouch) return
        forwardingTouch = false
        if (!normal || displayId <= 0 || !textureView.isAvailable) return
        val width = textureView.width
        val height = textureView.height
        if (width == 0 || height == 0) return
        val copy = MotionEvent.obtain(event)
        try {
            touchMatrix.setScale(sizes.displayWidth.toFloat() / width, sizes.displayHeight.toFloat() / height)
            copy.transform(touchMatrix)
            forwardingTouch = AndroidHostServices.sendToWindow(copy, displayId) &&
                action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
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
        mainHandler.removeCallbacks(applyMetrics)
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
        // addView registers the root before its first traversal. The final drop can
        // change prewarm bounds and touch flags in that interval.
        if (!isDestroyed && rootRegistered && view === rootView) {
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
        if (landscapeSwipe && isPreparedForHandoff && !sizes.screenIsPortrait()) {
            previewStatusTop = SystemTaskController.fullscreenTarget(taskId, false, false, entering = true)
                .statusInset(sizes.screenRotation, sizes.statusBarHeightPx)
        }
        val w = if (startHiddenForHandoff) sizes.normalWidth else windowLayoutParams.width
        val h = if (startHiddenForHandoff) sizes.normalHeight else windowLayoutParams.height
        val anchor = WindowGeometry.swipeAnchor(realScreenWidth, realScreenHeight, w, h, sizes.statusBarHeightPx)
        snapshotBridgeView.aspectRatio = w.toFloat() / h.coerceAtLeast(1)
        val start = WindowGeometry.swipeAnchorX(landscapeSwipe, rootView.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        snapshotBridgeView.setSnapshot(bitmap, recycleOnClear = bitmap.config != Bitmap.Config.HARDWARE,
            anchorY = anchor, anchorX = start)
        firstFrame.previewReady()
    }

    fun updatePreparedBounds(bounds: Rect?) {
        if (!active || !isPreparedForHandoff || !::rootView.isInitialized) return
        if (bounds != null && !bounds.isEmpty) {
            val mapped = sizes.swipeBounds(bounds)
            val ew = (mapped.width() / 2) * 2
            val eh = (mapped.height() / 2) * 2
            val lx = (mapped.centerX() - realScreenWidth / 2f).roundToInt()
            val ly = (mapped.centerY() - realScreenHeight / 2f).roundToInt()
            if (abs(sizes.normalWidth - ew) > 1 || abs(sizes.normalHeight - eh) > 1 ||
                abs(sizes.savedNormalX - lx) > 1 || abs(sizes.savedNormalY - ly) > 1 ||
                (turningSwipeHome != null && turningSwipeHome != bounds)
            ) {
                sizes.normalWidth = ew.coerceAtLeast(2)
                sizes.normalHeight = eh.coerceAtLeast(2)
                sizes.saveNormal(lx, ly)
                layoutSwipePreview(bounds)
                controls.updateTopPillWidth(sizes.normalWidth)
                updateChromeStyle()
                safeUpdateLayout(rootView, windowLayoutParams)
            }
        }
    }

    val hasSubmittedPreview: Boolean
        get() = ::firstFrame.isInitialized && firstFrame.previewSubmitted

    fun revealPreparedOverlay(onSubmitted: (() -> Unit)? = null) {
        if (!active || !isPreparedForHandoff) return
        firstFrame.requestPreview(onSubmitted)
        if (landscapeSwipe) {
            // Begin matching the compact layout as soon as the launcher
            // reveals the preview. Commit may follow several frames later.
            snapshotBridgeView.settleLandscape(previewStatusTop, sizes.displayHeight, releaseOnEnd = false)
        }
    }

    fun commitPreparedSwipeWindow() {
        if (!active || !isPreparedForHandoff) return
        revealPreparedOverlay()
        isPreparedForHandoff = false
        isFocusedWindow = true
        if (turningSwipeHome == null && (windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
            windowLayoutParams.flags = windowLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            safeUpdateLayout(rootView, windowLayoutParams)
        }
        if (!landscapeSwipe && snapshotBridgeView.hasCenteredArtwork) {
            centeredPreview = true
            snapshotBridgeView.panToCenter(releaseOnEnd = false)
        }
        dispatchInitialTaskLaunch()
    }

    private fun dispatchInitialTaskLaunch() {
        if (!active || isPreparedForHandoff || !session.attached || !textureView.isAttachedToWindow) return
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
            if (initialDelay > 0L) mainHandler.postDelayed(moveAction, initialDelay) else moveAction()
        } else if (componentName != null && userId >= 0) {
            WindowRuntime.startComponent(this)
        }
    }

    fun verifyTaskMove() {
        if (pendingTaskMoveRetryRunnable != null || !active || isExpandingToFullscreen) return
        pendingTaskMoveRetryRunnable = Runnable {
            pendingTaskMoveRetryRunnable = null
            if (!active || isExpandingToFullscreen || WindowRuntime.getWindow(displayId) !== this ||
                WindowRuntime.hasPendingMove(taskId) || WindowRuntime.recoverTask(this)
            ) return@Runnable
            WindowRuntime.moveTaskToDisplay(taskId, displayId, retry = true)
        }.also { mainHandler.postDelayed(it, 600L) }
    }

    private fun ensureVirtualDisplayAttached(surface: SurfaceTexture) {
        if (!active || session.connecting || session.attached) return
        runCatching {
            fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
                ?: surface.setDefaultBufferSize(sizes.displayWidth, sizes.displayHeight)
            session.connectAsync(surface, sizes.displayWidth, sizes.displayHeight, sizes.displayDpi) { result ->
                if (!active || surface.isReleased || surface !== fixedSurfaceTexture) {
                    session.release(prewarmOnly = true)
                    if (active) realDestroy()
                    return@connectAsync
                }
                runCatching {
                    displayId = result.getOrElse {
                        // Some framework variants require a Looper for display creation.
                        HostLog.w("Retrying virtual display on the host looper", it)
                        session.connect(surface, sizes.displayWidth, sizes.displayHeight, sizes.displayDpi)
                    }
                    // Configuration may have changed while the display was being created.
                    session.resize(sizes.displayWidth, sizes.displayHeight, sizes.displayDpi)
                    if (landscapeSwipe && !sizes.screenIsPortrait()) session.alignLandscapeCutout()
                    dispatchInitialTaskLaunch()
                }.onFailure(::displayCreationFailed)
            }
        }.onFailure(::displayCreationFailed)
    }

    private fun displayCreationFailed(error: Throwable) {
        HostLog.e("MiniWindow could not create its display", error)
        realDestroy()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        // Restore native VirtualDisplay buffer size immediately because TextureView.onSizeChanged
        // automatically overwrites SurfaceTexture default buffer size with the View dimensions.
        fixedSurfaceTexture?.applyFixedSize(sizes.displayWidth, sizes.displayHeight)
            ?: if (sizes.displayWidth > 0 && sizes.displayHeight > 0) {
                surface.setDefaultBufferSize(sizes.displayWidth, sizes.displayHeight)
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
