package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import blur.compose.BlurColors
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.CompactBadge
import blur.compose.SettingsDivider
import blur.compose.SettingsSubPageScaffold
import blur.compose.blurCardRows
import blur.compose.expressiveClickable
import com.jiushuin.miniwindow.data.SelectionKeys
import com.jiushuin.miniwindow.feature.sidebar.LaunchTarget
import com.jiushuin.miniwindow.feature.sidebar.LauncherCatalog
import com.jiushuin.miniwindow.feature.sidebar.AppIcons
import com.jiushuin.miniwindow.ui.MiniWindowState
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

private data class InstalledAppItem(val target: LaunchTarget) {
    val packageName get() = target.packageName
    val userId get() = target.userId
    val label get() = target.label
    val key = "$packageName#$userId"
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
    var allApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(type) {
        loading = true
        val (loadedApps, loadedSelected) = withContext(Dispatchers.IO) {
            val collator = Collator.getInstance()
            val items = LauncherCatalog(context).all().map { InstalledAppItem(it) }
                .distinctBy { it.key }.sortedWith { a, b -> collator.compare(a.label, b.label) }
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

    fun toggleApp(item: InstalledAppItem, checked: Boolean) {
        selectedKeys = SelectionKeys.toggle(selectedKeys, item.packageName, item.userId, checked, type == 2)
        state.repository.setSelected(type == 2, item.packageName, item.userId, checked)
    }

    SettingsSubPageScaffold(
        title = if (type == 2) "接管通知应用" else "快捷应用",
        isBusy = loading,
        onNavigateBack = onBack,
        actions = {
            IconButton(
                enabled = !loading && filtered.isNotEmpty(),
                onClick = {
                    val targets = SelectionKeys.missing(selectedKeys,
                        filtered.map { it.packageName to it.userId }, type == 2)
                    if (targets.isNotEmpty()) {
                        selectedKeys = selectedKeys + targets.map { (pkg, user) -> "$pkg#$user" }
                        state.repository.addSelection(type == 2, targets)
                    }
                    onFeedback(if (targets.isEmpty()) "当前列表已选完" else "已添加 ${targets.size} 项")
                }
            ) {
                Icon(Icons.Rounded.SelectAll, contentDescription = "全选")
            }
            IconButton(
                enabled = !loading && selectedKeys.isNotEmpty(),
                onClick = {
                    selectedKeys = emptySet()
                    state.repository.clearSelection(type == 2)
                    onFeedback("已清空选择")
                }
            ) {
                Icon(Icons.Rounded.Deselect, contentDescription = "取消全选")
            }
        }
    ) { insets ->
        BlurPageList(insets, itemGap = 0.dp) {
            item("search") {
                Surface(
                    color = BlurColors.surfaces.control,
                    shape = BlurLayout.control,
                    border = BorderStroke(BlurLayout.hairline, BlurColors.surfaces.controlBorder),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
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
                                    text = "搜索应用名或包名",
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
                                    contentDescription = "清除",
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
                        "同一应用只能接管一个用户的通知。选中分身后，主应用会自动取消选择。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp)
                    )
                }
            }

            if (!loading && filtered.isEmpty()) {
                item("empty") {
                    Text(
                        text = "未找到匹配应用",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                    )
                }
            }

            blurCardRows(
                rows = filtered,
                rowType = "app",
                id = { it.key }
            ) { item ->
                val checked = item.key in selectedKeys
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .expressiveClickable(pressedScale = 0.99f) { toggleApp(item, !checked) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val icon by produceState<ImageBitmap?>(null, item.target.key) {
                        value = icons.load(item.target)?.asImageBitmap()
                    }
                    val bitmap = icon
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp)
                        )
                    } else {
                        Spacer(Modifier.size(40.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (item.userId != 0) {
                                CompactBadge(text = "分身${item.userId}")
                            }
                        }
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = item.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(checked = checked, onCheckedChange = null)
                }
                if (item != filtered.lastOrNull()) {
                    SettingsDivider(insetStart = 70.dp)
                }
            }
        }
    }
}
