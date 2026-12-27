package com.jiushuin.miniwindow.feature.sidebar

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.WindowPreferences
import com.jiushuin.miniwindow.ipc.WindowCommandService
import com.jiushuin.miniwindow.platform.physicalEdge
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
    fun attach(root: View, quick: Boolean)
    fun detach(root: View)
}

private class OverlayPickerSurface(private val windows: WindowManager) : PickerSurface {
    override val bounds get() = windows.currentWindowMetrics.bounds
    override fun attach(root: View, quick: Boolean) {
        val flags = if (quick) {
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        } else {
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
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
        }
        windows.addView(root, params)
    }

    override fun detach(root: View) = windows.removeViewImmediate(root)
}

/** Each invocation owns one overlay and all of its outstanding requests. */
internal class AppPicker(
    private val context: Context,
    private val surface: PickerSurface,
    private val onDismiss: () -> Unit
) {
    constructor(context: Context, windows: WindowManager, onDismiss: () -> Unit) :
        this(context, OverlayPickerSurface(windows), onDismiss)

    private val scope = MainScope()
    private val onQueryFailure = CoroutineExceptionHandler { _, error ->
        android.util.Log.w("MiniWindow", "Picker query failed", error)
        dismiss()
    }
    private val inflater = LayoutInflater.from(context)
    private val catalog = LauncherCatalog(context)
    private val icons = AppIcons(context.resources.getDimensionPixelSize(R.dimen.picker_icon_size))
    private val palette get() = SidebarPalette.resolve(context)
    private var panel: View? = null
    private var list: RecyclerView? = null
    private var query: Job? = null
    private var scrimAnim: ValueAnimator? = null
    private var disposed = false
    private val back = OnBackInvokedCallback { dismiss() }
    private var dispatcher: OnBackInvokedDispatcher? = null

    fun open(right: Boolean, anchorOffsetY: Int = 0) {
        val colors = palette
        val density = context.resources.displayMetrics.density
        val bounds = surface.bounds
        val statusBarH = systemDimen("status_bar_height", 32f)
        val navBarH = systemDimen("navigation_bar_height", 24f)
        val safeHeight = (bounds.height() - statusBarH - navBarH - (32f * density).roundToInt())
            .coerceAtLeast((200f * density).roundToInt())
        val maxDockHeight = min((460f * density).roundToInt(), safeHeight)

        val root = FrameLayout(context)
        animateScrim(root, colors.scrimQuick, 160L)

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

        card.alpha = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.translationX = (if (right) 20f else -20f) * density
        if (!show(root, items, quick = true)) return
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(210L)
            .setInterpolator(SidebarPalette.EASE_EXPRESSIVE)
            .start()

        query = scope.launch(onQueryFailure) {
            val favorites = WindowPreferences(context).favorites()
            val targets = catalog.favorites(favorites).map { it.second }
            if (panel === root) adapter.insert(targets)
        }
    }

    private fun showAll() {
        clearPanel()
        val colors = palette
        val density = context.resources.displayMetrics.density
        val bounds = surface.bounds
        val wide = bounds.width() > bounds.height()
        val statusBarH = systemDimen("status_bar_height", 32f)
        val navBarH = systemDimen("navigation_bar_height", 24f)
        val cardRadius = 24f * density
        val hairline = (0.85f * density).roundToInt().coerceAtLeast(1)

        val root = FrameLayout(context)
        animateScrim(root, colors.scrimSheet, 180L)

        val content = inflater.inflate(R.layout.view_picker_grid, root, false).apply {
            isClickable = true
            isFocusable = false
            background = roundedBackground(colors.card, cardRadius, hairline, colors.controlBorder)
            elevation = 16f * density
            applyRoundedOutline(this, cardRadius)
        }

        val width = if (wide) {
            min((560f * density).roundToInt(), ((bounds.width() - (64f * density).roundToInt()) * 0.66f).roundToInt())
        } else {
            min((368f * density).roundToInt(), bounds.width() - (32f * density).roundToInt())
        }.coerceAtLeast((260f * density).roundToInt())

        val height = if (wide) {
            (bounds.height() - statusBarH - navBarH - (24f * density).roundToInt())
        } else {
            min((620f * density).roundToInt(), ((bounds.height() - statusBarH - navBarH) * 0.78f).roundToInt())
        }.coerceAtLeast((280f * density).roundToInt())

        val cardLp = FrameLayout.LayoutParams(width, height, Gravity.CENTER).apply {
            topMargin = statusBarH / 2
            bottomMargin = navBarH / 2
        }
        root.addView(content, cardLp)

        // Theme header, badge, close button, search box, empty view, loading spinner & index bar
        val titleView = content.findViewById<TextView>(R.id.picker_title)
        titleView.setTextColor(colors.textPrimary)

        val countBadge = content.findViewById<TextView>(R.id.picker_count_badge).apply {
            setTextColor(colors.onAccentContainer)
            background = roundedBackground(colors.accentContainer, 10f * density)
        }

        content.findViewById<ImageButton>(R.id.picker_close_btn).apply {
            val bg = roundedBackground(colors.control, 16f * density)
            background = bg
            setColorFilter(colors.textSecondary)
            attachPressScale(this, pressedScale = 0.90f, pressOverlay = bg, normalColor = colors.control, pressedColor = colors.controlBorder)
            setOnClickListener { dismiss() }
        }

        content.findViewById<View>(R.id.picker_search_box).apply {
            background = roundedBackground(colors.control, 16f * density, hairline, colors.controlBorder)
        }
        content.findViewById<ImageView>(R.id.picker_search_icon).setColorFilter(colors.textSecondary)
        val searchInput = content.findViewById<EditText>(R.id.picker_search_input).apply {
            setTextColor(colors.textPrimary)
            setHintTextColor(colors.textSecondary)
        }
        val searchClear = content.findViewById<ImageButton>(R.id.picker_search_clear).apply {
            setColorFilter(colors.textSecondary)
            setOnClickListener { searchInput.text?.clear() }
        }

        val loadingView = content.findViewById<ProgressBar>(R.id.picker_loading).apply {
            indeterminateTintList = ColorStateList.valueOf(colors.accent)
        }
        val emptyView = content.findViewById<TextView>(R.id.picker_empty).apply {
            setTextColor(colors.textSecondary)
        }
        val indexBar = content.findViewById<AlphabetIndexBarView>(R.id.picker_index_bar).apply {
            applyPalette(
                accent = colors.accent,
                onAccent = colors.onAccent,
                textIdle = colors.textSecondary,
                textActive = colors.textPrimary,
            )
        }
        val scrubBubble = content.findViewById<TextView>(R.id.picker_scrub_bubble).apply {
            background = roundedBackground(colors.accentContainer, 22f * density)
            setTextColor(colors.onAccentContainer)
            elevation = 6f * density
        }

        val items = content.findViewById<RecyclerView>(R.id.picker_grid)
        val cardWidthDp = width / density
        val spanCount = when {
            wide -> 5
            cardWidthDp >= 320f -> 4
            else -> 3
        }
        val grid = GridLayoutManager(context, spanCount)
        items.layoutManager = grid

        content.alpha = 0f
        content.scaleX = 0.94f
        content.scaleY = 0.94f
        content.translationY = 14f * density
        if (!show(root, items, quick = false)) return
        content.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(SidebarPalette.EASE_EXPRESSIVE)
            .start()

        query = scope.launch(onQueryFailure) {
            val entries = catalog.all()
            val index = withContext(Dispatchers.Default) { LetterIndex(entries) { it.label } }
            if (panel !== root) return@launch
            loadingView.visibility = View.GONE
            countBadge.text = index.rows.size.toString()
            countBadge.visibility = View.VISIBLE

            val adapter = GridAdapter(colors, index.rows)
            items.adapter = adapter
            emptyView.visibility = if (index.rows.isEmpty()) View.VISIBLE else View.GONE

            indexBar.setOnLetterSelectedListener { letter ->
                val position = index.position(letter)
                if (position >= 0) grid.scrollToPositionWithOffset(position, 0)
            }
            indexBar.setOnScrubStateChangedListener { letter, yFraction ->
                if (letter == null) {
                    scrubBubble.visibility = View.GONE
                } else {
                    scrubBubble.text = letter
                    scrubBubble.visibility = View.VISIBLE
                    val barH = indexBar.height.coerceAtLeast(1)
                    val bubbleH = (44f * density).roundToInt()
                    val desiredY = indexBar.top + (barH * yFraction).roundToInt() - bubbleH / 2
                    val maxTop = (indexBar.bottom - bubbleH).coerceAtLeast(indexBar.top)
                    scrubBubble.translationY = desiredY.coerceIn(indexBar.top, maxTop).toFloat()
                }
            }

            searchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val raw = s?.toString()?.trim().orEmpty()
                    searchClear.visibility = if (raw.isEmpty()) View.GONE else View.VISIBLE
                    indexBar.visibility = if (raw.isEmpty()) View.VISIBLE else View.GONE
                    if (raw.isNotEmpty()) scrubBubble.visibility = View.GONE
                    val filtered = if (raw.isEmpty()) {
                        index.rows
                    } else {
                        index.rows.filter {
                            it.label.contains(raw, ignoreCase = true) ||
                                it.packageName.contains(raw, ignoreCase = true)
                        }
                    }
                    adapter.replace(filtered)
                    countBadge.text = filtered.size.toString()
                    emptyView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                }
            })
        }
    }

    private fun animateScrim(root: FrameLayout, targetColor: Int, durationMs: Long) {
        scrimAnim?.cancel()
        val endAlpha = Color.alpha(targetColor)
        val rgb = targetColor and 0x00FFFFFF
        root.setBackgroundColor(rgb)
        scrimAnim = ValueAnimator.ofInt(0, endAlpha).apply {
            duration = durationMs
            interpolator = SidebarPalette.EASE_EXPRESSIVE
            addUpdateListener {
                val a = it.animatedValue as Int
                root.setBackgroundColor((a shl 24) or rgb)
            }
            start()
        }
    }

    private fun systemDimen(name: String, fallbackDp: Float): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id)
        else (fallbackDp * context.resources.displayMetrics.density).roundToInt()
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
        scrimAnim?.cancel()
        scrimAnim = null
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
        if (disposed) return
        dispose()
        onDismiss()
    }

    private fun edit(route: String) {
        context.startActivity(MainActivity.createRouteIntent(context, route))
        dismiss()
    }

    private fun launch(target: LaunchTarget) {
        context.startService(
            Intent(context, WindowCommandService::class.java)
                .setAction(WindowCommandService.ACTION_OPEN_WINDOW)
                .putExtra(Intent.EXTRA_USER, target.userId)
                .putExtra(Intent.EXTRA_COMPONENT_NAME, target.activity.componentName)
        )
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

    private class DockAppHolder(
        val root: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        val profileDot: View,
        var load: Job? = null,
    ) : RecyclerView.ViewHolder(root) {
        fun reset() {
            load?.cancel()
            load = null
            icon.setImageDrawable(null)
            root.setOnClickListener(null)
            root.setOnLongClickListener(null)
            root.isLongClickable = false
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
            return DockAppHolder(root, icon, label, dot)
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is DockAppHolder) holder.reset()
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

            holder as DockAppHolder
            holder.reset()
            val target = entries[position - 1]
            holder.label.text = target.label
            holder.profileDot.visibility = if (target.userId == 0) View.GONE else View.VISIBLE
            holder.root.contentDescription = if (target.userId == 0) target.label
            else "${target.label} · ${context.getString(R.string.profile_badge)}${target.userId}"
            holder.load = scope.launch {
                icons.load(target)?.let { holder.icon.setImageBitmap(it) }
            }
            holder.root.setOnClickListener { launch(target) }
            holder.root.setOnLongClickListener {
                edit(MainActivity.ROUTE_SORT_APPS)
                true
            }
        }
    }

    private class GridHolder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.picker_app_icon)
        val title: TextView = view.findViewById(R.id.picker_app_label)
        val badge: TextView = view.findViewById(R.id.picker_profile_badge)
        var load: Job? = null

        fun reset() {
            load?.cancel()
            load = null
            image.setImageDrawable(null)
            itemView.setOnClickListener(null)
        }
    }

    private inner class GridAdapter(
        private val colors: SidebarPalette,
        private var entries: List<LaunchTarget>,
    ) : RecyclerView.Adapter<GridHolder>() {
        private val density = context.resources.displayMetrics.density

        fun replace(next: List<LaunchTarget>) {
            entries = next
            notifyDataSetChanged()
        }

        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GridHolder {
            val view = inflater.inflate(R.layout.item_picker_app, parent, false)
            val holder = GridHolder(view)
            holder.title.setTextColor(colors.textPrimary)
            holder.badge.setTextColor(colors.onAccentContainer)
            holder.badge.background = roundedBackground(colors.accentContainer, 6f * density)
            val overlay = roundedBackground(Color.TRANSPARENT, 16f * density)
            view.background = overlay
            attachPressScale(view, pressedScale = 0.93f, pressOverlay = overlay, pressedColor = colors.pressOverlay)
            return holder
        }

        override fun onViewRecycled(holder: GridHolder) = holder.reset()

        override fun onBindViewHolder(holder: GridHolder, position: Int) {
            holder.reset()
            val target = entries[position]
            holder.title.text = target.label
            if (target.userId != 0) {
                holder.badge.text = "${context.getString(R.string.profile_badge)}${target.userId}"
                holder.badge.visibility = View.VISIBLE
            } else {
                holder.badge.visibility = View.GONE
            }
            holder.itemView.contentDescription = if (target.userId == 0) target.label
            else "${target.label} · ${context.getString(R.string.profile_badge)}${target.userId}"
            holder.load = scope.launch {
                icons.load(target)?.let { holder.image.setImageBitmap(it) }
            }
            holder.itemView.setOnClickListener { launch(target) }
        }
    }

    companion object {
        private const val TYPE_ACTION = 0
        private const val TYPE_APP = 1
    }
}
