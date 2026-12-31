package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import blur.compose.BlurColors
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.CompactBadge
import blur.compose.SettingsDivider
import blur.compose.SettingsSubPageScaffold
import blur.compose.blurCardRows
import blur.compose.expressiveClickable
import blur.compose.performBlurTick
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.data.Favorite
import com.jiushuin.miniwindow.data.SelectionKeys
import com.jiushuin.miniwindow.feature.sidebar.AppCatalog
import com.jiushuin.miniwindow.feature.sidebar.AppIcons
import com.jiushuin.miniwindow.feature.sidebar.LaunchTarget
import com.jiushuin.miniwindow.ui.MiniWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

// Selection groups launcher activities by package while icon caching distinguishes each component.
private val LaunchTarget.selectionKey get() = SelectionKeys.key(packageName, userId)

private data class SortableAppEntry(
    val index: Int,
    val entity: Favorite,
    val target: LaunchTarget
)

@Composable
private fun RowScope.AppEntryIdentity(
    target: LaunchTarget,
    icons: AppIcons,
    iconSize: Dp,
) {
    val icon by produceState<ImageBitmap?>(null, target.key) {
        value = icons.load(target)?.asImageBitmap()
    }
    val bitmap = icon
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier.size(iconSize)
        )
    } else {
        Spacer(Modifier.size(iconSize))
    }
    Spacer(Modifier.width(14.dp))
    Column(modifier = Modifier.weight(1f)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = target.label,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (target.userId != 0) {
                CompactBadge(text = stringResource(R.string.profile_badge, target.userId))
            }
        }
        Spacer(Modifier.height(1.dp))
        Text(
            text = target.packageName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ChooseAppsScreen(
    state: MiniWindowState,
    type: Int,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val icons = remember { AppIcons(96) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var allApps by remember { mutableStateOf<List<LaunchTarget>>(emptyList()) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(type) {
        loading = true
        val (loadedApps, loadedSelected) = withContext(Dispatchers.IO) {
            val collator = Collator.getInstance()
            val items = AppCatalog(context).all().distinctBy { it.selectionKey }
                .sortedWith { a, b -> collator.compare(a.label, b.label) }
            val selected = state.repository.selected(type == 2)
            items to selected
        }
        allApps = loadedApps
        selectedKeys = loadedSelected
        loading = false
    }

    val filtered = remember(allApps, query) {
        if (query.isBlank()) allApps
        else {
            val q = query.trim()
            allApps.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
    }

    val hasClones = remember(type, allApps) { type == 2 && allApps.size > allApps.distinctBy { it.packageName }.size }

    fun toggleApp(item: LaunchTarget, checked: Boolean) {
        selectedKeys = SelectionKeys.toggle(selectedKeys, item.packageName, item.userId, checked, type == 2)
        state.repository.setSelected(type == 2, item.packageName, item.userId, checked)
    }

    SettingsSubPageScaffold(
        title = stringResource(if (type == 2) R.string.notify_target_apps else R.string.sidebar_quick_apps),
        isBusy = loading,
        onNavigateBack = onBack,
        actions = {
            IconButton(
                enabled = !loading && filtered.isNotEmpty(),
                onClick = {
                    val targets = SelectionKeys.missing(selectedKeys,
                        filtered.map { it.packageName to it.userId }, type == 2)
                    if (targets.isNotEmpty()) {
                        selectedKeys = selectedKeys + targets.map { (pkg, user) -> SelectionKeys.key(pkg, user) }
                        state.repository.addSelection(type == 2, targets)
                    }
                    onFeedback(
                        if (targets.isEmpty()) context.getString(R.string.apps_all_selected)
                        else context.getString(R.string.apps_added_count, targets.size)
                    )
                }
            ) {
                Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.apps_select_all))
            }
            IconButton(
                enabled = !loading && selectedKeys.isNotEmpty(),
                onClick = {
                    selectedKeys = emptySet()
                    state.repository.clearSelection(type == 2)
                    onFeedback(context.getString(R.string.apps_cleared))
                }
            ) {
                Icon(Icons.Rounded.Deselect, contentDescription = stringResource(R.string.apps_deselect_all))
            }
        }
    ) { insets ->
        BlurPageList(insets, itemGap = 0.dp) {
            item("search") {
                Surface(
                    color = BlurColors.surfaces.control,
                    shape = BlurLayout.control,
                    border = BorderStroke(BlurLayout.hairline, BlurColors.surfaces.controlBorder),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.apps_search_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Clear,
                                    contentDescription = stringResource(R.string.common_clear),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (hasClones) {
                item("profiles") {
                    Text(
                        stringResource(R.string.apps_clone_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp)
                    )
                }
            }

            if (!loading && filtered.isEmpty()) {
                item("empty") {
                    Text(
                        text = stringResource(R.string.picker_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                    )
                }
            }

            blurCardRows(
                rows = filtered,
                rowType = "app",
                id = { it.selectionKey }
            ) { item ->
                val checked = item.selectionKey in selectedKeys
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .expressiveClickable(pressedScale = 0.99f) { toggleApp(item, !checked) }
                        .padding(horizontal = BlurLayout.rowInset, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppEntryIdentity(item, icons, 40.dp)
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = checked, onCheckedChange = null)
                }
                if (item != filtered.lastOrNull()) {
                    SettingsDivider(insetStart = 74.dp)
                }
            }
        }
    }
}

@Composable
fun SortAppsScreen(
    state: MiniWindowState,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val icons = remember { AppIcons(96) }
    var loading by remember { mutableStateOf(true) }
    val items = remember { mutableStateListOf<SortableAppEntry>() }

    LaunchedEffect(Unit) {
        loading = true
        val loaded = AppCatalog(context).favorites(state.repository.favorites())
            .mapIndexed { index, (entity, target) -> SortableAppEntry(index, entity, target) }
        items.clear()
        items.addAll(loaded)
        loading = false
    }

    fun swapItems(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices) return
        val a = items[from]
        val b = items[to]
        val first = b.entity.copy(position = a.entity.position)
        val second = a.entity.copy(position = b.entity.position)
        items[from] = b.copy(index = from, entity = first)
        items[to] = a.copy(index = to, entity = second)
        state.repository.reorder(first, second)
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.sidebar_sort_apps),
        isBusy = loading,
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets, itemGap = 0.dp) {
            if (!loading && items.isEmpty()) {
                item("empty") {
                    Text(
                        text = stringResource(R.string.sort_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                    )
                }
            }

            blurCardRows(
                rows = items,
                rowType = "sortApp",
                id = { "${it.entity.position}:${it.entity.packageName}:${it.entity.userId}" }
            ) { entry ->
                val index = entry.index
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = BlurLayout.rowInset, end = 10.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppEntryIdentity(entry.target, icons, 38.dp)
                    IconButton(
                        enabled = index > 0,
                        onClick = {
                            view.performBlurTick()
                            swapItems(index, index - 1)
                        }
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.sort_move_up))
                    }
                    IconButton(
                        enabled = index in 0 until items.lastIndex,
                        onClick = {
                            view.performBlurTick()
                            swapItems(index, index + 1)
                        }
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.sort_move_down))
                    }
                }
                if (index < items.lastIndex) {
                    SettingsDivider(insetStart = 72.dp)
                }
            }
        }
    }
}
