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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import blur.compose.BlurLayout
import blur.compose.BlurPageList
import blur.compose.CollapsibleAdvancedCard
import blur.compose.ExpressiveModalRequest
import blur.compose.LocalOverlayController
import blur.compose.SettingInfoRow
import blur.compose.SettingNavRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold
import com.jiushuin.miniwindow.BuildConfig
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.ipc.KernelVersionStatus
import com.jiushuin.miniwindow.ipc.evaluateKernelVersion
import com.jiushuin.miniwindow.ui.MiniWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val DEVELOPER_NAME = "JiuShuIn"
private const val DEVELOPER_GITHUB_URL = "https://github.com/JiuShuIn"
private const val REPO_URL = "https://github.com/JiuShuIn/MiniWindow"

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private data class LicenseFileEntry(
    val titleRes: Int?,
    val fixedTitle: String? = null,
    val file: String,
)

private val licenseFiles = listOf(
    LicenseFileEntry(titleRes = R.string.about_license_notice, file = "miniwindow/NOTICE"),
    LicenseFileEntry(titleRes = null, fixedTitle = "GNU GPL v3", file = "miniwindow/LICENSE"),
    LicenseFileEntry(titleRes = R.string.about_license_haze, file = "blur-compose/NOTICE.txt"),
    LicenseFileEntry(titleRes = R.string.about_license_deps, file = "miniwindow/android-dependencies.txt"),
    LicenseFileEntry(titleRes = null, fixedTitle = "Apache License 2.0", file = "blur-compose/LICENSE.txt"),
)

@Composable
fun AboutScreen(state: MiniWindowState, onBack: () -> Unit) {
    val context = LocalContext.current
    val logo = remember(context) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(168, 168).asImageBitmap()
    }
    var expanded by rememberSaveable { mutableStateOf(false) }

    SettingsSubPageScaffold(title = stringResource(R.string.about_title), onNavigateBack = onBack) { insets ->
        BlurPageList(insets) {
            item("brand") {
                SettingsGroup {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Image(logo, contentDescription = null, modifier = Modifier.size(60.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                            Text(
                                "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  ·  $DEVELOPER_NAME",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.about_tagline),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    SettingNavRow(
                        title = stringResource(R.string.about_developer),
                        summary = "$DEVELOPER_NAME · github.com/JiuShuIn",
                        icon = Icons.Rounded.Person,
                        showChevron = true,
                        onClick = { openExternalUrl(context, DEVELOPER_GITHUB_URL) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = stringResource(R.string.about_repository),
                        summary = "JiuShuIn/MiniWindow · github.com/JiuShuIn/MiniWindow",
                        icon = Icons.Rounded.Code,
                        showChevron = true,
                        onClick = { openExternalUrl(context, REPO_URL) }
                    )
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    val code = state.runtimeBuild
                    val expected = BuildConfig.KERNEL_VERSION_CODE
                    SettingInfoRow(
                        stringResource(R.string.about_running_kernel),
                        when (evaluateKernelVersion(state.serviceConnected, code, expected)) {
                            KernelVersionStatus.DISCONNECTED -> stringResource(R.string.about_kernel_disconnected)
                            KernelVersionStatus.UNKNOWN -> stringResource(R.string.about_kernel_unknown)
                            KernelVersionStatus.MATCHED -> stringResource(R.string.about_kernel_matched, code ?: 0)
                            KernelVersionStatus.OUTDATED, KernelVersionStatus.MISMATCHED ->
                                stringResource(R.string.about_kernel_pending_reboot, code ?: 0, expected)
                        }
                    )
                }
            }
            item("license") {
                SettingsGroup(stringResource(R.string.about_group_licenses)) {
                    LicenseRow(licenseFiles.first(), stringResource(R.string.about_license_notice_summary))
                    SettingsDivider()
                    LicenseRow(licenseFiles[1], stringResource(R.string.about_license_gpl_summary))
                    Text(
                        stringResource(R.string.about_license_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
                    )
                }
            }
            item("components") {
                CollapsibleAdvancedCard(
                    title = stringResource(R.string.about_third_party_licenses),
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
private fun LicenseRow(entry: LicenseFileEntry, summary: String? = null) {
    val title = entry.titleRes?.let { stringResource(it) } ?: entry.fixedTitle.orEmpty()
    val overlay = LocalOverlayController.current
    val anchor = "license.${entry.file}"
    val loadingText = stringResource(R.string.about_license_loading)
    val errorText = stringResource(R.string.about_license_error)
    SettingNavRow(
        title = title,
        summary = summary,
        icon = Icons.Rounded.Description,
        showChevron = true,
        anchorId = anchor,
        overlayController = overlay
    ) {
        overlay.open(ExpressiveModalRequest(anchorId = anchor, title = title) { dismiss ->
            val assets = LocalContext.current.assets
            val body by produceState(loadingText, entry.file) {
                value = withContext(Dispatchers.IO) {
                    try {
                        assets.open("licenses/${entry.file}").bufferedReader().use { it.readText() }
                    } catch (_: java.io.IOException) {
                        errorText
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(onClick = dismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.common_close))
                }
            }
        })
    }
}
