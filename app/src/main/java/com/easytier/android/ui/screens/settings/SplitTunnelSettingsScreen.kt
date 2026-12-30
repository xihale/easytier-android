package com.easytier.android.ui.screens.settings

import android.content.ClipData
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.SkeletonAppRow
import com.easytier.android.ui.components.SkeletonBox
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val labelLower: String = label.lowercase(),
    val packageNameLower: String = packageName.lowercase(),
)

internal data class SplitTunnelCopySource(
    val id: String,
    val title: String,
    val mode: SplitTunnelMode,
    val apps: Set<String>,
    val isGlobal: Boolean = false,
)

private data class SplitTunnelModeOptionMeta(
    val mode: SplitTunnelMode,
    val titleRes: Int,
    val descRes: Int,
    val shortDescRes: Int,
    val tagKey: String,
)

private val SPLIT_TUNNEL_MODES =
    listOf(
        SplitTunnelModeOptionMeta(
            mode = SplitTunnelMode.Off,
            titleRes = R.string.split_tunnel_mode_off,
            descRes = R.string.split_tunnel_mode_off_desc,
            shortDescRes = R.string.split_tunnel_mode_off_desc,
            tagKey = "off",
        ),
        SplitTunnelModeOptionMeta(
            mode = SplitTunnelMode.Exclude,
            titleRes = R.string.split_tunnel_mode_exclude,
            descRes = R.string.split_tunnel_mode_exclude_desc,
            shortDescRes = R.string.split_tunnel_mode_exclude_short_desc,
            tagKey = "exclude",
        ),
        SplitTunnelModeOptionMeta(
            mode = SplitTunnelMode.Include,
            titleRes = R.string.split_tunnel_mode_include,
            descRes = R.string.split_tunnel_mode_include_desc,
            shortDescRes = R.string.split_tunnel_mode_include_short_desc,
            tagKey = "include",
        ),
    )

@Composable
internal fun SplitTunnelVpnOffBanner(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
        exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
    ) {
        Surface(
            modifier =
                modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = stringResource(R.string.split_tunnel_vpn_off_banner),
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
internal fun SplitTunnelModeSelector(
    mode: SplitTunnelMode?,
    allowUseGlobalDefault: Boolean,
    globalDefaultSummary: String? = null,
    useShortDescriptions: Boolean = false,
    onSelectMode: (SplitTunnelMode?) -> Unit,
) {
    if (allowUseGlobalDefault) {
        SplitTunnelModeOptionRow(
            title = stringResource(R.string.split_tunnel_mode_global),
            subtitle = globalDefaultSummary?.takeIf { it.isNotBlank() },
            selected = mode == null,
            radioTag = "split_tunnel_mode_radio_global",
            onClick = { onSelectMode(null) },
        )
    }
    SPLIT_TUNNEL_MODES.forEach { option ->
        SplitTunnelModeOptionRow(
            title = stringResource(option.titleRes),
            subtitle = stringResource(if (useShortDescriptions) option.shortDescRes else option.descRes),
            selected = mode == option.mode,
            radioTag = "split_tunnel_mode_radio_${option.tagKey}",
            onClick = { onSelectMode(option.mode) },
        )
    }
}

@Composable
private fun SplitTunnelModeOptionRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    radioTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.testTag(radioTag),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun formatSplitTunnelSummary(
    mode: SplitTunnelMode,
    appCount: Int,
): String =
    when (mode) {
        SplitTunnelMode.Off -> {
            stringResource(R.string.settings_split_tunnel_summary_off)
        }

        SplitTunnelMode.Exclude -> {
            pluralStringResource(R.plurals.settings_split_tunnel_summary_exclude, appCount, appCount)
        }

        SplitTunnelMode.Include -> {
            if (appCount == 0) {
                stringResource(R.string.settings_split_tunnel_summary_include_empty)
            } else {
                pluralStringResource(R.plurals.settings_split_tunnel_summary_include, appCount, appCount)
            }
        }
    }

/** 分应用代理设置页：配置全局默认模式（关闭 / 排除 / 仅代理）并搜索勾选已安装应用。 */
@Composable
fun SplitTunnelSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    val s by vm.settings.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()

    val copySources =
        remember(networks) {
            networks.mapNotNull { net ->
                val override = net.splitTunnelOverride
                if (override != null && override.mode != SplitTunnelMode.Off && override.apps.isNotEmpty()) {
                    SplitTunnelCopySource(
                        id = net.id,
                        title = net.config.networkName,
                        mode = override.mode,
                        apps = override.apps,
                    )
                } else {
                    null
                }
            }
        }

    SplitTunnelPicker(
        title = stringResource(R.string.settings_split_tunnel),
        mode = s.splitTunnelMode,
        selectedApps = s.splitTunnelApps,
        allowUseGlobalDefault = false,
        globalDefaultSummary = null,
        vpnEnabled = s.enableVpn,
        isVpnServiceRunning = serviceRunning,
        onSelectMode = { selectedMode ->
            if (selectedMode != null) {
                vm.setSplitTunnelMode(selectedMode)
            }
        },
        onToggleApp = vm::toggleSplitTunnelApp,
        onClearApps = { vm.setSplitTunnelApps(emptySet()) },
        onRestoreApps = vm::setSplitTunnelApps,
        onReplaceApps = vm::setSplitTunnelApps,
        copySources = copySources,
        onBack = onBack,
    )
}

/**
 * 可复用的分应用代理选择器，供全局设置页与单网络编辑页共用。
 * 当 [allowUseGlobalDefault] 为 true 时，[mode] == null 表示「跟随全局默认」。
 */
@Composable
internal fun SplitTunnelPicker(
    title: String,
    mode: SplitTunnelMode?,
    selectedApps: Set<String>,
    allowUseGlobalDefault: Boolean = false,
    globalDefaultSummary: String? = null,
    vpnEnabled: Boolean = true,
    isVpnServiceRunning: Boolean = false,
    onSelectMode: (SplitTunnelMode?) -> Unit,
    onToggleApp: (String) -> Unit,
    onClearApps: () -> Unit,
    onRestoreApps: ((Set<String>) -> Unit)? = null,
    onReplaceApps: ((Set<String>) -> Unit)? = onRestoreApps,
    copySources: List<SplitTunnelCopySource> = emptyList(),
    onBack: () -> Unit,
    installedAppsLoader: suspend (Context) -> List<InstalledAppItem> = ::loadInstalledApps,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>?>(null) }
    var sortPriorityPackages by remember { mutableStateOf(selectedApps) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var showCopySourceSheet by remember { mutableStateOf(false) }
    val iconCache = remember { LruCache<String, ImageBitmap>(120) }

    LaunchedEffect(mode) {
        sortPriorityPackages = selectedApps
    }

    LaunchedEffect(context, installedAppsLoader) {
        installedApps = installedAppsLoader(context)
    }

    val displayedSelectedCount =
        remember(selectedApps, installedApps) {
            countInstalledSelectedApps(
                selectedPackages = selectedApps,
                installedApps = installedApps,
            )
        }

    val filteredApps =
        remember(installedApps, searchQuery, showSystemApps, sortPriorityPackages, selectedApps) {
            val all = installedApps ?: return@remember emptyList()
            filterAndSortInstalledApps(
                apps = all,
                query = searchQuery,
                showSystemApps = showSystemApps,
                selectedPackages = sortPriorityPackages,
                presorted = true,
                alwaysVisiblePackages = selectedApps + sortPriorityPackages,
            )
        }

    fun maybeNotifyLiveRebuild() {
        if (!vpnEnabled || !isVpnServiceRunning) return
        if (snackbarHostState.currentSnackbarData != null) return
        scope.launch {
            snackbarHostState.showSnackbar(
                message = resources.getString(R.string.split_tunnel_live_rebuild_notice),
                duration = SnackbarDuration.Short,
            )
        }
    }

    fun handleSelectMode(nextMode: SplitTunnelMode?) {
        if (nextMode == mode) return
        onSelectMode(nextMode)
        maybeNotifyLiveRebuild()
    }

    fun handleToggleApp(packageName: String) {
        onToggleApp(packageName)
        maybeNotifyLiveRebuild()
    }

    val allVisibleSelected =
        remember(filteredApps, selectedApps) {
            filteredApps.isNotEmpty() && filteredApps.all { it.packageName in selectedApps }
        }

    fun formatBulkSnackbarMessage(baseMessage: String): String =
        if (vpnEnabled && isVpnServiceRunning) {
            resources.getString(R.string.split_tunnel_bulk_live_rebuild_format, baseMessage)
        } else {
            baseMessage
        }

    suspend fun showBulkActionSnackbar(
        baseMessage: String,
        onUndo: (() -> Unit)? = null,
    ) {
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            snackbarHostState.showSnackbar(
                message = formatBulkSnackbarMessage(baseMessage),
                actionLabel =
                    if (onUndo != null) {
                        resources.getString(R.string.common_undo)
                    } else {
                        null
                    },
                duration = SnackbarDuration.Long,
            )
        if (result == SnackbarResult.ActionPerformed) {
            onUndo?.invoke()
        }
    }

    fun handleToggleAllVisible() {
        val replaceApps = onReplaceApps ?: return
        if (filteredApps.isEmpty()) return
        val previousApps = selectedApps
        val visiblePackages = filteredApps.mapTo(HashSet(filteredApps.size)) { it.packageName }
        val deselecting = allVisibleSelected
        val nextApps =
            if (deselecting) {
                selectedApps - visiblePackages
            } else {
                selectedApps + visiblePackages
            }
        val affectedCount =
            if (deselecting) {
                (previousApps - nextApps).size
            } else {
                (nextApps - previousApps).size
            }
        replaceApps(nextApps)
        val message =
            resources.getQuantityString(
                if (deselecting) {
                    R.plurals.split_tunnel_deselected_visible_snackbar
                } else {
                    R.plurals.split_tunnel_selected_visible_snackbar
                },
                affectedCount,
                affectedCount,
            )
        scope.launch {
            showBulkActionSnackbar(
                baseMessage = message,
                onUndo = {
                    sortPriorityPackages = previousApps
                    replaceApps(previousApps)
                },
            )
        }
    }

    fun handleCopyPackages() {
        if (selectedApps.isEmpty()) return
        val text = formatSplitTunnelPackages(selectedApps)
        val count = selectedApps.size
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("split_tunnel_packages", text)))
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = resources.getQuantityString(R.plurals.split_tunnel_copied_snackbar, count, count),
                duration = SnackbarDuration.Short,
            )
        }
    }

    fun handlePastePackages() {
        val replaceApps = onReplaceApps ?: return
        val currentInstalled = installedApps ?: return
        scope.launch {
            val clipData = clipboard.getClipEntry()?.clipData
            val clipText =
                if (clipData != null && clipData.itemCount > 0) {
                    clipData
                        .getItemAt(0)
                        .coerceToText(context)
                        ?.toString()
                        .orEmpty()
                } else {
                    ""
                }
            val parsed = parseSplitTunnelPackages(clipText)
            if (parsed.valid.isEmpty()) {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = resources.getString(R.string.split_tunnel_paste_empty_snackbar),
                    duration = SnackbarDuration.Short,
                )
                return@launch
            }
            val matchResult =
                matchInstalledPackages(
                    parsedPackages = parsed.valid,
                    installedApps = currentInstalled,
                    selfPackageName = context.packageName,
                )
            if (matchResult.matched.isEmpty()) {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = resources.getString(R.string.split_tunnel_paste_none_installed_snackbar),
                    duration = SnackbarDuration.Short,
                )
                return@launch
            }
            val previousApps = selectedApps
            sortPriorityPackages = matchResult.matched
            replaceApps(matchResult.matched)
            val matchedCount = matchResult.matched.size
            val totalSkipped = matchResult.skippedCount + parsed.invalidCount
            val message =
                if (totalSkipped > 0) {
                    resources.getQuantityString(
                        R.plurals.split_tunnel_pasted_with_skipped_snackbar,
                        matchedCount,
                        matchedCount,
                        totalSkipped,
                    )
                } else {
                    resources.getQuantityString(
                        R.plurals.split_tunnel_pasted_snackbar,
                        matchedCount,
                        matchedCount,
                    )
                }
            showBulkActionSnackbar(
                baseMessage = message,
                onUndo = {
                    sortPriorityPackages = previousApps
                    replaceApps(previousApps)
                },
            )
        }
    }

    fun handleApplyCopySource(source: SplitTunnelCopySource) {
        val replaceApps = onReplaceApps ?: return
        val previousMode = mode
        val previousApps = selectedApps
        val currentInstalled = installedApps
        val nextApps =
            if (currentInstalled != null) {
                matchInstalledPackages(
                    parsedPackages = source.apps,
                    installedApps = currentInstalled,
                    selfPackageName = context.packageName,
                ).matched
            } else {
                source.apps - context.packageName
            }
        if (source.mode != previousMode) {
            onSelectMode(source.mode)
        }
        sortPriorityPackages = nextApps
        replaceApps(nextApps)
        scope.launch {
            showBulkActionSnackbar(
                baseMessage = resources.getString(R.string.split_tunnel_copied_from_network_snackbar, source.title),
                onUndo = {
                    if (source.mode != previousMode) {
                        onSelectMode(previousMode)
                    }
                    sortPriorityPackages = previousApps
                    replaceApps(previousApps)
                },
            )
        }
    }

    fun handleClearApps() {
        val previousApps = selectedApps
        onClearApps()
        scope.launch {
            showBulkActionSnackbar(
                baseMessage = resources.getString(R.string.split_tunnel_cleared_snackbar),
                onUndo = onRestoreApps?.let { restore -> { restore(previousApps) } },
            )
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { AppSnackbarHost(snackbarHostState) },
        topBar = {
            BackTopBar(
                title = title,
                onBack = onBack,
            ) {
                if (mode != null && mode != SplitTunnelMode.Off) {
                    if (selectedApps.isNotEmpty()) {
                        TextButton(onClick = ::handleClearApps) {
                            Text(stringResource(R.string.split_tunnel_clear))
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { overflowMenuExpanded = true },
                            modifier = Modifier.testTag("split_tunnel_more_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.split_tunnel_more_options),
                            )
                        }
                        DropdownMenu(
                            expanded = overflowMenuExpanded,
                            onDismissRequest = { overflowMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (allVisibleSelected) {
                                                R.string.split_tunnel_deselect_all_visible
                                            } else {
                                                R.string.split_tunnel_select_all_visible
                                            },
                                        ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (allVisibleSelected) AppIcons.Deselect else AppIcons.SelectAll,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                enabled = filteredApps.isNotEmpty() && onReplaceApps != null,
                                onClick = {
                                    overflowMenuExpanded = false
                                    handleToggleAllVisible()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.split_tunnel_copy_packages)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                enabled = selectedApps.isNotEmpty(),
                                onClick = {
                                    overflowMenuExpanded = false
                                    handleCopyPackages()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.split_tunnel_paste_packages)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.ContentPaste,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                enabled = installedApps != null && onReplaceApps != null,
                                onClick = {
                                    overflowMenuExpanded = false
                                    handlePastePackages()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.split_tunnel_copy_from_network)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.FileCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                enabled = copySources.isNotEmpty() && onReplaceApps != null,
                                onClick = {
                                    overflowMenuExpanded = false
                                    showCopySourceSheet = true
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            item(key = "vpn_off_banner") {
                SplitTunnelVpnOffBanner(visible = !vpnEnabled)
            }

            item(key = "mode_header") {
                SectionHeader(
                    title = stringResource(R.string.split_tunnel_mode_section),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "mode_selector") {
                GroupedSection {
                    SplitTunnelModeSelector(
                        mode = mode,
                        allowUseGlobalDefault = allowUseGlobalDefault,
                        globalDefaultSummary = globalDefaultSummary,
                        onSelectMode = ::handleSelectMode,
                    )
                }
            }

            if (mode == null) {
                item(key = "global_hint") {
                    Text(
                        text =
                            stringResource(
                                R.string.split_tunnel_mode_global_hint,
                                globalDefaultSummary ?: stringResource(R.string.settings_split_tunnel_summary_off),
                            ),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                    )
                }
            } else if (mode == SplitTunnelMode.Off) {
                item(key = "off_hint") {
                    Text(
                        text = stringResource(R.string.split_tunnel_off_hint),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                    )
                }
            } else {
                item(key = "include_empty_warning") {
                    AnimatedVisibility(
                        visible = mode == SplitTunnelMode.Include && selectedApps.isEmpty(),
                        enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
                        exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                    ) {
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                text = stringResource(R.string.split_tunnel_include_empty_warn),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }

                item(key = "search_and_filter") {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 16.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppSearchField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                        )
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.split_tunnel_selected_count,
                                        displayedSelectedCount,
                                    ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilterChip(
                                selected = showSystemApps,
                                onClick = { showSystemApps = !showSystemApps },
                                label = { Text(stringResource(R.string.split_tunnel_show_system)) },
                                leadingIcon =
                                    if (showSystemApps) {
                                        {
                                            Icon(
                                                imageVector = AppIcons.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                }

                when {
                    installedApps == null -> {
                        val nameFractions = listOf(0.38f, 0.52f, 0.44f, 0.34f, 0.48f, 0.40f, 0.56f, 0.36f)
                        val packageFractions = listOf(0.68f, 0.76f, 0.58f, 0.72f, 0.62f, 0.80f, 0.64f, 0.70f)
                        items(count = 8, key = { idx -> "loading_app_$idx" }) { idx ->
                            SkeletonAppRow(
                                nameFraction = nameFractions[idx],
                                packageFraction = packageFractions[idx],
                            )
                        }
                    }

                    filteredApps.isEmpty() -> {
                        item(key = "empty") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                EmptyState(
                                    icon = Icons.Filled.Search,
                                    title = stringResource(R.string.split_tunnel_empty_title),
                                    hint =
                                        stringResource(
                                            if (showSystemApps) {
                                                R.string.split_tunnel_empty_hint_with_system
                                            } else {
                                                R.string.split_tunnel_empty_hint
                                            },
                                        ),
                                )
                            }
                        }
                    }

                    else -> {
                        items(
                            items = filteredApps,
                            key = { it.packageName },
                        ) { app ->
                            val isSelected = app.packageName in selectedApps
                            Column(modifier = Modifier.animateItem()) {
                                InstalledAppRow(
                                    app = app,
                                    selected = isSelected,
                                    iconCache = iconCache,
                                    onToggle = { handleToggleApp(app.packageName) },
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCopySourceSheet) {
        SplitTunnelCopySourceSheet(
            sources = copySources,
            onSelectSource = { source ->
                showCopySourceSheet = false
                handleApplyCopySource(source)
            },
            onDismiss = { showCopySourceSheet = false },
        )
    }
}

@Composable
private fun SplitTunnelCopySourceSheet(
    sources: List<SplitTunnelCopySource>,
    onSelectSource: (SplitTunnelCopySource) -> Unit,
    onDismiss: () -> Unit,
) {
    AppModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.split_tunnel_copy_from_network),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Text(
                text = stringResource(R.string.split_tunnel_copy_from_network_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
            ) {
                sources.forEachIndexed { index, source ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelectSource(source) }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = source.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatSplitTunnelSummary(source.mode, source.apps.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val textState = rememberTextFieldState(initialText = query)
    val currentQuery by rememberUpdatedState(query)
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)

    LaunchedEffect(query) {
        if (textState.text.toString() != query) {
            textState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(textState) {
        snapshotFlow { textState.text.toString() }.collect { text ->
            if (text != currentQuery) {
                currentOnQueryChange(text)
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 0.dp, bottom = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.split_tunnel_search_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    state = textState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    onKeyboardAction = { keyboard?.hide() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.common_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun InstalledAppRow(
    app: InstalledAppItem,
    selected: Boolean,
    iconCache: LruCache<String, ImageBitmap>,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val iconSizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val iconBitmap by produceState<ImageBitmap?>(
        initialValue = iconCache.get(app.packageName),
        key1 = app.packageName,
    ) {
        if (value != null) return@produceState
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching {
                    val drawable = context.packageManager.getApplicationIcon(app.packageName)
                    drawable.toBitmap(width = iconSizePx, height = iconSizePx).asImageBitmap()
                }.getOrNull()
            }
        if (loaded != null) {
            iconCache.put(app.packageName, loaded)
            value = loaded
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = selected,
                        role = Role.Checkbox,
                        onValueChange = { next ->
                            haptics.toggle(next)
                            onToggle()
                        },
                    ).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                SkeletonBox(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(10.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (app.isSystemApp) {
                        PillBadge(
                            text = stringResource(R.string.split_tunnel_system_badge),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Checkbox(checked = selected, onCheckedChange = null)
        }
    }
}

internal suspend fun loadInstalledApps(context: Context): List<InstalledAppItem> {
    val rawItems =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val selfPkg = context.packageName
            runCatching {
                getInstalledApplicationsCompat(pm)
                    .mapNotNull { info ->
                        if (info.packageName == selfPkg) return@mapNotNull null
                        val label =
                            runCatching { pm.getApplicationLabel(info).toString() }
                                .getOrNull()
                                ?.takeIf(String::isNotBlank)
                                ?: info.packageName
                        val isSystem =
                            (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        InstalledAppItem(
                            packageName = info.packageName,
                            label = label,
                            isSystemApp = isSystem,
                        )
                    }
            }.getOrDefault(emptyList())
        }
    if (rawItems.isEmpty()) return emptyList()
    return withContext(Dispatchers.Default) {
        rawItems
            .distinctBy { it.packageName }
            .sortedWith(compareBy<InstalledAppItem> { it.labelLower }.thenBy { it.packageName })
    }
}

internal suspend fun loadInstalledAppsForPackages(
    context: Context,
    packageNames: Collection<String>,
): List<InstalledAppItem> {
    if (packageNames.isEmpty()) return emptyList()
    return withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val seen = HashSet<String>(packageNames.size)
        buildList(packageNames.size) {
            for (pkg in packageNames) {
                if (pkg == selfPkg || !seen.add(pkg)) continue
                val info =
                    try {
                        getApplicationInfoCompat(pm, pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                        continue
                    } catch (e: RuntimeException) {
                        if (e is CancellationException) throw e
                        continue
                    }
                val label =
                    runCatching { pm.getApplicationLabel(info).toString() }
                        .getOrNull()
                        ?.takeIf(String::isNotBlank)
                        ?: pkg
                val isSystem =
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                add(
                    InstalledAppItem(
                        packageName = pkg,
                        label = label,
                        isSystemApp = isSystem,
                    ),
                )
            }
        }
    }
}

private fun getInstalledApplicationsCompat(pm: PackageManager): List<ApplicationInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(0)
    }

private fun getApplicationInfoCompat(
    pm: PackageManager,
    packageName: String,
): ApplicationInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(packageName, 0)
    }

internal fun countInstalledSelectedApps(
    selectedPackages: Set<String>,
    installedApps: List<InstalledAppItem>?,
): Int {
    if (installedApps == null) return selectedPackages.size
    if (selectedPackages.isEmpty() || installedApps.isEmpty()) return 0
    val installedNames = installedApps.mapTo(HashSet(installedApps.size)) { it.packageName }
    return selectedPackages.count { it in installedNames }
}

internal fun filterAndSortInstalledApps(
    apps: List<InstalledAppItem>,
    query: String,
    showSystemApps: Boolean,
    selectedPackages: Set<String>,
    presorted: Boolean = false,
    alwaysVisiblePackages: Set<String> = selectedPackages,
): List<InstalledAppItem> {
    val needle = query.trim().lowercase()
    if (presorted) {
        val selected = ArrayList<InstalledAppItem>(selectedPackages.size.coerceAtMost(apps.size))
        val unselected = ArrayList<InstalledAppItem>(apps.size)
        for (app in apps) {
            val isSelected = app.packageName in selectedPackages
            val isAlwaysVisible = isSelected || app.packageName in alwaysVisiblePackages
            if (!showSystemApps && app.isSystemApp && !isAlwaysVisible) continue
            if (needle.isNotEmpty() && !app.labelLower.contains(needle) && !app.packageNameLower.contains(needle)) {
                continue
            }
            if (isSelected) {
                selected.add(app)
            } else {
                unselected.add(app)
            }
        }
        if (selected.isEmpty()) return unselected
        if (unselected.isEmpty()) return selected
        selected.addAll(unselected)
        return selected
    }
    return apps
        .asSequence()
        .filter { app ->
            showSystemApps ||
                !app.isSystemApp ||
                app.packageName in selectedPackages ||
                app.packageName in alwaysVisiblePackages
        }.filter { app ->
            needle.isEmpty() ||
                app.labelLower.contains(needle) ||
                app.packageNameLower.contains(needle)
        }.sortedWith(
            compareByDescending<InstalledAppItem> { it.packageName in selectedPackages }
                .thenBy { it.labelLower }
                .thenBy { it.packageName },
        ).toList()
}
