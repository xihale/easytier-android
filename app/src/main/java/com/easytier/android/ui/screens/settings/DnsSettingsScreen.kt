package com.easytier.android.ui.screens.settings

import android.content.res.Resources
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedListItemSurface
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.ListItemEditDialog
import com.easytier.android.ui.components.appSecondaryIconTint
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.CustomHosts
import com.easytier.android.util.DnsServers
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DNS_QUICK_PREFIXES = listOf("tls://", "https://", "udp://", "tcp://")

internal sealed interface MagicDnsStatus {
    data object NoEnabledNetworks : MagicDnsStatus

    data class Inactive(
        val enabledNetworkCount: Int,
        val singleEnabledNetworkId: String?,
    ) : MagicDnsStatus

    data class Partial(
        val activeCount: Int,
        val enabledNetworkCount: Int,
        val singleUncoveredNetworkId: String?,
    ) : MagicDnsStatus

    data class Active(
        val activeCount: Int,
        val enabledNetworkCount: Int,
    ) : MagicDnsStatus
}

internal fun deriveMagicDnsStatus(networks: List<SavedNetwork>): MagicDnsStatus {
    val enabledNetworks = networks.filter { it.enabled }
    if (enabledNetworks.isEmpty()) {
        return MagicDnsStatus.NoEnabledNetworks
    }
    val uncoveredNetworks = enabledNetworks.filterNot { it.config.enableMagicDns }
    val activeCount = enabledNetworks.size - uncoveredNetworks.size
    return when {
        activeCount == 0 -> {
            MagicDnsStatus.Inactive(
                enabledNetworkCount = enabledNetworks.size,
                singleEnabledNetworkId = enabledNetworks.singleOrNull()?.id,
            )
        }

        activeCount < enabledNetworks.size -> {
            MagicDnsStatus.Partial(
                activeCount = activeCount,
                enabledNetworkCount = enabledNetworks.size,
                singleUncoveredNetworkId = uncoveredNetworks.singleOrNull()?.id,
            )
        }

        else -> {
            MagicDnsStatus.Active(
                activeCount = activeCount,
                enabledNetworkCount = enabledNetworks.size,
            )
        }
    }
}

/**
 * DNS 与 Hosts 独立设置页（DESIGN.md v3）：
 * - 极简无分割线：服务器列表与快捷操作分别收纳于 16dp 圆角扁平容器，无描边、无阴影、无行间分割线。
 * - 服务器行仅保留左侧拖拽排序手柄 + 中间等宽 DNS 地址 + 右侧轻量编辑/删除图标，不展示协议胶囊标签。
 */
@Composable
fun DnsSettingsScreen(
    onBack: () -> Unit,
    onOpenNetworkEditor: (String) -> Unit = {},
    onOpenNetworks: () -> Unit = {},
    networksFlow: Flow<List<SavedNetwork>>? = null,
) {
    val vm: SettingsViewModel = viewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val resolvedNetworksFlow =
        networksFlow ?: remember {
            EasyTierApp
                .get()
                .container.networksRepository.networks
        }
    val networks by resolvedNetworksFlow.collectAsStateWithLifecycle(initialValue = null)
    val magicDnsStatus = remember(networks) { networks?.let(::deriveMagicDnsStatus) }
    DnsSettingsContent(
        dnsServers = settings.dnsServers,
        onSetDnsServers = vm::setDnsServers,
        onResetDnsServers = vm::resetDnsServers,
        customHosts = settings.customHosts,
        onSetCustomHosts = vm::setCustomHosts,
        magicDnsStatus = magicDnsStatus,
        onOpenNetworkEditor = onOpenNetworkEditor,
        onOpenNetworks = onOpenNetworks,
        onBack = onBack,
    )
}

@Composable
internal fun DnsSettingsContent(
    dnsServers: List<String>,
    onSetDnsServers: (List<String>) -> Unit,
    onResetDnsServers: () -> Unit,
    onBack: () -> Unit,
    customHosts: List<String> = emptyList(),
    onSetCustomHosts: (List<String>) -> Unit = {},
    magicDnsStatus: MagicDnsStatus? = null,
    onOpenNetworkEditor: (String) -> Unit = {},
    onOpenNetworks: () -> Unit = {},
    batchParseDispatcher: CoroutineDispatcher = Dispatchers.Default,
    dialogProperties: DialogProperties = DialogProperties(),
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current

    val defaultRowHeightPx = remember(density) { with(density) { 52.dp.roundToPx() } }

    var showAddDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var showAddHostDialog by remember { mutableStateOf(false) }
    var editingHostIndex by remember { mutableStateOf<Int?>(null) }
    var showBatchHostsDialog by remember { mutableStateOf(false) }

    // 拖拽本地快照：拖动期间即时换位，松手后再一次性持久化到 ViewModel
    var localServers by remember { mutableStateOf(dnsServers) }
    var draggingServer by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableMapOf<String, Int>() }

    LaunchedEffect(dnsServers, draggingServer) {
        if (draggingServer == null) {
            localServers = dnsServers
        }
    }

    val currentServersState = rememberUpdatedState(localServers)
    val persistedServersState = rememberUpdatedState(dnsServers)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { AppSnackbarHost(snackbar) },
        // 外层（MainActivity 的）Scaffold 已处理系统栏/底栏 inset，这里清零杜绝双重 pad
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.dns_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .imePadding(),
            contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
            userScrollEnabled = draggingServer == null,
        ) {
            if (magicDnsStatus != null) {
                item(key = "magic_dns_status_banner", contentType = "magic_dns_status_banner") {
                    Column(Modifier.fillMaxWidth()) {
                        MagicDnsStatusBanner(
                            status = magicDnsStatus,
                            onOpenNetworkEditor = onOpenNetworkEditor,
                            onOpenNetworks = onOpenNetworks,
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }

            item(key = "dns_servers_section", contentType = "dns_servers_section") {
                Column(Modifier.fillMaxWidth()) {
                    // 组 1：上游 DNS 服务器列表（扁平 16dp 圆角容器，零描边、零阴影、零分割线）
                    GroupedSection(
                        modifier = Modifier.animateContentSize(animationSpec = tween(durationMillis = 200)),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        if (localServers.isEmpty()) {
                            Text(
                                text = stringResource(R.string.dns_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                            )
                        } else {
                            localServers.forEachIndexed { index, server ->
                                key(server) {
                                    val isDragging = draggingServer == server
                                    val dragModifier =
                                        Modifier
                                            .pointerInput(server) {
                                                detectDragGestures(
                                                    onDragStart = {
                                                        draggingServer = server
                                                        dragOffsetY = 0f
                                                        haptics.heavy()
                                                    },
                                                    onDrag = { change, dragAmount ->
                                                        change.consume()
                                                        dragOffsetY += dragAmount.y
                                                        val list = currentServersState.value
                                                        val fromIndex = list.indexOf(server)
                                                        if (fromIndex == -1) return@detectDragGestures

                                                        if (fromIndex < list.lastIndex) {
                                                            val nextItem = list[fromIndex + 1]
                                                            val nextHeight = rowHeights[nextItem] ?: defaultRowHeightPx
                                                            if (dragOffsetY > nextHeight * 0.5f) {
                                                                val updated = list.toMutableList()
                                                                updated[fromIndex] = nextItem
                                                                updated[fromIndex + 1] = server
                                                                localServers = updated
                                                                dragOffsetY -= nextHeight
                                                                haptics.toggle(true)
                                                                return@detectDragGestures
                                                            }
                                                        }

                                                        if (fromIndex > 0) {
                                                            val prevItem = list[fromIndex - 1]
                                                            val prevHeight = rowHeights[prevItem] ?: defaultRowHeightPx
                                                            if (dragOffsetY < -prevHeight * 0.5f) {
                                                                val updated = list.toMutableList()
                                                                updated[fromIndex] = prevItem
                                                                updated[fromIndex - 1] = server
                                                                localServers = updated
                                                                dragOffsetY += prevHeight
                                                                haptics.toggle(true)
                                                            }
                                                        }
                                                    },
                                                    onDragEnd = {
                                                        val finalOrder = currentServersState.value
                                                        draggingServer = null
                                                        dragOffsetY = 0f
                                                        if (finalOrder != persistedServersState.value) {
                                                            onSetDnsServers(finalOrder)
                                                        }
                                                    },
                                                    onDragCancel = {
                                                        val finalOrder = currentServersState.value
                                                        draggingServer = null
                                                        dragOffsetY = 0f
                                                        if (finalOrder != persistedServersState.value) {
                                                            onSetDnsServers(finalOrder)
                                                        }
                                                    },
                                                )
                                            }

                                    ServerRow(
                                        server = server,
                                        isDragging = isDragging,
                                        dragOffsetYProvider = { dragOffsetY },
                                        dragHandleModifier = dragModifier,
                                        onMeasured = { height -> rowHeights[server] = height },
                                        onEdit = { editingIndex = index },
                                        onDelete = {
                                            val previousServers = currentServersState.value
                                            val next = previousServers - server
                                            localServers = next
                                            onSetDnsServers(next)
                                            scope.launch {
                                                snackbar.currentSnackbarData?.dismiss()
                                                val snackResult =
                                                    snackbar.showSnackbar(
                                                        message = resources.getString(R.string.dns_deleted_snackbar, server),
                                                        actionLabel = resources.getString(R.string.common_undo),
                                                        duration = SnackbarDuration.Long,
                                                    )
                                                if (snackResult == SnackbarResult.ActionPerformed) {
                                                    localServers = previousServers
                                                    onSetDnsServers(previousServers)
                                                }
                                            }
                                        },
                                        onMoveUp =
                                            if (index > 0) {
                                                {
                                                    val list = currentServersState.value
                                                    val fromIndex = list.indexOf(server)
                                                    if (fromIndex > 0) {
                                                        val updated = list.toMutableList()
                                                        updated[fromIndex] = list[fromIndex - 1]
                                                        updated[fromIndex - 1] = server
                                                        localServers = updated
                                                        onSetDnsServers(updated)
                                                        haptics.toggle(true)
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                        onMoveDown =
                                            if (index < localServers.lastIndex) {
                                                {
                                                    val list = currentServersState.value
                                                    val fromIndex = list.indexOf(server)
                                                    if (fromIndex in 0 until list.lastIndex) {
                                                        val updated = list.toMutableList()
                                                        updated[fromIndex] = list[fromIndex + 1]
                                                        updated[fromIndex + 1] = server
                                                        localServers = updated
                                                        onSetDnsServers(updated)
                                                        haptics.toggle(true)
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }

            item(key = "dns_actions_section", contentType = "dns_actions_section") {
                Column(Modifier.fillMaxWidth()) {
                    // 组 2：快捷操作容器（独立扁平 16dp 圆角容器，零描边、零阴影、零分割线）
                    GroupedSection(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable { showAddDialog = true }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.dns_add_server),
                                style =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 0.sp,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        val canResetToDefaults = dnsServers != DnsServers.DEFAULT_SERVERS
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable(enabled = canResetToDefaults) {
                                        val previousServers = currentServersState.value
                                        haptics.toggle(false)
                                        localServers = DnsServers.DEFAULT_SERVERS
                                        onResetDnsServers()
                                        scope.launch {
                                            snackbar.currentSnackbarData?.dismiss()
                                            val snackResult =
                                                snackbar.showSnackbar(
                                                    message = resources.getString(R.string.dns_reset_done),
                                                    actionLabel = resources.getString(R.string.common_undo),
                                                    duration = SnackbarDuration.Long,
                                                )
                                            if (snackResult == SnackbarResult.ActionPerformed) {
                                                localServers = previousServers
                                                onSetDnsServers(previousServers)
                                            }
                                        }
                                    }.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.dns_reset_default),
                                style =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp,
                                    ),
                                color =
                                    if (canResetToDefaults) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    },
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.dns_hint),
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                    )

                    // 预置快捷添加：点按加入，再点移除（开关式），已加入的带选中态与 ✓
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    ) {
                        DnsServers.PRESETS.forEach { (url, labelRes) ->
                            val added = url in dnsServers
                            val label = stringResource(labelRes)
                            InputChip(
                                selected = added,
                                onClick = {
                                    haptics.toggle(!added)
                                    onSetDnsServers(
                                        if (added) dnsServers - url else dnsServers + url,
                                    )
                                },
                                label = { Text(label) },
                                leadingIcon =
                                    if (added) {
                                        {
                                            Icon(
                                                AppIcons.Check,
                                                stringResource(R.string.dns_preset_added_cd, label),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }

                    Spacer(Modifier.height(24.dp))

                    // 组 3：自定义 Hosts（标准 hosts 语法，Magic DNS 核心侧精确匹配）
                    Text(
                        text = stringResource(R.string.hosts_section_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }

            if (customHosts.isEmpty()) {
                item(key = "hosts_empty", contentType = "hosts_empty") {
                    GroupedListItemSurface(
                        isFirst = true,
                        isLast = true,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Text(
                            text = stringResource(R.string.hosts_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                        )
                    }
                }
            } else {
                val lastHostIndex = customHosts.lastIndex
                itemsIndexed(
                    items = customHosts,
                    key = { index, entry -> "host_${index}_$entry" },
                    contentType = { _, _ -> "host_row" },
                ) { index, entry ->
                    GroupedListItemSurface(
                        isFirst = index == 0,
                        isLast = index == lastHostIndex,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        HostRow(
                            entry = entry,
                            onEdit = { editingHostIndex = index },
                            onDelete = {
                                val previousHosts = customHosts
                                onSetCustomHosts(customHosts.filterIndexed { i, _ -> i != index })
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val snackResult =
                                        snackbar.showSnackbar(
                                            message = resources.getString(R.string.hosts_deleted_snackbar, entry),
                                            actionLabel = resources.getString(R.string.common_undo),
                                            duration = SnackbarDuration.Long,
                                        )
                                    if (snackResult == SnackbarResult.ActionPerformed) {
                                        onSetCustomHosts(previousHosts)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            item(key = "hosts_actions_section", contentType = "hosts_actions_section") {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(12.dp))

                    GroupedSection(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable { showAddHostDialog = true }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.hosts_add_entry),
                                style =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 0.sp,
                                    ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable { showBatchHostsDialog = true }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.hosts_batch_edit),
                                style =
                                    MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp,
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.hosts_hint),
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
                    )
                }
            }
        }

        val dnsDupMsg = stringResource(R.string.dns_dup_snack)
        val dnsInvalidMsg = stringResource(R.string.dns_invalid_snack)
        val dnsFieldLabel = stringResource(R.string.dns_add)
        val dnsDialogTitleStyle =
            MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
            )

        if (showAddDialog) {
            ListItemEditDialog(
                title = stringResource(R.string.dns_add_server),
                label = dnsFieldLabel,
                initialValue = "",
                placeholder = DnsServers.DEFAULT_SERVER,
                quickPrefixes = DNS_QUICK_PREFIXES,
                monospace = true,
                existingItems = dnsServers,
                editingIndex = -1,
                validator = { value -> if (!DnsServers.isValid(value)) dnsInvalidMsg else null },
                onDismiss = { showAddDialog = false },
                onConfirm = { newUrl ->
                    onSetDnsServers(dnsServers + newUrl)
                    showAddDialog = false
                },
                duplicateError = dnsDupMsg,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                titleStyle = dnsDialogTitleStyle,
                fieldSpacing = 12.dp,
                textFieldShape = RoundedCornerShape(12.dp),
                placeholderFontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                properties = dialogProperties,
            )
        }

        val activeIndex = editingIndex
        if (activeIndex != null && activeIndex in dnsServers.indices) {
            ListItemEditDialog(
                title = stringResource(R.string.dns_edit_title),
                label = dnsFieldLabel,
                initialValue = dnsServers[activeIndex],
                placeholder = DnsServers.DEFAULT_SERVER,
                quickPrefixes = DNS_QUICK_PREFIXES,
                monospace = true,
                existingItems = dnsServers,
                editingIndex = activeIndex,
                validator = { value -> if (!DnsServers.isValid(value)) dnsInvalidMsg else null },
                onDismiss = { editingIndex = null },
                onConfirm = { newUrl ->
                    onSetDnsServers(
                        dnsServers.toMutableList().apply { set(activeIndex, newUrl) },
                    )
                    editingIndex = null
                },
                duplicateError = dnsDupMsg,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                titleStyle = dnsDialogTitleStyle,
                fieldSpacing = 12.dp,
                textFieldShape = RoundedCornerShape(12.dp),
                placeholderFontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                properties = dialogProperties,
            )
        }

        val hostsInvalidMsg = stringResource(R.string.hosts_invalid_snack)
        val hostsDupMsg = stringResource(R.string.dns_dup_snack)
        val hostsFieldLabel = stringResource(R.string.hosts_entry_label)
        val hostNormalizeKey: (String) -> String = remember { { CustomHosts.canonicalKey(it) ?: it.trim() } }

        if (showAddHostDialog) {
            ListItemEditDialog(
                title = stringResource(R.string.hosts_add_entry),
                label = hostsFieldLabel,
                initialValue = "",
                placeholder = CustomHosts.PLACEHOLDER_ENTRY,
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = customHosts,
                editingIndex = -1,
                validator = { value -> if (!CustomHosts.isValidLine(value)) hostsInvalidMsg else null },
                onDismiss = { showAddHostDialog = false },
                onConfirm = { newEntry ->
                    onSetCustomHosts(customHosts + newEntry.trim())
                    showAddHostDialog = false
                },
                duplicateError = hostsDupMsg,
                normalizeKey = hostNormalizeKey,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                titleStyle = dnsDialogTitleStyle,
                fieldSpacing = 12.dp,
                textFieldShape = RoundedCornerShape(12.dp),
                placeholderFontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                properties = dialogProperties,
            )
        }

        val activeHostIndex = editingHostIndex
        if (activeHostIndex != null && activeHostIndex in customHosts.indices) {
            ListItemEditDialog(
                title = stringResource(R.string.hosts_edit_title),
                label = hostsFieldLabel,
                initialValue = customHosts[activeHostIndex],
                placeholder = CustomHosts.PLACEHOLDER_ENTRY,
                quickPrefixes = emptyList(),
                monospace = true,
                existingItems = customHosts,
                editingIndex = activeHostIndex,
                validator = { value -> if (!CustomHosts.isValidLine(value)) hostsInvalidMsg else null },
                onDismiss = { editingHostIndex = null },
                onConfirm = { newEntry ->
                    onSetCustomHosts(
                        customHosts.toMutableList().apply { set(activeHostIndex, newEntry.trim()) },
                    )
                    editingHostIndex = null
                },
                duplicateError = hostsDupMsg,
                normalizeKey = hostNormalizeKey,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
                titleStyle = dnsDialogTitleStyle,
                fieldSpacing = 12.dp,
                textFieldShape = RoundedCornerShape(12.dp),
                placeholderFontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                properties = dialogProperties,
            )
        }

        if (showBatchHostsDialog) {
            BatchHostsEditDialog(
                initialText = customHosts.joinToString("\n"),
                onDismiss = { showBatchHostsDialog = false },
                parseDispatcher = batchParseDispatcher,
                properties = dialogProperties,
                onConfirm = { result ->
                    val previousHosts = customHosts
                    onSetCustomHosts(result.entries)
                    showBatchHostsDialog = false
                    if (previousHosts.isNotEmpty() && result.entries.isEmpty()) {
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val snackResult =
                                snackbar.showSnackbar(
                                    message = resources.getString(R.string.hosts_cleared_snackbar),
                                    actionLabel = resources.getString(R.string.common_undo),
                                    duration = SnackbarDuration.Long,
                                )
                            if (snackResult == SnackbarResult.ActionPerformed) {
                                onSetCustomHosts(previousHosts)
                            }
                        }
                    } else if (result.skippedCommentCount > 0 || result.skippedDuplicateCount > 0) {
                        val skippedMessage =
                            formatHostsBatchSkippedMessage(
                                resources = resources,
                                skippedCommentCount = result.skippedCommentCount,
                                skippedDuplicateCount = result.skippedDuplicateCount,
                            )
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(
                                message = skippedMessage,
                                duration = SnackbarDuration.Short,
                            )
                        }
                    }
                },
            )
        }
    }
}

internal fun formatHostsBatchSkippedMessage(
    resources: Resources,
    skippedCommentCount: Int,
    skippedDuplicateCount: Int,
): String =
    when {
        skippedCommentCount > 0 && skippedDuplicateCount > 0 -> {
            val commentPart =
                resources.getQuantityString(
                    R.plurals.hosts_batch_comment_lines,
                    skippedCommentCount,
                    skippedCommentCount,
                )
            val duplicatePart =
                resources.getQuantityString(
                    R.plurals.hosts_batch_duplicate_entries,
                    skippedDuplicateCount,
                    skippedDuplicateCount,
                )
            resources.getString(
                R.string.hosts_batch_skipped_comments_and_duplicates,
                commentPart,
                duplicatePart,
            )
        }

        skippedCommentCount > 0 -> {
            resources.getQuantityString(
                R.plurals.hosts_batch_skipped_comments,
                skippedCommentCount,
                skippedCommentCount,
            )
        }

        else -> {
            resources.getQuantityString(
                R.plurals.hosts_batch_skipped_duplicates,
                skippedDuplicateCount,
                skippedDuplicateCount,
            )
        }
    }

/**
 * 上游行（极简无协议标签）：
 * 左侧拖拽手柄（支持上下拖动调整优先级）+ 中间等宽 DNS 地址 + 右侧轻量编辑与删除图标。
 */
@Composable
internal fun ServerRow(
    server: String,
    isDragging: Boolean,
    dragOffsetYProvider: () -> Float,
    onMeasured: (Int) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    dragHandleModifier: Modifier = Modifier,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val deleteLabel = stringResource(R.string.common_delete_item, server)
    val editLabel = stringResource(R.string.common_edit_item, server)
    val moveUpLabel = stringResource(R.string.dns_a11y_move_up)
    val moveDownLabel = stringResource(R.string.dns_a11y_move_down)
    val secondaryIconTint = appSecondaryIconTint()
    val reorderActions =
        if (isDragging) {
            emptyList()
        } else {
            buildList {
                if (onMoveUp != null) {
                    add(
                        CustomAccessibilityAction(moveUpLabel) {
                            onMoveUp()
                            true
                        },
                    )
                }
                if (onMoveDown != null) {
                    add(
                        CustomAccessibilityAction(moveDownLabel) {
                            onMoveDown()
                            true
                        },
                    )
                }
            }
        }
    val rowBg by animateColorAsState(
        targetValue =
            if (isDragging) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                Color.Transparent
            },
        animationSpec = tween(durationMillis = 120),
        label = "dnsRowDragBg",
    )
    val rowElevation = if (isDragging) 6.dp else 0.dp
    val rowShape = RoundedCornerShape(12.dp)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .zIndex(if (isDragging) 1f else 0f)
                .onSizeChanged { onMeasured(it.height) }
                .graphicsLayer {
                    translationY = if (isDragging) dragOffsetYProvider() else 0f
                    scaleX = if (isDragging) 1.015f else 1f
                    scaleY = if (isDragging) 1.015f else 1f
                },
        shape = rowShape,
        color = rowBg,
        tonalElevation = 0.dp,
        shadowElevation = rowElevation,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(rowShape)
                    .clickable(enabled = !isDragging, onClickLabel = editLabel, onClick = onEdit)
                    .then(
                        if (reorderActions.isNotEmpty()) {
                            Modifier.semantics { customActions = reorderActions }
                        } else {
                            Modifier
                        },
                    ).padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier =
                    dragHandleModifier
                        .size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DragIndicatorIcon,
                    contentDescription = stringResource(R.string.dns_drag_reorder_cd),
                    tint =
                        if (isDragging) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            secondaryIconTint
                        },
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = server,
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp, horizontal = 4.dp),
            )

            IconButton(
                onClick = onEdit,
                enabled = !isDragging,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = editLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(16.dp),
                )
            }

            IconButton(
                onClick = onDelete,
                enabled = !isDragging,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = deleteLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 自定义 Hosts 单行条目：极简无分割线，仅保留等宽文本 + 编辑/删除按钮。
 */
@Composable
private fun HostRow(
    entry: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val editLabel = stringResource(R.string.common_edit_item, entry)
    val deleteLabel = stringResource(R.string.common_delete_item, entry)
    val secondaryIconTint = appSecondaryIconTint()
    val rowShape = RoundedCornerShape(12.dp)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = rowShape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(rowShape)
                    .clickable(onClickLabel = editLabel, onClick = onEdit)
                    .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry,
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
            )

            IconButton(
                onClick = onEdit,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = editLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(16.dp),
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = deleteLabel,
                    tint = secondaryIconTint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun BatchHostsEditDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onConfirm: (CustomHosts.BatchParseResult) -> Unit,
    parseDispatcher: CoroutineDispatcher = Dispatchers.Default,
    properties: DialogProperties = DialogProperties(),
) {
    var text by remember { mutableStateOf(initialText) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val currentOnConfirm by rememberUpdatedState(onConfirm)

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = properties.withGlobalSecurePolicy(),
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        title = {
            GlobalSecureWindowEffect()
            Text(
                text = stringResource(R.string.hosts_batch_edit),
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.sp,
                    ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.hosts_batch_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        errorText = null
                    },
                    placeholder = {
                        Text(
                            text = CustomHosts.PLACEHOLDER_ENTRY,
                            fontFamily = FontFamily.Monospace,
                        )
                    },
                    isError = errorText != null,
                    supportingText =
                        errorText?.let { msg ->
                            { Text(msg) }
                        },
                    textStyle =
                        MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    minLines = 6,
                    maxLines = 12,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSaving,
                onClick = {
                    if (isSaving) return@TextButton
                    isSaving = true
                    val snapshot = text
                    scope.launch {
                        try {
                            val result = withContext(parseDispatcher) { CustomHosts.parseBatch(snapshot) }
                            if (result.invalidLines.isNotEmpty()) {
                                val (lineNo, content) = result.invalidLines.first()
                                errorText =
                                    if (result.invalidLines.size == 1) {
                                        resources.getString(R.string.hosts_batch_invalid_line, lineNo, content)
                                    } else {
                                        resources.getString(
                                            R.string.hosts_batch_invalid_lines,
                                            lineNo,
                                            content,
                                            result.invalidLines.size - 1,
                                        )
                                    }
                            } else {
                                currentOnConfirm(result)
                            }
                        } finally {
                            isSaving = false
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
internal fun MagicDnsStatusBanner(
    status: MagicDnsStatus,
    onOpenNetworkEditor: (String) -> Unit,
    onOpenNetworks: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val isWarning = status !is MagicDnsStatus.Active
    val containerColor =
        if (isWarning) {
            statusColors.warningContainer
        } else {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        }
    val titleColor =
        if (isWarning) {
            statusColors.onWarningContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val bodyColor =
        if (isWarning) {
            statusColors.onWarningContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val iconTint =
        if (isWarning) {
            statusColors.warning
        } else {
            MaterialTheme.colorScheme.primary
        }

    val title =
        when (status) {
            is MagicDnsStatus.Active -> stringResource(R.string.dns_magic_status_active_title)

            is MagicDnsStatus.Partial -> stringResource(R.string.dns_magic_status_partial_title)

            MagicDnsStatus.NoEnabledNetworks,
            is MagicDnsStatus.Inactive,
            -> stringResource(R.string.dns_magic_status_inactive_title)
        }
    val body =
        when (status) {
            MagicDnsStatus.NoEnabledNetworks -> {
                stringResource(R.string.dns_magic_status_no_enabled_body)
            }

            is MagicDnsStatus.Inactive -> {
                stringResource(R.string.dns_magic_status_inactive_body)
            }

            is MagicDnsStatus.Partial -> {
                stringResource(
                    R.string.dns_magic_status_partial_body,
                    status.activeCount,
                    status.enabledNetworkCount,
                )
            }

            is MagicDnsStatus.Active -> {
                pluralStringResource(
                    R.plurals.dns_magic_status_active_body,
                    status.enabledNetworkCount,
                    status.activeCount,
                    status.enabledNetworkCount,
                )
            }
        }
    val actionLabel: String?
    val onAction: (() -> Unit)?
    when (status) {
        MagicDnsStatus.NoEnabledNetworks -> {
            actionLabel = stringResource(R.string.dns_magic_status_action_open_networks)
            onAction = onOpenNetworks
        }

        is MagicDnsStatus.Inactive -> {
            if (status.singleEnabledNetworkId != null) {
                actionLabel = stringResource(R.string.dns_magic_status_action_enable)
                onAction = { onOpenNetworkEditor(status.singleEnabledNetworkId) }
            } else {
                actionLabel = stringResource(R.string.dns_magic_status_action_open_networks)
                onAction = onOpenNetworks
            }
        }

        is MagicDnsStatus.Partial -> {
            if (status.singleUncoveredNetworkId != null) {
                actionLabel = stringResource(R.string.dns_magic_status_action_enable)
                onAction = { onOpenNetworkEditor(status.singleUncoveredNetworkId) }
            } else {
                actionLabel = stringResource(R.string.dns_magic_status_action_open_networks)
                onAction = onOpenNetworks
            }
        }

        is MagicDnsStatus.Active -> {
            actionLabel = null
            onAction = null
        }
    }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (isWarning) Icons.Filled.Warning else AppIcons.Check,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                        ),
                    color = titleColor,
                )
            }
            Text(
                text = body,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        lineHeight = 18.sp,
                        letterSpacing = 0.sp,
                    ),
                color = bodyColor,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = titleColor),
                ) {
                    Text(
                        text = actionLabel,
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.sp,
                            ),
                    )
                }
            }
        }
    }
}

/**
 * 官方 Material `drag_indicator` 24px 路径数据（项目仅依赖 material-icons-core，未引入 extended）。
 */
private val DragIndicatorIcon: ImageVector by lazy {
    ImageVector
        .Builder(
            name = "DragIndicator",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData =
                PathParser()
                    .parsePathString(
                        "M11 18c0 1.1-.9 2-2 2s-2-.9-2-2 .9-2 2-2 2 .9 2 2zm-2-8c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0-6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm6 4c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z",
                    ).toNodes(),
            fill = SolidColor(Color.Black),
        ).build()
}
