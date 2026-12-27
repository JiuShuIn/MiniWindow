package com.jiushuin.miniwindow.ui.screen

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import blur.compose.BlurPageList
import blur.compose.CollapsibleAdvancedCard
import blur.compose.CompactSwitchRow
import blur.compose.ExpressiveModalRequest
import blur.compose.LocalOverlayController
import blur.compose.SettingInfoRow
import blur.compose.SettingNavRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.ui.MiniWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val DEVELOPER_NAME = "JiuShuIn"
private const val DEVELOPER_GITHUB_URL = "https://github.com/JiuShuIn"
private const val REPO_URL = "https://github.com/JiuShuIn/MiniWindow"
private const val PROJECT_TAGLINE = "基于 Android 16 开发的小窗软件，为原生安卓及类原生应用提供小窗功能适配"

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private val licenseFiles = listOf(
    "开源声明与许可说明" to "miniwindow/NOTICE",
    "GNU GPL v3" to "miniwindow/LICENSE",
    "Haze 1.3.1 · 渲染说明" to "blur-compose/NOTICE.txt",
    "Android 运行依赖与版本" to "miniwindow/android-dependencies.txt",
    "Apache License 2.0" to "blur-compose/LICENSE.txt",
)

@Composable
fun AboutAppearanceScreen(state: MiniWindowState, onBack: () -> Unit) {
    val context = LocalContext.current
    val logo = remember(context) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(168, 168).asImageBitmap()
    }
    var expanded by rememberSaveable { mutableStateOf(false) }

    SettingsSubPageScaffold(title = "外观与关于", onNavigateBack = onBack) { insets ->
        BlurPageList(insets) {
            item("brand") {
                SettingsGroup {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Image(logo, contentDescription = null, modifier = Modifier.size(60.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("MiniWindow", style = MaterialTheme.typography.titleLarge)
                            Text("v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  ·  $DEVELOPER_NAME",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        PROJECT_TAGLINE,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)
                    )
                    SettingsDivider(insetStart = 16.dp)
                    SettingNavRow(
                        title = "开发者",
                        summary = "$DEVELOPER_NAME · github.com/JiuShuIn",
                        icon = Icons.Rounded.Person,
                        showChevron = true,
                        onClick = { openExternalUrl(context, DEVELOPER_GITHUB_URL) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = "开源仓库",
                        summary = "JiuShuIn/MiniWindow · github.com/JiuShuIn/MiniWindow",
                        icon = Icons.Rounded.Code,
                        showChevron = true,
                        onClick = { openExternalUrl(context, REPO_URL) }
                    )
                    SettingsDivider(insetStart = 16.dp)
                    val code = state.runtimeBuild
                    SettingInfoRow("运行中的内核", when {
                        !state.serviceConnected -> "未连接"
                        code == null -> "版本未知"
                        code != BuildConfig.VERSION_CODE -> "构建 $code · 待重启"
                        else -> "MiniWindow Core · $code"
                    })
                }
            }
            item("appearance") {
                SettingsGroup("界面外观") {
                    CompactSwitchRow(
                        title = "实时渐进模糊",
                        subtitle = "关闭后顶底栏使用平滑渐变",
                        checked = state.liveBlur,
                        onCheckedChange = state::updateLiveBlur
                    )
                }
            }
            item("license") {
                SettingsGroup("开源与许可") {
                    LicenseRow(licenseFiles.first(), "项目许可、组件归属与版权信息")
                    SettingsDivider()
                    LicenseRow(licenseFiles[1], "GPL v3 或更高版本 · 可修改与再分发")
                    Text(
                        "MiniWindow 由 JiuShuIn 开发维护。软件按现状提供，不附带担保。组件许可与版权说明见「开源声明与许可说明」，对应源码与 APK 一同发布。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    )
                }
            }
            item("components") {
                CollapsibleAdvancedCard(
                    title = "第三方许可证",
                    expanded = expanded,
                    onToggle = { expanded = !expanded }
                ) {
                    licenseFiles.drop(2).forEachIndexed { index, item ->
                        if (index > 0) SettingsDivider()
                        LicenseRow(item)
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseRow(entry: Pair<String, String>, summary: String? = null) {
    val (title, file) = entry
    val overlay = LocalOverlayController.current
    val anchor = "license.$file"
    SettingNavRow(title = title, summary = summary, icon = Icons.Rounded.Description,
        showChevron = true, anchorId = anchor, overlayController = overlay) {
        overlay.open(ExpressiveModalRequest(anchorId = anchor, title = title) { dismiss ->
            val assets = LocalContext.current.assets
            val body by produceState("正在读取…", file) {
                value = withContext(Dispatchers.IO) {
                    try {
                        assets.open("licenses/$file").bufferedReader().use { it.readText() }
                    } catch (_: java.io.IOException) {
                        "读取失败，请查看随源码提供的 LICENSE 和 NOTICE。"
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(body, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Button(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
            }
        })
    }
}
