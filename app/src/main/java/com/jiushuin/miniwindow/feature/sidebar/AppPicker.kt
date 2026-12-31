package com.jiushuin.miniwindow.feature.sidebar

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blur.compose.BlurBackdropSourceView
import blur.compose.BlurEdgePresets
import blur.compose.BlurGlassEdgeView
import blur.compose.BlurOverlayMotion
import blur.compose.BlurWindowBackdropController
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.AppSelectionRepository
import com.jiushuin.miniwindow.data.PrefKeys
import com.jiushuin.miniwindow.ipc.WindowClient
import com.jiushuin.miniwindow.ipc.WindowOpenRequest
import com.jiushuin.miniwindow.platform.physicalEdge
import com.jiushuin.miniwindow.platform.systemDimenPx
import com.jiushuin.miniwindow.ui.MainActivity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

internal interface PickerSurface {
    val bounds: Rect
    val supportsBlurBehind: Boolean get() = false
    val animatesDismiss: Boolean get() = false
    fun attach(root: View, quick: Boolean)
    fun updateBlurBehind(root: View, radiusPx: Int) {}
    fun detach(root: View)
}

private class OverlayPickerSurface(
    private val context: Context,
    private val windows: WindowManager,
) : PickerSurface {
    private var activeRoot: View? = null
    private var activeParams: WindowManager.LayoutParams? = null
    private var activeBlurEnabled = false

    override val bounds get() = windows.currentWindowMetrics.bounds
    override val supportsBlurBehind: Boolean
        get() = isLiveBlurEnabled() &&
            BlurWindowBackdropController.isCrossWindowBlurAvailable(context, windows)
    override val animatesDismiss: Boolean = true

    private fun isLiveBlurEnabled(): Boolean =
        context.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PrefKeys.LIVE_BLUR, true)

    override fun attach(root: View, quick: Boolean) {
        val blurBehind = !quick && supportsBlurBehind
        var flags = if (quick) {
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        } else {
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        }
        if (blurBehind) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        val params = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            if (blurBehind) {
                blurBehindRadius = 0
            }
        }
        windows.addView(root, params)
        activeRoot = root
        activeParams = params
        activeBlurEnabled = blurBehind
    }

    override fun updateBlurBehind(root: View, radiusPx: Int) {
        val params = activeParams ?: return
        if (!activeBlurEnabled || activeRoot !== root) return
        if (!root.isAttachedToWindow) return
        val clamped = radiusPx.coerceAtLeast(0)
        if (params.blurBehindRadius == clamped) return
        params.blurBehindRadius = clamped
        runCatching { windows.updateViewLayout(root, params) }
    }

    override fun detach(root: View) {
        if (activeRoot === root) {
            activeRoot = null
            activeParams = null
            activeBlurEnabled = false
        }
        windows.removeViewImmediate(root)
    }
}

/** Each invocation owns one overlay and all of its outstanding requests. */
internal class AppPicker(
    private val context: Context,
    private val surface: PickerSurface,
    private val onDismiss: () -> Unit
) {
    constructor(context: Context, windows: WindowManager, onDismiss: () -> Unit) :
        this(context, OverlayPickerSurface(context, windows), onDismiss)

    private val scope = MainScope()
    private val onQueryFailure = CoroutineExceptionHandler { failed, error ->
        android.util.Log.w("MiniWindow", "Picker query failed", error)
        if (failed[Job] === query) dismiss()
    }
    private val inflater = LayoutInflater.from(context)
    private val catalog = AppCatalog(context)
    private val icons = AppIcons(context.resources.getDimensionPixelSize(R.dimen.picker_icon_size))
    private val palette get() = SidebarPalette.resolve(context)
    private var panel: View? = null
    private var list: RecyclerView? = null
    private var gridCleanup: (() -> Unit)? = null
    private var query: Job? = null
    private var backdropController: BlurWindowBackdropController? = null
    private var isQuickPanel: Boolean = false
    private var disposed = false
    private val closing get() = disposed || backdropController?.isDismissing == true
    private val back = OnBackInvokedCallback { dismiss() }
    private var dispatcher: OnBackInvokedDispatcher? = null

    fun open(right: Boolean, anchorOffsetY: Int = 0) {
        if (disposed || panel != null) return
        val colors = palette
        val density = context.resources.displayMetrics.density
        val bounds = surface.bounds
        val statusBarH = context.systemDimenPx("status_bar_height", 32f)
        val navBarH = context.systemDimenPx("navigation_bar_height", 24f)
        val safeHeight = (bounds.height() - statusBarH - navBarH - (32f * density).roundToInt())
            .coerceAtLeast((200f * density).roundToInt())
        val maxDockHeight = min((460f * density).roundToInt(), safeHeight)

        val root = FrameLayout(context)

        val dockWidth = context.resources.getDimensionPixelSize(R.dimen.picker_cell_width)
        val cardRadius = 24f * density
        val hairline = (0.85f * density).roundToInt().coerceAtLeast(1)

        val card = FrameLayout(context).apply {
            background = roundedBackground(colors.cardTranslucent, cardRadius, hairline, colors.controlBorder)
            elevation = 10f * density
            isClickable = true
            isFocusable = false
            applyRoundedOutline(this, cardRadius)
        }

        val items = object : RecyclerView(context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val maxH = min(MeasureSpec.getSize(heightSpec), maxDockHeight)
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }.apply {
            id = R.id.picker_quick_list
            clipToPadding = false
            val vPad = (8f * density).roundToInt()
            setPadding(0, vPad, 0, vPad)
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((16f * density).roundToInt())
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutManager = LinearLayoutManager(context)
        }

        card.addView(items, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val edge = physicalEdge(right)
        val edgeMargin = (10f * density).roundToInt()
        val halfSafeLimit = ((safeHeight - (220f * density).roundToInt()) / 2).coerceAtLeast(0)
        val clampedOffset = anchorOffsetY.coerceIn(-halfSafeLimit, halfSafeLimit)
        val cardLp = FrameLayout.LayoutParams(dockWidth, ViewGroup.LayoutParams.WRAP_CONTENT, edge or Gravity.CENTER_VERTICAL).apply {
            marginStart = edgeMargin
            marginEnd = edgeMargin
            topMargin = statusBarH + (16f * density).roundToInt() + clampedOffset.coerceAtLeast(0)
            bottomMargin = navBarH + (16f * density).roundToInt() + (-clampedOffset).coerceAtLeast(0)
        }
        root.addView(card, cardLp)

        val adapter = QuickDockAdapter(colors)
        items.adapter = adapter

        val slideOffset = (if (right) 20f else -20f) * density
        card.alpha = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.translationX = slideOffset
        if (!show(root, items, quick = true)) return
        isQuickPanel = true
        val controller = BlurWindowBackdropController(
            scrimView = root,
            scrimColor = colors.scrimQuick,
            maxBlurRadiusPx = 0,
            onBlurRadiusChanged = {},
            onProgress = { p ->
                card.alpha = (p / 0.75f).coerceIn(0f, 1f)
                val scale = 0.92f + 0.08f * p
                card.scaleX = scale
                card.scaleY = scale
                card.translationX = (1f - p) * slideOffset
            }
        )
        backdropController = controller
        controller.animateEnter(BlurOverlayMotion.QUICK_ENTER_DURATION_MS)

        query = scope.launch(onQueryFailure) {
            val favorites = AppSelectionRepository(context).favorites()
            val targets = catalog.favorites(favorites).map { it.second }
            if (panel === root) adapter.insert(targets)
        }
    }

    private fun showAll() {
        if (closing || !isQuickPanel) return
        clearPanel()
        val colors = palette
        val density = context.resources.displayMetrics.density
        val bounds = surface.bounds
        val wide = bounds.width() > bounds.height()
        val statusBarH = context.systemDimenPx("status_bar_height", 32f)
        val navBarH = context.systemDimenPx("navigation_bar_height", 24f)
        val cardRadius = 28f * density
        val hairline = (0.75f * density).roundToInt().coerceAtLeast(1)
        val focusStroke = (1.25f * density).roundToInt().coerceAtLeast(hairline + 1)
        val blurBehind = surface.supportsBlurBehind
        val cardFill = if (blurBehind) colors.sheetSurface else colors.card
        val scrimTarget = if (blurBehind) {
            SidebarPalette.withAlpha(colors.scrimSheet, if (colors.isDark) 0.44f else 0.36f)
        } else {
            colors.scrimSheet
        }

        val maxBlurPx = if (blurBehind) {
            (BlurOverlayMotion.DEFAULT_BLUR_BEHIND_DP * density).roundToInt()
        } else {
            0
        }
        val root = FrameLayout(context)

        val content = inflater.inflate(R.layout.view_picker_grid, root, false).apply {
            isClickable = true
            isFocusable = false
            background = frostedSheetBackground(
                fillColor = cardFill,
                topSheenColor = colors.sheetSheen,
                radiusPx = cardRadius,
                strokeWidthPx = hairline,
                strokeColor = colors.sheetRim,
                isDark = colors.isDark,
            )
            elevation = 22f * density
            outlineAmbientShadowColor = colors.shadowSpot
            outlineSpotShadowColor = colors.shadowSpot
            applyRoundedOutline(this, cardRadius)
        }

        val width = if (wide) {
            min((600f * density).roundToInt(), ((bounds.width() - (56f * density).roundToInt()) * 0.68f).roundToInt())
        } else {
            min((384f * density).roundToInt(), bounds.width() - (28f * density).roundToInt())
        }.coerceAtLeast((260f * density).roundToInt())

        val height = if (wide) {
            (bounds.height() - statusBarH - navBarH - (24f * density).roundToInt())
        } else {
            min((650f * density).roundToInt(), ((bounds.height() - statusBarH - navBarH) * 0.80f).roundToInt())
        }.coerceAtLeast((280f * density).roundToInt())

        val cardLp = FrameLayout.LayoutParams(width, height, Gravity.CENTER).apply {
            topMargin = statusBarH / 2
            bottomMargin = navBarH / 2
        }
        root.addView(content, cardLp)

        // Theme header, badge, close button, search box, edge fades, empty state, spinner & index bar
        val titleView = content.findViewById<TextView>(R.id.picker_title)
        titleView.setTextColor(colors.textPrimary)

        val countBadge = content.findViewById<TextView>(R.id.picker_count_badge).apply {
            setTextColor(colors.onAccentContainer)
            background = roundedBackground(colors.accentContainer, 999f * density)
        }

        content.findViewById<ImageButton>(R.id.picker_close_btn).apply {
            val bg = roundedBackground(colors.control, 18f * density, hairline, colors.controlBorder)
            background = bg
            setColorFilter(colors.textSecondary)
            attachPressScale(this, pressedScale = 0.90f, pressOverlay = bg, normalColor = colors.control, pressedColor = colors.controlBorder)
            setOnClickListener { dismiss() }
        }

        val searchFill = SidebarPalette.withAlpha(colors.control, if (colors.isDark) 0.78f else 0.80f)
        val searchBg = roundedBackground(searchFill, 23f * density, hairline, colors.controlBorder)
        content.findViewById<View>(R.id.picker_search_box).background = searchBg
        val searchIcon = content.findViewById<ImageView>(R.id.picker_search_icon).apply {
            setColorFilter(colors.textSecondary)
        }
        val accentFocusColor = SidebarPalette.withAlpha(colors.accent, 0.72f)
        val searchInput = content.findViewById<EditText>(R.id.picker_search_input).apply {
            setTextColor(colors.textPrimary)
            setHintTextColor(SidebarPalette.withAlpha(colors.textSecondary, 0.72f))
            setOnFocusChangeListener { _, hasFocus ->
                searchBg.setStroke(
                    if (hasFocus) focusStroke else hairline,
                    if (hasFocus) accentFocusColor else colors.controlBorder,
                )
                searchIcon.setColorFilter(if (hasFocus) colors.accent else colors.textSecondary)
            }
        }
        val searchClear = content.findViewById<ImageButton>(R.id.picker_search_clear).apply {
            val clearFill = SidebarPalette.withAlpha(colors.controlBorder, 0.55f)
            val bg = roundedBackground(clearFill, 14f * density)
            background = bg
            setColorFilter(colors.textSecondary)
            attachPressScale(this, pressedScale = 0.88f, pressOverlay = bg, normalColor = clearFill, pressedColor = colors.pressOverlay)
            setOnClickListener { searchInput.text?.clear() }
        }

        val liveBlur = context.getSharedPreferences(PrefKeys.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PrefKeys.LIVE_BLUR, true)
        val blurSource = content.findViewById<BlurBackdropSourceView>(R.id.picker_blur_source)
        val blurTop = content.findViewById<BlurGlassEdgeView>(R.id.picker_blur_top).apply {
            bind(
                source = blurSource,
                top = true,
                baseColor = cardFill,
                isDark = colors.isDark,
                spec = BlurEdgePresets.OverlayTop,
                liveBlur = liveBlur
            )
        }
        val blurBottom = content.findViewById<BlurGlassEdgeView>(R.id.picker_blur_bottom).apply {
            bind(
                source = blurSource,
                top = false,
                baseColor = cardFill,
                isDark = colors.isDark,
                spec = BlurEdgePresets.ListEdge,
                liveBlur = liveBlur
            )
            applyListEdgeHeight()
        }
        val topChrome = content.findViewById<View>(R.id.picker_top_chrome)

        val loadingView = content.findViewById<ProgressBar>(R.id.picker_loading).apply {
            indeterminateTintList = ColorStateList.valueOf(colors.accent)
        }
        val emptyState = content.findViewById<View>(R.id.picker_empty_state)
        content.findViewById<View>(R.id.picker_empty_icon_wrap).background =
            roundedBackground(colors.control, 24f * density)
        content.findViewById<ImageView>(R.id.picker_empty_icon)
            .setColorFilter(SidebarPalette.withAlpha(colors.textSecondary, 0.75f))
        content.findViewById<TextView>(R.id.picker_empty).setTextColor(colors.textSecondary)


        val items = content.findViewById<RecyclerView>(R.id.picker_grid)
        val fadeThreshold = (18f * density).coerceAtLeast(1f)
        var bottomRevealed = false
        fun updateEdgeBlur(animateBottom: Boolean = false) {
            val offset = items.computeVerticalScrollOffset()
            val topProgress = if (!items.canScrollVertically(-1)) {
                0f
            } else {
                (offset / fadeThreshold).coerceIn(0f, 1f)
            }
            val bottomProgress = if (!items.canScrollVertically(1)) {
                0f
            } else {
                val remaining = items.computeVerticalScrollRange() - items.computeVerticalScrollExtent() - offset
                (remaining / fadeThreshold).coerceIn(0f, 1f)
            }
            blurTop.setProgress(topProgress)
            if (animateBottom && !bottomRevealed && bottomProgress > 0f) {
                bottomRevealed = true
                blurBottom.animateProgress(bottomProgress, 160L)
            } else {
                if (bottomProgress > 0f) bottomRevealed = true
                blurBottom.setProgress(bottomProgress)
            }
            blurSource.invalidateBackdrop()
        }

        val cardWidthDp = width / density
        val spanCount = when {
            wide -> 5
            cardWidthDp >= 320f -> 4
            else -> 3
        }
        val grid = GridLayoutManager(context, spanCount)
        items.layoutManager = grid
        val alphabet = AppAlphabetIndex(content, colors, items, grid) { updateEdgeBlur() }
        gridCleanup = {
            alphabet.unbind()
            blurTop.unbind()
            blurBottom.unbind()
        }

        topChrome.addOnLayoutChangeListener { _, _, topPx, _, bottomPx, _, _, _, _ ->
            val chromeH = bottomPx - topPx
            if (chromeH <= 0) return@addOnLayoutChangeListener
            val targetTopPad = chromeH + (6f * density).roundToInt()
            if (items.paddingTop != targetTopPad) {
                items.setPaddingRelative(items.paddingStart, targetTopPad, items.paddingEnd, items.paddingBottom)
            }
            blurTop.syncWithHeaderHeight(chromeH)
            alphabet.alignTop(targetTopPad)
        }


        content.alpha = 0f
        content.scaleX = 0.94f
        content.scaleY = 0.94f
        content.translationY = 14f * density
        if (!show(root, items, quick = false)) return
        isQuickPanel = false
        val controller = BlurWindowBackdropController(
            scrimView = root,
            scrimColor = scrimTarget,
            maxBlurRadiusPx = maxBlurPx,
            onBlurRadiusChanged = { radiusPx -> surface.updateBlurBehind(root, radiusPx) },
            onProgress = { p ->
                content.alpha = (p / 0.78f).coerceIn(0f, 1f)
                val scale = 0.94f + 0.06f * p
                content.scaleX = scale
                content.scaleY = scale
                content.translationY = (1f - p) * 14f * density
            }
        )
        backdropController = controller
        controller.animateEnter(BlurOverlayMotion.ENTER_DURATION_MS)

        query = scope.launch(onQueryFailure) {
            val entries = catalog.all()
            val index = withContext(Dispatchers.Default) { LetterIndex(entries) { it.label } }
            if (panel !== root) return@launch
            loadingView.visibility = View.GONE
            countBadge.alpha = 0f
            countBadge.visibility = View.VISIBLE
            countBadge.animate()
                .alpha(1f)
                .setDuration(160L)
                .setInterpolator(SidebarPalette.EASE_EXPRESSIVE)
                .start()

            val adapter = GridAdapter(colors, index.rows)
            items.itemAnimator = null
            items.alpha = 0f
            items.adapter = adapter
            items.animate()
                .alpha(1f)
                .setDuration(150L)
                .setInterpolator(SidebarPalette.EASE_EXPRESSIVE)
                .start()

            alphabet.bind(index)

            var previous: String? = null
            fun filter(text: CharSequence?) {
                val raw = text?.toString()?.trim().orEmpty()
                if (raw.equals(previous, ignoreCase = true)) return
                previous = raw
                searchClear.visibility = if (raw.isEmpty()) View.GONE else View.VISIBLE
                alphabet.setFiltering(raw.isNotEmpty())
                val filtered = if (raw.isEmpty()) index.rows else index.rows.filter {
                    it.label.contains(raw, ignoreCase = true) || it.packageName.contains(raw, ignoreCase = true)
                }
                adapter.replace(filtered)
                countBadge.text = context.getString(R.string.picker_app_count, filtered.size)
                emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                items.post {
                    if (panel !== root) return@post
                    updateEdgeBlur(animateBottom = !bottomRevealed)
                    alphabet.syncActiveLetter()
                }
            }

            // The field is already editable while LauncherApps and the ICU index load.
            filter(searchInput.text)
            searchInput.doAfterTextChanged { filter(it) }
        }
    }

    private fun show(root: View, items: RecyclerView, quick: Boolean): Boolean {
        // The transparent margin belongs to this overlay. A dismissal tap must
        // never reach an app underneath or launch a second target.
        root.setOnClickListener { dismiss() }
        return try {
            surface.attach(root, quick)
            root.post {
                if (panel === root && root.isAttachedToWindow) {
                    dispatcher = root.findOnBackInvokedDispatcher()?.also {
                        it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
                    }
                }
            }
            panel = root
            list = items
            true
        } catch (failure: RuntimeException) {
            android.util.Log.w("MiniWindow", "Unable to attach app picker", failure)
            dismiss()
            false
        }
    }

    private fun clearPanel() {
        backdropController?.cancel()
        backdropController = null
        gridCleanup?.invoke()
        gridCleanup = null
        dispatcher?.unregisterOnBackInvokedCallback(back)
        dispatcher = null
        query?.cancel()
        query = null
        list?.adapter = null
        list = null
        panel?.let { runCatching { surface.detach(it) } }
        panel = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        clearPanel()
        scope.cancel()
    }

    private fun dismiss() {
        if (closing) return
        val controller = backdropController
        if (!surface.animatesDismiss || controller == null) {
            dispose()
            onDismiss()
            return
        }
        dispatcher?.unregisterOnBackInvokedCallback(back)
        dispatcher = null
        query?.cancel()
        query = null
        panel?.let { root ->
            val imm = context.getSystemService(InputMethodManager::class.java)
            root.findFocus()?.let { focused -> imm?.hideSoftInputFromWindow(focused.windowToken, 0) }
                ?: imm?.hideSoftInputFromWindow(root.windowToken, 0)
            root.isClickable = false
            root.isEnabled = false
            root.setOnClickListener(null)
            if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    val child = root.getChildAt(i)
                    child.isClickable = false
                    child.isEnabled = false
                }
            }
        }
        val exitDuration = if (isQuickPanel) {
            BlurOverlayMotion.QUICK_EXIT_DURATION_MS
        } else {
            BlurOverlayMotion.EXIT_DURATION_MS
        }
        controller.animateExit(exitDuration) {
            dispose()
            onDismiss()
        }
    }

    private fun edit(route: String) {
        if (closing || !isQuickPanel) return
        context.startActivity(MainActivity.createRouteIntent(context, route))
        dismiss()
    }

    private fun launch(target: LaunchTarget) {
        // A list child can receive an already posted click during the exit animation.
        if (closing) return
        WindowClient.openWindow(WindowOpenRequest(target.activity.componentName, target.userId))
        dismiss()
    }

    private class DockActionHolder(
        val root: LinearLayout,
        val tile: FrameLayout,
        val icon: ImageView,
        val label: TextView,
        val topDivider: View,
        val bottomDivider: View,
    ) : RecyclerView.ViewHolder(root)

    /** Both layouts show the same app. The dock uses a dot, the grid a profile label. */
    private inner class AppHolder(
        view: View,
        private val icon: ImageView,
        private val label: TextView,
        private val profile: View,
    ) : RecyclerView.ViewHolder(view) {
        private var load: Job? = null

        fun bind(target: LaunchTarget) {
            reset()
            label.text = target.label
            val badge = if (target.userId == 0) null else context.getString(R.string.profile_badge, target.userId)
            if (profile is TextView) profile.text = badge
            profile.visibility = if (badge == null) View.GONE else View.VISIBLE
            itemView.contentDescription = if (badge == null) target.label else "${target.label} · $badge"
            load = scope.launch { icons.load(target)?.let { icon.setImageBitmap(it) } }
            itemView.setOnClickListener { launch(target) }
        }

        fun reset() {
            load?.cancel()
            load = null
            icon.setImageDrawable(null)
            itemView.setOnClickListener(null)
            itemView.setOnLongClickListener(null)
            itemView.isLongClickable = false
        }
    }

    private inner class QuickDockAdapter(
        private val colors: SidebarPalette,
        private var entries: List<LaunchTarget> = emptyList(),
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val density = context.resources.displayMetrics.density
        private val hairline = (0.85f * density).roundToInt().coerceAtLeast(1)

        fun insert(targets: List<LaunchTarget>) {
            entries = targets
            if (targets.isNotEmpty()) notifyItemRangeInserted(1, targets.size)
        }

        override fun getItemCount() = entries.size + 2

        override fun getItemViewType(position: Int): Int =
            if (position == 0 || position == itemCount - 1) TYPE_ACTION else TYPE_APP

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == TYPE_ACTION) {
                val root = LinearLayout(context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                val topDivider = View(context).apply {
                    setBackgroundColor(colors.divider)
                    visibility = View.GONE
                }
                root.addView(
                    topDivider,
                    LinearLayout.LayoutParams((28f * density).roundToInt(), hairline).apply {
                        topMargin = (6f * density).roundToInt()
                        bottomMargin = (8f * density).roundToInt()
                    }
                )
                val tileSize = (48f * density).roundToInt()
                val tile = FrameLayout(context)
                val icon = ImageView(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val iconSz = (22f * density).roundToInt()
                tile.addView(icon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
                root.addView(tile, LinearLayout.LayoutParams(tileSize, tileSize))

                val label = TextView(context).apply {
                    setTextColor(colors.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    gravity = Gravity.CENTER
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding((4f * density).roundToInt(), (4f * density).roundToInt(), (4f * density).roundToInt(), (2f * density).roundToInt())
                }
                root.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

                val bottomDivider = View(context).apply {
                    setBackgroundColor(colors.divider)
                    visibility = View.GONE
                }
                root.addView(
                    bottomDivider,
                    LinearLayout.LayoutParams((28f * density).roundToInt(), hairline).apply {
                        topMargin = (6f * density).roundToInt()
                        bottomMargin = (6f * density).roundToInt()
                    }
                )
                return DockActionHolder(root, tile, icon, label, topDivider, bottomDivider)
            }

            val root = LinearLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val vPad = (6f * density).roundToInt()
                setPadding((4f * density).roundToInt(), vPad, (4f * density).roundToInt(), vPad)
            }
            val iconSz = context.resources.getDimensionPixelSize(R.dimen.picker_quick_icon_size)
            val iconWrap = FrameLayout(context)
            val icon = ImageView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            iconWrap.addView(icon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            val dotSz = (9f * density).roundToInt()
            val dot = View(context).apply {
                background = roundedBackground(colors.accent, dotSz / 2f, (1.5f * density).roundToInt().coerceAtLeast(1), colors.card)
                visibility = View.GONE
            }
            iconWrap.addView(dot, FrameLayout.LayoutParams(dotSz, dotSz, Gravity.BOTTOM or Gravity.END))
            root.addView(iconWrap, LinearLayout.LayoutParams(iconSz, iconSz))

            val label = TextView(context).apply {
                setTextColor(colors.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding((2f * density).roundToInt(), (4f * density).roundToInt(), (2f * density).roundToInt(), 0)
            }
            root.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            attachPressScale(root, pressedScale = 0.92f)
            return AppHolder(root, icon, label, dot)
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is AppHolder) holder.reset() else holder.itemView.setOnClickListener(null)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DockActionHolder) {
                val isAll = position == 0
                val tileFill = if (isAll) colors.accentContainer else colors.control
                val tileStroke = if (isAll) 0 else hairline
                val bg = roundedBackground(tileFill, 16f * density, tileStroke, colors.controlBorder)
                holder.tile.background = bg
                holder.icon.setImageResource(if (isAll) R.drawable.ic_picker_all else R.drawable.ic_picker_edit)
                holder.icon.setColorFilter(if (isAll) colors.onAccentContainer else colors.textPrimary)
                holder.label.setText(if (isAll) R.string.picker_all_apps else R.string.picker_edit_apps)
                holder.topDivider.visibility = if (isAll) View.GONE else View.VISIBLE
                holder.bottomDivider.visibility = if (isAll) View.VISIBLE else View.GONE
                holder.root.contentDescription = holder.label.text
                attachPressScale(holder.root, pressedScale = 0.92f, pressOverlay = bg, normalColor = tileFill, pressedColor = colors.pressOverlay)
                holder.root.setOnClickListener {
                    if (isAll) showAll() else edit(MainActivity.ROUTE_CHOOSE_QUICK_APPS)
                }
                return
            }

            (holder as AppHolder).bind(entries[position - 1])
            holder.itemView.setOnLongClickListener {
                edit(MainActivity.ROUTE_SORT_APPS)
                true
            }
        }
    }

    private inner class GridAdapter(
        private val colors: SidebarPalette,
        private var entries: List<LaunchTarget>,
    ) : RecyclerView.Adapter<AppHolder>() {
        private val density = context.resources.displayMetrics.density

        fun replace(next: List<LaunchTarget>) {
            if (entries === next) return
            // Both lists are slices of the same immutable catalog. Keep unchanged
            // holders and their icon requests, including when two queries match identically.
            val common = min(entries.size, next.size)
            var first = 0
            while (first < common && entries[first] === next[first]) first++
            var tail = 0
            while (tail < common - first && entries[entries.lastIndex - tail] === next[next.lastIndex - tail]) tail++
            val removed = entries.size - first - tail
            val added = next.size - first - tail
            entries = next
            if (removed > 0) notifyItemRangeRemoved(first, removed)
            if (added > 0) notifyItemRangeInserted(first, added)
        }

        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppHolder {
            val view = inflater.inflate(R.layout.item_picker_app, parent, false)
            val title = view.findViewById<TextView>(R.id.picker_app_label)
            val badge = view.findViewById<TextView>(R.id.picker_profile_badge)
            title.setTextColor(SidebarPalette.withAlpha(colors.textPrimary, 0.94f))
            val badgeStroke = (1.5f * density).roundToInt().coerceAtLeast(1)
            badge.setTextColor(colors.onAccent)
            badge.background = roundedBackground(colors.accent, 999f * density, badgeStroke, colors.card)
            val overlay = roundedBackground(Color.TRANSPARENT, 18f * density)
            view.background = overlay
            attachPressScale(view, pressedScale = 0.92f, pressOverlay = overlay, pressedColor = colors.pressOverlay)
            return AppHolder(view, view.findViewById(R.id.picker_app_icon), title, badge)
        }

        override fun onViewRecycled(holder: AppHolder) = holder.reset()

        override fun onBindViewHolder(holder: AppHolder, position: Int) = holder.bind(entries[position])
    }

    companion object {
        private const val TYPE_ACTION = 0
        private const val TYPE_APP = 1
    }
}
