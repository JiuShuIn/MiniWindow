package com.jiushuin.miniwindow.ui.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import blur.compose.BlurPageList
import blur.compose.CompactBadge
import blur.compose.SettingsDivider
import blur.compose.SettingsSubPageScaffold
import blur.compose.blurCardRows
import blur.compose.performBlurTick
import com.jiushuin.miniwindow.data.Favorite
import com.jiushuin.miniwindow.feature.sidebar.LaunchTarget
import com.jiushuin.miniwindow.feature.sidebar.LauncherCatalog
import com.jiushuin.miniwindow.feature.sidebar.AppIcons
import com.jiushuin.miniwindow.ui.MiniWindowState
import androidx.compose.runtime.produceState

private data class SortableAppEntry(
    val entity: Favorite,
    val label: String,
    val target: LaunchTarget
)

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
        val loaded = LauncherCatalog(context).favorites(state.repository.favorites())
            .map { (entity, target) -> SortableAppEntry(entity, target.label, target) }
        items.clear()
        items.addAll(loaded)
        loading = false
    }

    fun swapItems(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices) return
        val a = items[from]
        val b = items[to]
        val first = Favorite(a.entity.position, b.entity.packageName, b.entity.userId)
        val second = Favorite(b.entity.position, a.entity.packageName, a.entity.userId)
        items[from] = b.copy(entity = first)
        items[to] = a.copy(entity = second)
        state.repository.reorder(first, second)
    }

    SettingsSubPageScaffold(
        title = "快捷应用排序",
        isBusy = loading,
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets, itemGap = 0.dp) {
            if (!loading && items.isEmpty()) {
                item("empty") {
                    Text(
                        text = "尚未添加快捷应用",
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
                val index = items.indexOf(entry)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val icon by produceState<ImageBitmap?>(null, entry.target.key) {
                        value = icons.load(entry.target)?.asImageBitmap()
                    }
                    val bitmap = icon
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            modifier = Modifier.size(38.dp)
                        )
                    } else {
                        Spacer(Modifier.size(38.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = entry.label,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (entry.entity.userId != 0) {
                                CompactBadge(text = "分身${entry.entity.userId}")
                            }
                        }
                        Text(
                            text = entry.entity.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        enabled = index > 0,
                        onClick = {
                            view.performBlurTick()
                            swapItems(index, index - 1)
                        }
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "上移")
                    }
                    IconButton(
                        enabled = index in 0 until items.lastIndex,
                        onClick = {
                            view.performBlurTick()
                            swapItems(index, index + 1)
                        }
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下移")
                    }
                }
                if (index < items.lastIndex) {
                    SettingsDivider(insetStart = 66.dp)
                }
            }
        }
    }
}
