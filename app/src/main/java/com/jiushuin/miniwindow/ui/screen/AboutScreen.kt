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
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import blur.compose.BlurColors
import blur.compose.BlurExpansion
import blur.compose.BlurLayout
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
import com.jiushuin.miniwindow.R
import com.jiushuin.miniwindow.ipc.KernelVersionStatus
import com.jiushuin.miniwindow.ipc.evaluateKernelVersion
import com.jiushuin.miniwindow.ui.MiniWindowState
import com.jiushuin.miniwindow.update.InstallLaunchResult
import com.jiushuin.miniwindow.update.UpdateError
import com.jiushuin.miniwindow.update.UpdateUiState
import com.jiushuin.miniwindow.update.WEBSITE_URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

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
fun AboutScreen(
    state: MiniWindowState,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit = {},
) {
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
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Image(logo, contentDescription = null, modifier = Modifier.size(60.dp))
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    SettingNavRow(
                        title = stringResource(R.string.about_website),
                        summary = "miniwindow.jiushuin.com",
                        icon = Icons.Rounded.Language,
                        showChevron = true,
                        onClick = { openExternalUrl(context, WEBSITE_URL) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = stringResource(R.string.about_developer),
                        summary = "github.com/JiuShuIn",
                        icon = Icons.Rounded.Person,
                        showChevron = true,
                        onClick = { openExternalUrl(context, DEVELOPER_GITHUB_URL) }
                    )
                    SettingsDivider()
                    SettingNavRow(
                        title = stringResource(R.string.about_repository),
                        summary = "github.com/JiuShuIn/MiniWindow",
                        icon = Icons.Rounded.Code,
                        showChevron = true,
                        onClick = { openExternalUrl(context, REPO_URL) }
                    )
                }
            }
            item("version") {
                SettingsGroup(stringResource(R.string.about_group_version)) {
                    SettingInfoRow(
                        stringResource(R.string.about_app_version),
                        "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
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
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    CompactSwitchRow(
                        title = stringResource(R.string.about_auto_check_update),
                        subtitle = stringResource(R.string.about_auto_check_update_subtitle),
                        checked = state.autoCheckUpdate,
                        onCheckedChange = state::updateAutoCheckUpdate
                    )
                    BlurExpansion(visible = state.autoCheckUpdate) {
                        Column {
                            SettingsDivider(insetStart = BlurLayout.rowInset)
                            CompactSwitchRow(
                                title = stringResource(R.string.about_auto_download_update),
                                subtitle = stringResource(R.string.about_auto_download_update_subtitle),
                                checked = state.autoDownloadUpdate,
                                onCheckedChange = state::updateAutoDownloadUpdate
                            )
                        }
                    }
                    SettingsDivider(insetStart = BlurLayout.rowInset)
                    UpdateActionBlock(
                        updateState = state.updateState,
                        installing = state.installingUpdate,
                        onCheck = state::checkForUpdatesManually,
                        onDownload = state::downloadAvailableUpdate,
                        onCancelDownload = state::cancelUpdateDownload,
                        onInstall = {
                            state.installDownloadedUpdate(context) { result ->
                                val message = when (result) {
                                    InstallLaunchResult.LAUNCHED -> return@installDownloadedUpdate
                                    InstallLaunchResult.PERMISSION_REQUIRED -> R.string.about_update_install_permission
                                    InstallLaunchResult.FILE_MISSING -> R.string.about_update_file_missing
                                    InstallLaunchResult.FAILED -> R.string.about_update_install_failed
                                }
                                onFeedback(context.getString(message))
                            }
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
private fun UpdateActionBlock(
    updateState: UpdateUiState,
    installing: Boolean,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = BlurLayout.rowInset, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (updateState) {
            UpdateUiState.Idle -> {
                Button(onClick = onCheck, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_check_update), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.UpToDate -> {
                Text(
                    stringResource(R.string.about_update_up_to_date, updateState.currentVersion),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onCheck, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_check_update), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.Checking -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_checking_update), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.Available -> {
                Text(
                    stringResource(R.string.about_update_available, updateState.release.displayTag),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_download_update), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.Downloading -> {
                val progress = updateState.progress
                val sizeSummary = if (updateState.totalBytes > 0L) {
                    "${formatBytes(updateState.downloadedBytes)} / ${formatBytes(updateState.totalBytes)}"
                } else {
                    formatBytes(updateState.downloadedBytes)
                }
                val percentText = progress?.let { "${(it * 100f).toInt()}% · $sizeSummary" } ?: sizeSummary
                Text(
                    stringResource(R.string.about_downloading_update, updateState.release.displayTag, percentText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                OutlinedButton(onClick = onCancelDownload, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_cancel_download), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.ReadyToInstall -> {
                Text(
                    stringResource(R.string.about_update_ready, updateState.release.displayTag),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Button(onClick = onInstall, enabled = !installing, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.about_install_update), maxLines = 1, softWrap = false)
                }
            }
            is UpdateUiState.Failed -> {
                val messageRes = when (updateState.error) {
                    UpdateError.CHECK_FAILED -> R.string.about_update_error_check
                    UpdateError.NO_APK_ASSET -> R.string.about_update_error_no_apk
                    UpdateError.DOWNLOAD_FAILED -> R.string.about_update_error_download
                    UpdateError.INVALID_APK -> R.string.about_update_error_invalid_apk
                    UpdateError.INSTALL_FAILED -> R.string.about_update_install_failed
                }
                Text(
                    stringResource(messageRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = BlurColors.semantic.danger,
                )
                val canRetryDownload = updateState.release != null &&
                    updateState.error != UpdateError.CHECK_FAILED &&
                    updateState.error != UpdateError.NO_APK_ASSET
                Button(
                    onClick = if (canRetryDownload) onDownload else onCheck,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(if (canRetryDownload) R.string.about_retry_download else R.string.about_check_update),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb) else "${(bytes / 1024L).coerceAtLeast(1L)} KB"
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
