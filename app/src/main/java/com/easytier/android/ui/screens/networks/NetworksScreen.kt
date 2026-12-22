package com.easytier.android.ui.screens.networks

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.components.TomlImportDialog
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.Format
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 首页 ViewModel：网络列表 + 运行状态 + 服务开关状态。 */
class NetworksViewModel(val container: AppContainer) : ViewModel() {

    val networks = container.networksRepository.networks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val states = container.engine.states

    /** 服务（引擎 + TUN）开关状态。 */
    val serviceRunning = container.vpnController.serviceRunning

    /** 当前物理底层网络是否可用。 */
    val isNetworkAvailable = container.vpnController.isNetworkAvailable

    /** 异步启动/连接异常事件流。 */
    val serviceErrors = container.vpnController.serviceErrors

    /** 勾选/取消勾选网络：持久化 + 服务运行中同步引擎。 */
    fun setEnabled(network: SavedNetwork, enabled: Boolean) =
        viewModelScope.launch {
            container.networksRepository.save(
                network.copy(enabled = enabled, updatedAt = System.currentTimeMillis()),
            )
            container.vpnController.onEnabledChanged(network, enabled)
        }

    /** 启动服务（引擎 + 勾选网络）；没有勾选的网络时报错并不启动。 */
    fun startService(enabledNetworks: List<SavedNetwork>): String? =
        container.vpnController.startService(enabledNetworks).exceptionOrNull()?.message

    /** 停止服务（引擎 + TUN 全停）。 */
    fun stopService() = container.vpnController.stopService()

    fun delete(network: SavedNetwork) =
        viewModelScope.launch {
            container.vpnController.stopNetwork(network)
            container.networksRepository.delete(network.id)
        }
}

/**
 * 网络（首页）：Calm Instrument 分组清单。
 * 顶栏大标题「网络」+「导入/导出」入口 + 扁平服务面板 + 单一零分割线网络分组列表。
 */
@Composable
fun NetworksScreen(
    container: AppContainer,
    onCreateNetwork: () -> Unit,
    onEditNetwork: (String) -> Unit,
    onOpenStatus: () -> Unit,
    onOpenTomlIo: (() -> Unit)? = null,
) {
    val vm: NetworksViewModel = viewModel { NetworksViewModel(container) }
    val networks by vm.networks.collectAsStateWithLifecycle()
    val states by vm.states.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = rememberHaptics()
    var pendingDelete by remember { mutableStateOf<SavedNetwork?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }

    val isNetworkAvailable by vm.isNetworkAvailable.collectAsStateWithLifecycle()

    fun showSnack(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    val openTomlIoOrFallback = {
        if (onOpenTomlIo != null) {
            onOpenTomlIo()
        } else {
            showImportDialog = true
        }
    }

    LaunchedEffect(Unit) {
        vm.serviceErrors.collect { message ->
            haptics.reject()
            snackbar.showSnackbar(message)
        }
    }

    // VPN 关闭（仅引擎模式）时无需系统 VPN 权限
    val enableVpn by remember(container) {
        container.settingsRepository.settings.map { it.enableVpn }
    }.collectAsStateWithLifecycle(initialValue = true)

    // 开启服务（引擎）前先确保 VPN 已授权；授权通过后再真正启动
    val startServiceWithPermission = rememberWithVpnPermission(enabled = enableVpn) {
        vm.startService(networks.filter { it.enabled })?.let {
            haptics.reject()
            showSnack(it)
        }
    }

    // ---- 服务级聚合状态 ----
    val activeCount = remember(states) {
        states.values.count { it is InstanceState.Running || it is InstanceState.Starting }
    }
    val enabledCount = remember(networks) {
        networks.count { it.enabled }
    }
    val runningInfos = remember(states, networks) {
        networks.mapNotNull { n ->
            (states[n.config.networkName] as? InstanceState.Running)?.let { n to it.info }
        }
    }
    val rxTotal = remember(runningInfos) {
        runningInfos.sumOf { (_, info) ->
            info.peers.sumOf { p -> p.conns.sumOf { c -> c.stats?.rxBytesLong ?: 0L } }
        }
    }
    val txTotal = remember(runningInfos) {
        runningInfos.sumOf { (_, info) ->
            info.peers.sumOf { p -> p.conns.sumOf { c -> c.stats?.txBytesLong ?: 0L } }
        }
    }
    val nodeCount = remember(runningInfos) {
        if (runningInfos.isEmpty()) {
            0
        } else {
            val seen = HashSet<Long>()
            for ((_, info) in runningInfos) {
                for (peer in info.peers) {
                    seen.add(peer.peerId)
                }
            }
            seen.size + 1 // 含本机节点，对齐官方客户端口径
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        ) {
            item(key = "page_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.nav_networks),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    TextButton(
                        onClick = openTomlIoOrFallback,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "导入/导出",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            item(key = "hero") {
                val requiresNetwork = remember(networks) {
                    networks.any { it.enabled && it.config.networkingMethod != NetworkingMethod.Standalone }
                }
                val offlineWarning = serviceRunning && !isNetworkAvailable && requiresNetwork
                ServiceHeroCard(
                    running = serviceRunning,
                    statusText = when {
                        !serviceRunning && enabledCount == 0 ->
                            stringResource(R.string.networks_hero_not_running_no_selection)
                        !serviceRunning ->
                            stringResource(R.string.networks_hero_not_running, enabledCount)
                        offlineWarning ->
                            stringResource(R.string.networks_hero_offline)
                        else ->
                            stringResource(R.string.networks_hero_running, activeCount, networks.size)
                    },
                    headline = when {
                        runningInfos.isEmpty() -> null
                        runningInfos.size == 1 ->
                            runningInfos[0].second.myNodeInfo?.virtualIpv4?.toIpString()
                        else -> stringResource(R.string.networks_hero_multi_running, runningInfos.size)
                    },
                    // 箭头方向由 Hero 卡内图标表达，字符串不再带 ↑/↓ 前缀避免双重箭头
                    stats = if (!serviceRunning || runningInfos.isEmpty()) emptyList() else buildList {
                        add(stringResource(R.string.networks_hero_nodes, nodeCount))
                        add(Format.bytes(txTotal))
                        add(Format.bytes(rxTotal))
                    },
                    offlineWarning = offlineWarning,
                    onToggle = { on ->
                        if (on) {
                            startServiceWithPermission()
                        } else {
                            vm.stopService()
                        }
                    },
                    onClick = onOpenStatus,
                )
                Spacer(Modifier.height(20.dp))
            }

            item(key = "header") {
                SectionHeader(stringResource(R.string.networks_mine))
                Spacer(Modifier.height(8.dp))
            }

            if (networks.isEmpty()) {
                item(key = "empty") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        EmptyState(
                            icon = AppIcons.CloudOff,
                            title = stringResource(R.string.networks_empty_title),
                            hint = stringResource(R.string.networks_empty_hint),
                        )
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = openTomlIoOrFallback) {
                            Icon(AppIcons.Upload, null, Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.networks_import_toml),
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            } else {
                item(key = "networks_group") {
                    GroupedSection(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        networks.forEach { network ->
                            key(network.id) {
                                NetworkRow(
                                    network = network,
                                    state = states[network.config.networkName],
                                    onToggleEnabled = { on -> vm.setEnabled(network, on) },
                                    onEdit = { onEditNetwork(network.id) },
                                    onDelete = { pendingDelete = network },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 左滑删除需确认，误滑可撤销（不落库）
        pendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                shape = MaterialTheme.shapes.large,
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
                title = {
                    Text(
                        text = stringResource(R.string.networks_delete_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.networks_delete_message, target.config.networkName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingDelete = null
                            vm.delete(target)
                            showSnack(context.getString(R.string.networks_deleted, target.config.networkName))
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.common_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) {
                        Text(
                            text = stringResource(R.string.common_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        }

        // 唯一悬浮元素：56dp 圆形 primary FAB
        FloatingActionButton(
            onClick = onCreateNetwork,
            shape = CircleShape,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .size(56.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(R.string.networks_new),
            )
        }

        // 首页直接导入为新建网络（onOpenTomlIo 未接入时的回退弹窗）
        if (showImportDialog) {
            TomlImportDialog(
                initialText = "",
                onDismiss = { showImportDialog = false },
                onImported = { cfg ->
                    showImportDialog = false
                    if (networks.any { it.config.networkName == cfg.networkName }) {
                        haptics.reject()
                        showSnack(context.getString(R.string.networks_import_dup, cfg.networkName))
                    } else {
                        scope.launch {
                            container.networksRepository.save(NetworksRepository.newNetwork(cfg))
                            showSnack(context.getString(R.string.networks_imported, cfg.networkName))
                        }
                    }
                },
            )
        }

        AppSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * 分组网络行：Things 3 圆形勾选框 + 名称与等宽状态/IP 副标题 + 轻巧右箭头。
 * 右滑编辑，左滑删除；无背景方块图标，无行间分割线。
 */
@Composable
private fun NetworkRow(
    network: SavedNetwork,
    state: InstanceState?,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val isConnecting = state is InstanceState.Running &&
        network.config.networkingMethod != NetworkingMethod.Standalone &&
        state.info.peers.isEmpty() &&
        state.info.routes.isEmpty() &&
        state.info.myNodeInfo?.virtualIpv4 == null
    val haptics = rememberHaptics()
    val editAction = stringResource(R.string.networks_a11y_edit)
    val deleteAction = stringResource(R.string.networks_a11y_delete)
    val swipeEditLabel = stringResource(R.string.networks_a11y_swipe_edit)
    val swipeDeleteLabel = stringResource(R.string.networks_a11y_swipe_delete)

    val runningIp = (state as? InstanceState.Running)?.info?.myNodeInfo?.virtualIpv4?.toIpString()
    val runningIpText = runningIp?.let { stringResource(R.string.networks_state_running_ip, it) }
    val rawSubtitleColor = when {
        isConnecting -> statusColors.warning
        state is InstanceState.Running -> statusColors.success
        state is InstanceState.Starting -> statusColors.warning
        state is InstanceState.Error -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val subtitleColor by animateColorAsState(
        targetValue = rawSubtitleColor,
        animationSpec = tween(durationMillis = 250),
        label = "networkRowSubtitleColor",
    )
    val subtitleAnnotated = when {
        isConnecting -> buildAnnotatedString { append(stringResource(R.string.state_connecting)) }
        state is InstanceState.Running && runningIp != null && runningIpText != null -> {
            buildAnnotatedString {
                val ipStart = runningIpText.indexOf(runningIp)
                if (ipStart >= 0) {
                    append(runningIpText.substring(0, ipStart))
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    ) {
                        append(runningIp)
                    }
                    append(runningIpText.substring(ipStart + runningIp.length))
                } else {
                    append(runningIpText)
                }
            }
        }
        state is InstanceState.Running -> buildAnnotatedString { append(stringResource(R.string.networks_state_running)) }
        state is InstanceState.Starting -> buildAnnotatedString { append(stringResource(R.string.state_starting)) }
        state is InstanceState.Error -> buildAnnotatedString { append(state.message) }
        else -> buildAnnotatedString { append(stringResource(network.config.networkingMethod.labelRes)) }
    }

    val currentOnEdit by rememberUpdatedState(onEdit)
    val currentOnDelete by rememberUpdatedState(onDelete)
    // 确认阈值即触发动作；返回 false 表示不停留在 dismissed，松手自动回弹
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            when (v) {
                SwipeToDismissBoxValue.StartToEnd -> { currentOnEdit(); false }
                SwipeToDismissBoxValue.EndToStart -> { currentOnDelete(); false }
                else -> false
            }
        },
    )
    LaunchedEffect(dismissState) {
        snapshotFlow { dismissState.targetValue }
            .filter { it != SwipeToDismissBoxValue.Settled }
            .collect { haptics.heavy() }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(editAction) { onEdit(); true },
                    CustomAccessibilityAction(deleteAction) { onDelete(); true },
                )
            },
    ) {
        SwipeToDismissBox(
            state = dismissState,
            backgroundContent = {
                val direction = dismissState.dismissDirection
                val armed = dismissState.targetValue != SwipeToDismissBoxValue.Settled
                val iconScale by animateFloatAsState(
                    targetValue = if (armed) 1.15f else 0.88f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                    label = "swipeIconScale",
                )
                val bgColor = when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                    SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                    SwipeToDismissBoxValue.Settled -> Color.Transparent
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(bgColor)
                        .padding(horizontal = 22.dp),
                    contentAlignment = when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
                        SwipeToDismissBoxValue.Settled -> Alignment.Center
                    },
                ) {
                    when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = swipeEditLabel,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.scale(iconScale),
                        )
                        SwipeToDismissBoxValue.EndToStart -> Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = swipeDeleteLabel,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.scale(iconScale),
                        )
                        SwipeToDismissBoxValue.Settled -> Unit
                    }
                }
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .clickable(onClick = onEdit)
                    .heightIn(min = 68.dp)
                    .padding(start = 6.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundCheckbox(
                    checked = network.enabled,
                    onCheckedChange = onToggleEnabled,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp, end = 8.dp),
                ) {
                    Text(
                        text = network.config.networkName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitleAnnotated,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = if (state is InstanceState.Error) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * 自绘圆形勾选框（Things 3 风格）：22dp 圆，48dp 触控热区。
 * 未选：1.5dp outline 描边透明底；选中：primary 实心 + 白色 14dp 对勾，弹性缩放反馈。
 */
@Composable
private fun RoundCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    val fillColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = tween(durationMillis = 150),
        label = "roundCheckboxFill",
    )
    val strokeColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        animationSpec = tween(durationMillis = 150),
        label = "roundCheckboxStroke",
    )
    Box(
        modifier
            .size(48.dp)
            .then(
                if (onCheckedChange != null) {
                    Modifier.toggleable(
                        value = checked,
                        role = Role.Checkbox,
                        onValueChange = {
                            haptics.toggle(it)
                            onCheckedChange(it)
                        },
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .background(fillColor, CircleShape)
                .border(1.5.dp, strokeColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = checked,
                enter = scaleIn(
                    spring(
                        dampingRatio = 0.65f,
                        stiffness = 500f,
                    ),
                ) + fadeIn(tween(120)),
                exit = scaleOut(tween(110)) + fadeOut(tween(90)),
            ) {
                Icon(
                    Icons.Filled.Check,
                    null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
