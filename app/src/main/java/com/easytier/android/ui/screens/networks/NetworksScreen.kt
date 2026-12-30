package com.easytier.android.ui.screens.networks

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.AppCard
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedListItemSurface
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.ServiceHeroCard
import com.easytier.android.ui.components.SkeletonBox
import com.easytier.android.ui.components.appSecondaryIconTint
import com.easytier.android.ui.components.dpadFocusRing
import com.easytier.android.ui.components.rememberFirstStartNotificationRequester
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberProxyModeEnabledFeedback
import com.easytier.android.ui.components.rememberSkeletonPulseColor
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.screens.status.ExitNodeEffectiveStatus
import com.easytier.android.ui.screens.status.ExitNodeInlineToggleButton
import com.easytier.android.ui.screens.status.ExitNodeMutationResult
import com.easytier.android.ui.screens.status.ExitNodeStatusBadge
import com.easytier.android.ui.screens.status.ExitNodeStopHostingButton
import com.easytier.android.ui.screens.status.PendingKeyTracker
import com.easytier.android.ui.screens.status.applyExitNodeSelection
import com.easytier.android.ui.screens.status.applyRunAsExitNode
import com.easytier.android.ui.screens.status.exitNodePendingKey
import com.easytier.android.ui.screens.status.toErrorMessage
import com.easytier.android.ui.screens.toml.IMPORT_DOCUMENT_MIME_TYPES
import com.easytier.android.ui.screens.toml.LocalConfigImportPipeline
import com.easytier.android.ui.screens.toml.LocalConfigImportResult
import com.easytier.android.ui.screens.toml.TomlQrScannerDialog
import com.easytier.android.ui.screens.toml.localConfigImportErrorMessage
import com.easytier.android.ui.screens.toml.suggestUniqueNetworkName
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.Format
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.hasCameraHardware
import com.easytier.android.util.launchOpenDocumentSafely
import com.easytier.android.util.rememberIsTelevisionDevice
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DirectImportReviewReason {
    ParseError,
    Warnings,
    DuplicateName,
}

internal sealed interface DirectImportOutcome {
    data class Saved(
        val network: SavedNetwork,
    ) : DirectImportOutcome

    data class NeedsReview(
        val rawToml: String,
        val reason: DirectImportReviewReason,
    ) : DirectImportOutcome
}

internal suspend fun directImportToml(
    rawToml: String,
    networksRepository: NetworksRepository,
    parseDispatcher: CoroutineDispatcher = Dispatchers.Default,
): DirectImportOutcome {
    val parsed =
        withContext(parseDispatcher) {
            TomlImporter.parseWithWarnings(rawToml.trim())
        }
    val output =
        parsed.getOrElse {
            return DirectImportOutcome.NeedsReview(rawToml, DirectImportReviewReason.ParseError)
        }
    if (output.warnings.isNotEmpty()) {
        return DirectImportOutcome.NeedsReview(rawToml, DirectImportReviewReason.Warnings)
    }
    val normalizedName =
        output.config.networkName
            .trim()
            .ifBlank { "default" }
    val existing = networksRepository.getAll()
    if (existing.any { it.config.networkName.trim() == normalizedName }) {
        return DirectImportOutcome.NeedsReview(rawToml, DirectImportReviewReason.DuplicateName)
    }
    val saved = NetworksRepository.newNetwork(output.config.copy(networkName = normalizedName))
    networksRepository.save(saved)
    return DirectImportOutcome.Saved(saved)
}

internal fun buildDuplicatedNetwork(
    source: SavedNetwork,
    existingNetworks: List<SavedNetwork>,
): SavedNetwork {
    val existingNames = existingNetworks.map { it.config.networkName.trim() }.toSet()
    val baseName =
        source.config.networkName
            .trim()
            .ifBlank { "default" }
    val uniqueName = suggestUniqueNetworkName("$baseName-copy", existingNames)
    return NetworksRepository
        .newNetwork(
            source.config.copy(
                instanceId = null,
                networkName = uniqueName,
            ),
        ).copy(
            enabled = false,
            splitTunnelOverride = source.splitTunnelOverride,
        )
}

/** 首页 ViewModel：网络列表 + 投影状态 + 服务开关状态。 */
class NetworksViewModel(
    val container: AppContainer,
    private val reloadNetwork: suspend (SavedNetwork) -> Result<Unit> = { updated ->
        container.vpnController.startNetworkAndAwait(updated)
    },
) : ViewModel() {
    val networksState: StateFlow<NetworksListState> =
        container.networksRepository.networks
            .map<List<SavedNetwork>, NetworksListState> { NetworksListState.Loaded(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NetworksListState.Loading)

    /** Hero 卡片聚合指标（后台线程计算，仅汇总结果变化时发射）。 */
    val heroSummary: StateFlow<NetworksHeroSummary> =
        combine(
            container.networksRepository.networks,
            container.engine.states,
            ::computeNetworksHeroSummary,
        ).flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NetworksHeroSummary())

    /** 按 network.id 投影的行级状态（稳态流量跳动时不发射，避免列表行无效重组）。 */
    val rowStatuses: StateFlow<Map<String, NetworkRowStatus>> =
        combine(
            container.networksRepository.networks,
            container.engine.topologyStates,
            ::projectNetworkRowStatuses,
        ).flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val sortMode: StateFlow<NetworkSortMode> =
        container.settingsRepository.settings
            .map { it.networksSortMode }
            .distinctUntilChanged()
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                container.settingsRepository.initialSettings().networksSortMode,
            )

    /** 过滤并排序后的网络列表（在 Dispatchers.Default 上计算，避免阻塞主线程）。 */
    val displayedNetworksState: StateFlow<NetworksListState> =
        combine(
            container.networksRepository.networks,
            container.settingsRepository.settings
                .map { it.networksSortMode }
                .distinctUntilChanged(),
            rowStatuses,
            _searchQuery,
        ) { networks, activeSortMode, statuses, query ->
            NetworksListState.Loaded(
                networks = filterAndSortNetworks(networks, query, activeSortMode, statuses),
            ) as NetworksListState
        }.flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NetworksListState.Loading)

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortMode(mode: NetworkSortMode) {
        viewModelScope.launch {
            container.settingsRepository.setNetworksSortMode(mode)
        }
    }

    /** 切换单个网络的置顶状态，仅持久化元数据，不触发 VPN 引擎或 TUN 生命周期变化。 */
    fun setPinned(
        network: SavedNetwork,
        pinned: Boolean,
    ) = viewModelScope.launch {
        if (network.isPinned == pinned) return@launch
        val latest = container.networksRepository.get(network.id) ?: network
        if (latest.isPinned == pinned) return@launch
        container.networksRepository.save(latest.copy(isPinned = pinned))
    }

    /** 批量置顶或取消置顶选中的网络，原子写入且不触碰 VPN 引擎状态。 */
    fun setPinnedAll(
        networks: List<SavedNetwork>,
        pinned: Boolean,
    ) = viewModelScope.launch {
        if (networks.isEmpty()) return@launch
        val latestById = container.networksRepository.getAll().associateBy { it.id }
        val updated =
            networks.mapNotNull { network ->
                val latest = latestById[network.id] ?: network
                if (latest.isPinned == pinned) null else latest.copy(isPinned = pinned)
            }
        if (updated.isNotEmpty()) {
            container.networksRepository.saveAll(updated)
        }
    }

    /** 拖拽或无障碍重排结束后原子持久化新的 `sortOrder`，不触碰 VPN 引擎状态。 */
    fun saveCustomOrder(orderedNetworks: List<SavedNetwork>) =
        viewModelScope.launch {
            if (orderedNetworks.isEmpty()) return@launch
            val latestById = container.networksRepository.getAll().associateBy { it.id }
            val merged = orderedNetworks.map { item -> latestById[item.id] ?: item }
            val changed = buildReorderedNetworks(merged)
            if (changed.isNotEmpty()) {
                container.networksRepository.saveAll(changed)
            }
        }

    /** 当前运行中网络已启用的出口节点横幅列表（稳态流量跳动时不发射）。 */
    val activeExitNodes: StateFlow<List<ActiveExitNodeBanner>> =
        combine(
            container.networksRepository.networks,
            container.engine.topologyStates,
            ::projectActiveExitNodeBanners,
        ).flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 服务显式生命周期状态（Stopped / Starting / Running / Offline）。 */
    val lifecycleState = container.vpnController.lifecycleState

    /** 服务（引擎 + TUN）开关状态。 */
    val serviceRunning = container.vpnController.serviceRunning

    /** 当前物理底层网络是否可用。 */
    val isNetworkAvailable = container.vpnController.isNetworkAvailable

    /** 异步启动/连接异常事件流。 */
    val serviceErrors = container.vpnController.serviceErrors

    private val exitNodePendingTracker = PendingKeyTracker()
    val pendingExitNodeNetworks: StateFlow<Set<String>> = exitNodePendingTracker.pendingKeys

    /** 勾选/取消勾选网络：持久化 + 服务运行中同步引擎。 */
    fun setEnabled(
        network: SavedNetwork,
        enabled: Boolean,
    ) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val updated =
            network.copy(
                enabled = enabled,
                updatedAt = now,
                lastUsedAt = if (enabled) now else network.lastUsedAt,
            )
        container.networksRepository.save(updated)
        container.vpnController.onEnabledChanged(updated, enabled)
    }

    /** 显式立即应用已保存的运行中网络配置（热更新 TUN 或按需重启该网络实例）。 */
    fun applySavedNetwork(networkId: String) =
        viewModelScope.launch {
            val latest = container.networksRepository.get(networkId) ?: return@launch
            if (latest.enabled && container.vpnController.serviceRunning.value) {
                container.vpnController.onEnabledChanged(latest, true)
            }
        }

    /** 一键关闭指定网络的出口节点，保留上次使用的节点以便后续快速恢复，并等待该单个实例重载完成。 */
    fun disableExitNode(
        savedNetworkId: String?,
        networkName: String,
        onDisabled: ((clearedPeerIp: String?) -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
    ) {
        val pendingKey = exitNodePendingKey(savedNetworkId, networkName)
        exitNodePendingTracker.launchIfIdle(viewModelScope, pendingKey) {
            when (
                val result =
                    applyExitNodeSelection(
                        networkName = networkName,
                        peerIp = null,
                        savedNetworkId = savedNetworkId,
                        loadSavedNetworks = { container.networksRepository.networks.first() },
                        saveNetwork = { updated -> container.networksRepository.save(updated) },
                        reloadNetwork = reloadNetwork,
                    )
            ) {
                is ExitNodeMutationResult.Applied -> {
                    onDisabled?.invoke(result.previousExitNode)
                }

                else -> {
                    result.toErrorMessage(container.appContext)?.let { onError?.invoke(it) }
                }
            }
        }
    }

    /** 撤销首页关闭出口节点操作：重新应用被清除的 [peerIp] 并等待该单个实例重载完成。 */
    fun restoreExitNode(
        savedNetworkId: String?,
        networkName: String,
        peerIp: String,
        onRestored: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
    ) {
        val pendingKey = exitNodePendingKey(savedNetworkId, networkName)
        exitNodePendingTracker.launchIfIdle(viewModelScope, pendingKey) {
            when (
                val result =
                    applyExitNodeSelection(
                        networkName = networkName,
                        peerIp = peerIp,
                        savedNetworkId = savedNetworkId,
                        loadSavedNetworks = { container.networksRepository.networks.first() },
                        saveNetwork = { updated -> container.networksRepository.save(updated) },
                        reloadNetwork = reloadNetwork,
                    )
            ) {
                is ExitNodeMutationResult.Applied -> {
                    onRestored?.invoke()
                }

                else -> {
                    result.toErrorMessage(container.appContext)?.let { onError?.invoke(it) }
                }
            }
        }
    }

    /** 一键停止指定网络的本机出口节点托管，并仅重载该单个实例。 */
    fun stopHostingExitNode(
        savedNetworkId: String?,
        networkName: String,
        onStopped: (() -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result =
                applyRunAsExitNode(
                    networkName = networkName,
                    enable = false,
                    savedNetworkId = savedNetworkId,
                    loadSavedNetworks = { container.networksRepository.networks.first() },
                    saveNetwork = { updated -> container.networksRepository.save(updated) },
                    reloadNetwork = reloadNetwork,
                )
            if (result is ExitNodeMutationResult.Applied && onStopped != null) {
                onStopped()
            }
        }
    }

    /** 启动服务前的前置条件校验（不触发启动）。 */
    fun checkStartPreconditions(enabledNetworks: List<SavedNetwork>): String? =
        container.vpnController.checkStartPreconditions(enabledNetworks)

    /** 启动服务（引擎 + 勾选网络）；没有勾选的网络时报错并不启动。 */
    fun startService(enabledNetworks: List<SavedNetwork>): String? {
        val error =
            container.vpnController
                .startService(enabledNetworks)
                .exceptionOrNull()
                ?.let { it.message ?: container.appContext.getString(R.string.editor_err_start_failed) }
        if (error == null && enabledNetworks.isNotEmpty()) {
            val ids = enabledNetworks.map { it.id }
            viewModelScope.launch {
                container.networksRepository.markUsed(ids)
            }
        }
        return error
    }

    /**
     * 切换到代理 / Clash 模式（原子关闭 VPN 并开启 SOCKS5）后立即启动已勾选网络。
     * 在 viewModelScope 中执行，避免导航至 Clash 帮助页时取消写入。
     */
    fun switchToProxyModeAndStart(
        onStarted: () -> Unit,
        onError: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val error = container.switchToProxyModeAndStartEnabledNetworks(::startService)
            if (error != null) {
                onError(error)
            } else {
                onStarted()
            }
        }
    }

    /** 停止服务（引擎 + TUN 全停）。 */
    fun stopService() = container.vpnController.stopService()

    fun delete(network: SavedNetwork) =
        viewModelScope.launch {
            container.vpnController.stopNetwork(network)
            container.networksRepository.delete(network.id)
        }

    fun deleteAll(networks: List<SavedNetwork>) =
        viewModelScope.launch {
            if (networks.isEmpty()) return@launch
            for (network in networks) {
                container.vpnController.stopNetwork(network)
            }
            container.networksRepository.deleteAll(networks.map { it.id })
        }

    suspend fun duplicate(network: SavedNetwork): SavedNetwork {
        val existing = container.networksRepository.getAll()
        val duplicated = buildDuplicatedNetwork(network, existing)
        container.networksRepository.save(duplicated)
        return duplicated
    }

    /** 尝试直接导入二维码或文件 TOML；无警告且无重名时立即保存，否则交由 TOML 编辑器人工复核。 */
    internal suspend fun tryDirectImport(rawToml: String): DirectImportOutcome =
        directImportToml(
            rawToml = rawToml,
            networksRepository = container.networksRepository,
        )
}

/**
 * 网络（首页）：Calm Instrument 分组清单。
 * 顶栏大标题「网络」+ 扁平服务面板 + 单一零分割线网络分组列表 + 统一添加网络底部弹窗。
 */
@Composable
fun NetworksScreen(
    container: AppContainer,
    onCreateNetwork: () -> Unit,
    onEditNetwork: (String) -> Unit,
    onOpenStatus: () -> Unit,
    onOpenTomlIo: ((String?, DirectImportReviewReason?) -> Unit)? = null,
    onOpenBatchImport: ((TomlZipCodec.ImportArchive, String) -> Unit)? = null,
    onExportNetworks: ((List<String>) -> Unit)? = null,
    onOpenClashHelp: (() -> Unit)? = null,
    onRequestNotificationPermission: (() -> Unit)? = null,
    pendingDeferredSaveNetworkId: String? = null,
    onConsumeDeferredSaveNotice: () -> Unit = {},
    externalImportUrl: String? = null,
    externalImportUrlRequestId: Long = 0L,
    onConsumeExternalImportUrl: (Long) -> Unit = {},
) {
    val vm: NetworksViewModel = viewModel { NetworksViewModel(container) }
    val networksState by vm.networksState.collectAsStateWithLifecycle()
    val displayedNetworksState by vm.displayedNetworksState.collectAsStateWithLifecycle()
    val loadedNetworks = (networksState as? NetworksListState.Loaded)?.networks.orEmpty()
    val displayedNetworks = (displayedNetworksState as? NetworksListState.Loaded)?.networks.orEmpty()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val sortMode by vm.sortMode.collectAsStateWithLifecycle()
    val rowStatuses by vm.rowStatuses.collectAsStateWithLifecycle()
    var searchActive by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = rememberHaptics()
    var pendingDelete by remember { mutableStateOf<SavedNetwork?>(null) }
    var pendingBulkDelete by remember { mutableStateOf<List<SavedNetwork>?>(null) }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var showUrlImportDialog by rememberSaveable { mutableStateOf(false) }
    var urlImportInitialUrl by rememberSaveable { mutableStateOf("") }
    var urlImportDialogKey by rememberSaveable { mutableLongStateOf(0L) }
    var lastConsumedExternalUrlRequestId by rememberSaveable { mutableLongStateOf(0L) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(externalImportUrlRequestId, externalImportUrl) {
        if (externalImportUrlRequestId == 0L || externalImportUrl.isNullOrBlank()) return@LaunchedEffect
        if (externalImportUrlRequestId == lastConsumedExternalUrlRequestId) return@LaunchedEffect
        lastConsumedExternalUrlRequestId = externalImportUrlRequestId
        onConsumeExternalImportUrl(externalImportUrlRequestId)
        showAddSheet = false
        showQrScanner = false
        urlImportInitialUrl = externalImportUrl
        urlImportDialogKey = externalImportUrlRequestId
        showUrlImportDialog = true
    }
    val selectedIdsSaver =
        remember {
            listSaver<Set<String>, String>(
                save = { it.toList() },
                restore = { it.toSet() },
            )
        }
    var selectionModeActive by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = selectedIdsSaver) { mutableStateOf(emptySet<String>()) }

    fun exitSelectionMode() {
        selectionModeActive = false
        selectedIds = emptySet()
    }

    LaunchedEffect(networksState, displayedNetworksState) {
        val loaded = networksState as? NetworksListState.Loaded
        if (loaded != null && loaded.networks.isEmpty()) {
            if (selectedIds.isNotEmpty()) {
                selectedIds = emptySet()
            }
            if (selectionModeActive) {
                selectionModeActive = false
            }
            if (searchActive || searchQuery.isNotEmpty()) {
                searchActive = false
                vm.setSearchQuery("")
            }
            return@LaunchedEffect
        }
        val displayed = displayedNetworksState as? NetworksListState.Loaded ?: return@LaunchedEffect
        val pruned = pruneSelectedIds(selectedIds, displayed.networks)
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    BackHandler(enabled = selectionModeActive) {
        exitSelectionMode()
    }
    val importJobHolder =
        remember {
            object {
                var job: Job? = null
                var requestId: Long = 0L
            }
        }
    var isImportingFile by remember { mutableStateOf(false) }

    fun showSnack(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    suspend fun handleDirectImportOutcome(outcome: DirectImportOutcome) {
        when (outcome) {
            is DirectImportOutcome.Saved -> {
                val result =
                    snackbar.showSnackbar(
                        message =
                            resources.getString(
                                R.string.networks_direct_imported,
                                outcome.network.config.networkName,
                            ),
                        actionLabel = resources.getString(R.string.common_edit),
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    onEditNetwork(outcome.network.id)
                }
            }

            is DirectImportOutcome.NeedsReview -> {
                onOpenTomlIo?.invoke(outcome.rawToml, outcome.reason)
            }
        }
    }

    val openFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            importJobHolder.job?.cancel()
            val requestId = ++importJobHolder.requestId
            isImportingFile = true
            importJobHolder.job =
                scope.launch {
                    var directOutcome: DirectImportOutcome? = null
                    try {
                        when (val result = LocalConfigImportPipeline.importFromUri(context, uri)) {
                            is LocalConfigImportResult.DecodedToml -> {
                                directOutcome = vm.tryDirectImport(result.rawToml)
                            }

                            is LocalConfigImportResult.ZipArchive -> {
                                onOpenBatchImport?.invoke(result.archive, result.archiveName)
                            }

                            else -> {
                                haptics.reject()
                                localConfigImportErrorMessage(resources, result)?.let(::showSnack)
                            }
                        }
                    } finally {
                        if (importJobHolder.requestId == requestId) {
                            isImportingFile = false
                        }
                    }
                    directOutcome?.let { handleDirectImportOutcome(it) }
                }
        }

    val openTomlIoOrFallback = {
        onOpenTomlIo?.invoke(null, null)
        Unit
    }

    val deferredNoticeJobHolder =
        remember {
            object {
                var job: Job? = null
            }
        }

    LaunchedEffect(pendingDeferredSaveNetworkId) {
        val targetId = pendingDeferredSaveNetworkId ?: return@LaunchedEffect
        onConsumeDeferredSaveNotice()
        deferredNoticeJobHolder.job?.cancel()
        deferredNoticeJobHolder.job =
            scope.launch {
                val result =
                    snackbar.showSnackbar(
                        message = resources.getString(R.string.editor_saved_deferred_notice),
                        actionLabel = resources.getString(R.string.editor_saved_deferred_apply_now),
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    vm.applySavedNetwork(targetId)
                }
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
        container.settingsRepository.settings
            .map { it.enableVpn }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = true)

    val allowLanAccess by remember(container) {
        container.settingsRepository.settings
            .map { it.allowLanAccess }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = container.settingsRepository.initialSettings().allowLanAccess)

    val activeExitNodes by vm.activeExitNodes.collectAsStateWithLifecycle()
    val pendingExitNodeNetworks by vm.pendingExitNodeNetworks.collectAsStateWithLifecycle()

    val defaultRequestNotification = rememberFirstStartNotificationRequester(container.settingsRepository)
    val requestNotificationPermission = onRequestNotificationPermission ?: defaultRequestNotification
    val onProxyModeEnabled =
        rememberProxyModeEnabledFeedback(
            onOpenClashHelp = onOpenClashHelp,
            onShowSnackbar = { showSnack(it) },
            beforeFeedback = requestNotificationPermission,
        )

    // 开启服务（引擎）前先确保 VPN 已授权；授权通过后再真正启动
    val startServiceWithPermission =
        rememberWithVpnPermission(
            enabled = enableVpn,
            onDenied = { haptics.reject() },
            onUseProxyMode = {
                vm.switchToProxyModeAndStart(
                    onStarted = onProxyModeEnabled,
                    onError = { error ->
                        haptics.reject()
                        showSnack(error)
                    },
                )
            },
        ) {
            val error = vm.startService(loadedNetworks.filter { it.enabled })
            if (error != null) {
                haptics.reject()
                showSnack(error)
            } else {
                requestNotificationPermission()
            }
        }

    // 先校验已勾选网络与物理网络前置条件，避免零勾选或离线时弹出系统 VPN 授权框
    val onStartService: () -> Unit = {
        val enabledNetworks = loadedNetworks.filter { it.enabled }
        val preconditionError = vm.checkStartPreconditions(enabledNetworks)
        if (preconditionError != null) {
            haptics.reject()
            showSnack(preconditionError)
        } else {
            startServiceWithPermission()
        }
    }

    val launchImportFile: () -> Unit = {
        if (!isImportingFile) {
            launchOpenDocumentSafely(
                context = context,
                launcher = openFileLauncher,
                mimeTypes = IMPORT_DOCUMENT_MIME_TYPES,
                onUnavailable = {
                    haptics.reject()
                    showSnack(resources.getString(R.string.import_file_picker_unavailable_hint))
                },
            )
        }
    }

    val onCameraUnavailable: () -> Unit = {
        haptics.reject()
        showSnack(resources.getString(R.string.import_camera_unavailable_hint))
    }

    val launchQrScanner: () -> Unit = {
        if (hasCameraHardware(context)) {
            showQrScanner = true
        } else {
            onCameraUnavailable()
        }
    }

    val openGuide: () -> Unit = {
        val guideUrl = resources.getString(R.string.networks_empty_guide_url)
        runCatching {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    guideUrl.toUri(),
                ),
            )
        }.onFailure {
            showSnack(resources.getString(R.string.networks_empty_guide_open_failed))
        }
    }

    val duplicateNetwork: (SavedNetwork) -> Unit = { target ->
        scope.launch {
            val duplicated = vm.duplicate(target)
            val result =
                snackbar.showSnackbar(
                    message =
                        resources.getString(
                            R.string.networks_duplicated,
                            duplicated.config.networkName,
                        ),
                    actionLabel = resources.getString(R.string.common_edit),
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) {
                onEditNetwork(duplicated.id)
            }
        }
    }

    NetworksScreenContent(
        networksState = displayedNetworksState,
        rowStatuses = rowStatuses,
        snackbar = snackbar,
        hasSavedNetworks = loadedNetworks.isNotEmpty(),
        searchActive = searchActive,
        searchQuery = searchQuery,
        onOpenSearch = { searchActive = true },
        onSearchQueryChange = { vm.setSearchQuery(it) },
        onCloseSearch = {
            searchActive = false
            vm.setSearchQuery("")
        },
        sortMode = sortMode,
        onSelectSortMode = { vm.setSortMode(it) },
        heroContent = {
            NetworksHeroItem(
                vm = vm,
                onStartService = if (selectionModeActive) ({}) else onStartService,
                onOpenStatus = onOpenStatus,
                interactive = !selectionModeActive,
            )
        },
        onOpenAddSheet = { showAddSheet = true },
        onCreateNetwork = onCreateNetwork,
        onScanQr = launchQrScanner,
        onImportFile = launchImportFile,
        onOpenGuide = openGuide,
        onToggleEnabled = { network, enabled -> vm.setEnabled(network, enabled) },
        onTogglePinned = { network, pinned -> vm.setPinned(network, pinned) },
        onSaveCustomOrder = { ordered -> vm.saveCustomOrder(ordered) },
        onEditNetwork = onEditNetwork,
        onDuplicateNetwork = duplicateNetwork,
        onExportNetwork = { target -> onExportNetworks?.invoke(listOf(target.id)) },
        onRequestDelete = { pendingDelete = it },
        activeExitNodes = activeExitNodes,
        allowLanAccess = allowLanAccess,
        pendingExitNodeNetworks = pendingExitNodeNetworks,
        onDisableExitNode = { savedNetworkId, networkName ->
            vm.disableExitNode(
                savedNetworkId = savedNetworkId,
                networkName = networkName,
                onDisabled = { clearedPeerIp ->
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val result =
                            snackbar.showSnackbar(
                                message = resources.getString(R.string.status_exit_node_toast_cleared),
                                actionLabel = clearedPeerIp?.let { resources.getString(R.string.common_undo) },
                                duration = if (clearedPeerIp != null) SnackbarDuration.Long else SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed && clearedPeerIp != null) {
                            vm.restoreExitNode(
                                savedNetworkId = savedNetworkId,
                                networkName = networkName,
                                peerIp = clearedPeerIp,
                                onError = { error ->
                                    haptics.reject()
                                    showSnack(error)
                                },
                            )
                        }
                    }
                },
                onError = { error ->
                    haptics.reject()
                    showSnack(error)
                },
            )
        },
        isImportingFile = isImportingFile,
        onStopHostingExitNode = { savedNetworkId, networkName ->
            vm.stopHostingExitNode(savedNetworkId, networkName) {
                showSnack(resources.getString(R.string.status_exit_node_toast_hosting_stopped))
            }
        },
        isSelectionMode = selectionModeActive,
        selectedIds = selectedIds,
        onEnterSelectionMode = { networkId ->
            selectionModeActive = true
            selectedIds = selectedIds + networkId
        },
        onToggleSelection = { networkId ->
            selectedIds =
                if (networkId in selectedIds) {
                    selectedIds - networkId
                } else {
                    selectedIds + networkId
                }
        },
        onExitSelectionMode = ::exitSelectionMode,
        onToggleSelectAll = {
            val selectableNetworks = displayedNetworks
            val allSelected = isAllDisplayedSelected(selectableNetworks, selectedIds)
            selectedIds =
                if (allSelected) {
                    emptySet()
                } else {
                    selectableNetworks.mapTo(LinkedHashSet(selectableNetworks.size)) { it.id }
                }
        },
        onDuplicateSelected = {
            val target = selectedDisplayedNetworks(displayedNetworks, selectedIds).singleOrNull()
            if (target != null) {
                exitSelectionMode()
                duplicateNetwork(target)
            }
        },
        onTogglePinSelected = { pin ->
            val targets = selectedDisplayedNetworks(displayedNetworks, selectedIds)
            if (targets.isNotEmpty()) {
                exitSelectionMode()
                vm.setPinnedAll(targets, pin)
            }
        },
        onExportSelected = {
            val orderedIds = selectedDisplayedNetworks(displayedNetworks, selectedIds).map { it.id }
            if (orderedIds.isNotEmpty()) {
                exitSelectionMode()
                onExportNetworks?.invoke(orderedIds)
            }
        },
        onRequestBulkDelete = {
            val targets = selectedDisplayedNetworks(displayedNetworks, selectedIds)
            if (targets.isNotEmpty()) {
                pendingBulkDelete = targets
            }
        },
    )

    if (showAddSheet) {
        AddNetworkSheet(
            onDismiss = { showAddSheet = false },
            onScanQr = launchQrScanner,
            onCameraUnavailable = onCameraUnavailable,
            onImportFile = launchImportFile,
            onImportUrl = {
                urlImportInitialUrl = ""
                urlImportDialogKey = 0L
                showUrlImportDialog = true
            },
            onCreateManual = onCreateNetwork,
            onPasteToml = openTomlIoOrFallback,
        )
    }

    if (showUrlImportDialog) {
        key(urlImportDialogKey) {
            UrlImportDialog(
                initialUrl = urlImportInitialUrl,
                onDismiss = {
                    showUrlImportDialog = false
                    urlImportInitialUrl = ""
                },
                onFetched = { tomlText ->
                    showUrlImportDialog = false
                    urlImportInitialUrl = ""
                    onOpenTomlIo?.invoke(tomlText, null)
                },
            )
        }
    }

    if (showQrScanner) {
        TomlQrScannerDialog(
            onDismiss = { showQrScanner = false },
            onDecodedToml = { decoded ->
                showQrScanner = false
                importJobHolder.job?.cancel()
                val requestId = ++importJobHolder.requestId
                isImportingFile = true
                importJobHolder.job =
                    scope.launch {
                        val directOutcome =
                            try {
                                vm.tryDirectImport(decoded)
                            } finally {
                                if (importJobHolder.requestId == requestId) {
                                    isImportingFile = false
                                }
                            }
                        handleDirectImportOutcome(directOutcome)
                    }
            },
        )
    }

    // 左滑删除需确认，误滑可撤销（不落库）
    pendingDelete?.let { target ->
        DeleteNetworkConfirmDialog(
            target = target,
            isActive = rowStatuses[target.id].isActiveConnection(),
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                vm.delete(target)
                showSnack(resources.getString(R.string.networks_deleted, target.config.networkName))
            },
        )
    }
    pendingBulkDelete?.let { targets ->
        BulkDeleteNetworksConfirmDialog(
            targets = targets,
            activeCount = targets.count { rowStatuses[it.id].isActiveConnection() },
            onDismiss = { pendingBulkDelete = null },
            onConfirm = {
                pendingBulkDelete = null
                exitSelectionMode()
                vm.deleteAll(targets)
                showSnack(resources.getQuantityString(R.plurals.networks_deleted_bulk, targets.size, targets.size))
            },
        )
    }
}

internal fun NetworkRowStatus?.isActiveConnection(): Boolean =
    this is NetworkRowStatus.Running ||
        this === NetworkRowStatus.Starting ||
        this === NetworkRowStatus.Connecting

@StringRes
private fun NetworkSortMode.labelRes(): Int =
    when (this) {
        NetworkSortMode.Created -> R.string.networks_sort_created
        NetworkSortMode.Name -> R.string.networks_sort_name
        NetworkSortMode.ActiveFirst -> R.string.networks_sort_active_first
        NetworkSortMode.RecentlyUsed -> R.string.networks_sort_recently_used
        NetworkSortMode.Custom -> R.string.networks_sort_custom
    }

@Composable
internal fun DeleteNetworkConfirmDialog(
    target: SavedNetwork,
    isActive: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties().withGlobalSecurePolicy(),
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        title = {
            GlobalSecureWindowEffect()
            Text(
                text = stringResource(R.string.networks_delete_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text(
                text =
                    stringResource(
                        if (isActive) {
                            R.string.networks_delete_active_message
                        } else {
                            R.string.networks_delete_message
                        },
                        target.config.networkName,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text =
                        stringResource(
                            if (isActive) {
                                R.string.networks_delete_confirm_stop_and_delete
                            } else {
                                R.string.common_delete
                            },
                        ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.common_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
internal fun BulkDeleteNetworksConfirmDialog(
    targets: List<SavedNetwork>,
    activeCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val hasActive = activeCount > 0
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false).withGlobalSecurePolicy(),
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp),
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        title = {
            GlobalSecureWindowEffect()
            Text(
                text = stringResource(R.string.networks_delete_bulk_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            val deletePrompt =
                pluralStringResource(R.plurals.networks_delete_bulk_message, targets.size, targets.size)
            Text(
                text =
                    if (hasActive) {
                        val activeWarning =
                            pluralStringResource(
                                R.plurals.networks_delete_bulk_active_warning,
                                activeCount,
                                activeCount,
                            )
                        stringResource(
                            R.string.networks_delete_bulk_active_message,
                            deletePrompt,
                            activeWarning,
                        )
                    } else {
                        deletePrompt
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text =
                        stringResource(
                            if (hasActive) {
                                R.string.networks_delete_confirm_stop_and_delete
                            } else {
                                R.string.common_delete
                            },
                        ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.common_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
internal fun NetworksScreenContent(
    networksState: NetworksListState,
    rowStatuses: Map<String, NetworkRowStatus>,
    snackbar: SnackbarHostState,
    heroContent: @Composable () -> Unit,
    onOpenAddSheet: () -> Unit,
    onToggleEnabled: (SavedNetwork, Boolean) -> Unit,
    onEditNetwork: (String) -> Unit,
    onRequestDelete: (SavedNetwork) -> Unit,
    onTogglePinned: (SavedNetwork, Boolean) -> Unit = { _, _ -> },
    onSaveCustomOrder: (List<SavedNetwork>) -> Unit = {},
    onCreateNetwork: () -> Unit = {},
    hasSavedNetworks: Boolean = (networksState as? NetworksListState.Loaded)?.networks?.isNotEmpty() == true,
    searchActive: Boolean = false,
    searchQuery: String = "",
    onOpenSearch: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onCloseSearch: () -> Unit = {},
    sortMode: NetworkSortMode = NetworkSortMode.Created,
    onSelectSortMode: (NetworkSortMode) -> Unit = {},
    onDuplicateNetwork: (SavedNetwork) -> Unit = {},
    onExportNetwork: (SavedNetwork) -> Unit = {},
    onScanQr: () -> Unit = {},
    onImportFile: () -> Unit = {},
    onOpenGuide: () -> Unit = {},
    activeExitNodes: List<ActiveExitNodeBanner> = emptyList(),
    allowLanAccess: Boolean = false,
    pendingExitNodeNetworks: Set<String> = emptySet(),
    onDisableExitNode: (savedNetworkId: String?, networkName: String) -> Unit = { _, _ -> },
    isImportingFile: Boolean = false,
    onStopHostingExitNode: (savedNetworkId: String?, networkName: String) -> Unit = { _, _ -> },
    isSelectionMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onEnterSelectionMode: (String) -> Unit = {},
    onToggleSelection: (String) -> Unit = {},
    onExitSelectionMode: () -> Unit = {},
    onToggleSelectAll: () -> Unit = {},
    onTogglePinSelected: (Boolean) -> Unit = {},
    onDuplicateSelected: () -> Unit = {},
    onExportSelected: () -> Unit = {},
    onRequestBulkDelete: () -> Unit = {},
) {
    val displayedNetworks = (networksState as? NetworksListState.Loaded)?.networks.orEmpty()
    val visibleSelectedNetworks = selectedDisplayedNetworks(displayedNetworks, selectedIds)
    val visibleSelectedCount = visibleSelectedNetworks.size
    val allSelected = isAllDisplayedSelected(displayedNetworks, selectedIds)
    val allSelectedPinned = visibleSelectedNetworks.isNotEmpty() && visibleSelectedNetworks.all { it.isPinned }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = rememberHaptics()
    val isTelevision = rememberIsTelevisionDevice()
    val density = LocalDensity.current
    val defaultRowHeightPx = remember(density) { with(density) { 68.dp.roundToPx() } }
    val showInlineSearchBar = hasSavedNetworks && !isSelectionMode && (searchActive || searchQuery.isNotEmpty())
    val isReorderMode =
        sortMode == NetworkSortMode.Custom &&
            !searchActive &&
            searchQuery.isEmpty() &&
            !isSelectionMode
    var localNetworks by remember { mutableStateOf(displayedNetworks) }
    var draggingNetworkId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableMapOf<String, Int>() }

    LaunchedEffect(displayedNetworks, draggingNetworkId) {
        if (draggingNetworkId == null) {
            localNetworks = displayedNetworks
        }
    }
    LaunchedEffect(isReorderMode) {
        if (!isReorderMode && draggingNetworkId != null) {
            draggingNetworkId = null
            dragOffsetY = 0f
            localNetworks = displayedNetworks
        }
    }
    val currentNetworksState = rememberUpdatedState(localNetworks)
    val persistedNetworksState = rememberUpdatedState(displayedNetworks)
    val currentOnSaveCustomOrder by rememberUpdatedState(onSaveCustomOrder)

    var autoFocusSearch by remember { mutableStateOf(false) }
    var wasSearchActive by remember { mutableStateOf(searchActive) }
    val headerItemIndex = 1 + if (activeExitNodes.isNotEmpty()) 1 else 0
    val showFab =
        !isSelectionMode &&
            !isImportingFile &&
            networksState is NetworksListState.Loaded &&
            hasSavedNetworks

    LaunchedEffect(searchActive, isSelectionMode) {
        if (isSelectionMode) {
            autoFocusSearch = false
            keyboard?.hide()
        } else if (searchActive && !wasSearchActive) {
            autoFocusSearch = true
            if (networksState is NetworksListState.Loaded && hasSavedNetworks) {
                listState.animateScrollToItem(headerItemIndex)
            }
        } else if (!searchActive) {
            autoFocusSearch = false
        }
        wasSearchActive = searchActive
    }

    BackHandler(enabled = !isSelectionMode && (searchActive || searchQuery.isNotEmpty())) {
        onCloseSearch()
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { AppSnackbarHost(snackbar) },
        topBar = {
            if (isSelectionMode) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    NetworksSelectionTopBar(
                        selectedCount = visibleSelectedCount,
                        allSelected = allSelected,
                        allSelectedPinned = allSelectedPinned,
                        onClose = onExitSelectionMode,
                        onToggleSelectAll = onToggleSelectAll,
                        onTogglePin = { onTogglePinSelected(!allSelectedPinned) },
                        onDuplicate = onDuplicateSelected,
                        onExport = onExportSelected,
                        onDelete = onRequestBulkDelete,
                    )
                    if (searchQuery.isNotBlank()) {
                        NetworksSelectionFilterBar(query = searchQuery.trim())
                    }
                }
            }
        },
        floatingActionButton = {
            if (showFab) {
                // 唯一悬浮元素：56dp 圆形 primary FAB（仅非空列表显示，拉起统一添加弹窗）
                FloatingActionButton(
                    onClick = onOpenAddSheet,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier =
                        Modifier
                            .size(56.dp)
                            .dpadFocusRing(shape = CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.networks_add_sheet_title),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 104.dp),
                userScrollEnabled = draggingNetworkId == null,
            ) {
                when (networksState) {
                    NetworksListState.Loading -> {
                        item(key = "loading_hero") {
                            NetworksHeroSkeleton()
                            Spacer(Modifier.height(20.dp))
                        }
                        item(key = "header") {
                            SectionHeader(
                                title = stringResource(R.string.networks_mine),
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        items(count = 2, key = { idx -> "loading_row_$idx" }) { idx ->
                            GroupedListItemSurface(
                                isFirst = idx == 0,
                                isLast = idx == 1,
                            ) {
                                NetworkRowSkeleton()
                            }
                        }
                    }

                    is NetworksListState.Loaded -> {
                        val networks = networksState.networks
                        if (hasSavedNetworks) {
                            item(key = "hero") {
                                Box(
                                    modifier =
                                        Modifier.graphicsLayer {
                                            alpha = if (isSelectionMode) 0.55f else 1f
                                        },
                                ) {
                                    heroContent()
                                }
                                Spacer(Modifier.height(if (activeExitNodes.isNotEmpty()) 12.dp else 20.dp))
                            }
                            if (activeExitNodes.isNotEmpty()) {
                                item(key = "active_exit_node") {
                                    Box(
                                        modifier =
                                            Modifier
                                                .testTag("networks_active_exit_node_banner_wrapper")
                                                .graphicsLayer {
                                                    alpha = if (isSelectionMode) 0.55f else 1f
                                                },
                                    ) {
                                        ActiveExitNodeBannerCard(
                                            entries = activeExitNodes,
                                            allowLanAccess = allowLanAccess,
                                            pendingExitNodeNetworks = pendingExitNodeNetworks,
                                            onDisable = onDisableExitNode,
                                            onStopHosting = onStopHostingExitNode,
                                            interactive = !isSelectionMode,
                                        )
                                    }
                                    Spacer(Modifier.height(20.dp))
                                }
                            }
                            item(key = "header") {
                                val activeSortLabel = stringResource(sortMode.labelRes())
                                val isCustomSort = sortMode != NetworkSortMode.Created
                                SectionHeader(
                                    title = stringResource(R.string.networks_mine),
                                    trailing =
                                        if (!isSelectionMode) {
                                            {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (!showInlineSearchBar) {
                                                        IconButton(
                                                            onClick = onOpenSearch,
                                                            modifier =
                                                                Modifier
                                                                    .dpadFocusRing(shape = CircleShape)
                                                                    .testTag("networks_search_button"),
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Filled.Search,
                                                                contentDescription = stringResource(R.string.common_search),
                                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                modifier = Modifier.size(20.dp),
                                                            )
                                                        }
                                                    }
                                                    Box {
                                                        val sortCd =
                                                            stringResource(
                                                                R.string.networks_sort_cd,
                                                                activeSortLabel,
                                                            )
                                                        if (sortMode == NetworkSortMode.Custom) {
                                                            Row(
                                                                modifier =
                                                                    Modifier
                                                                        .heightIn(min = 48.dp)
                                                                        .clip(CircleShape)
                                                                        .dpadFocusRing(shape = CircleShape)
                                                                        .clickable(
                                                                            onClickLabel = sortCd,
                                                                            onClick = { sortMenuExpanded = true },
                                                                        ).padding(horizontal = 10.dp)
                                                                        .testTag("networks_sort_button"),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                            ) {
                                                                Icon(
                                                                    imageVector = AppIcons.Sort,
                                                                    contentDescription = null,
                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    modifier = Modifier.size(20.dp),
                                                                )
                                                                Text(
                                                                    text = activeSortLabel,
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    color = MaterialTheme.colorScheme.primary,
                                                                )
                                                            }
                                                        } else {
                                                            IconButton(
                                                                onClick = { sortMenuExpanded = true },
                                                                modifier =
                                                                    Modifier
                                                                        .dpadFocusRing(shape = CircleShape)
                                                                        .testTag("networks_sort_button"),
                                                            ) {
                                                                Icon(
                                                                    imageVector = AppIcons.Sort,
                                                                    contentDescription = sortCd,
                                                                    tint =
                                                                        if (isCustomSort) {
                                                                            MaterialTheme.colorScheme.primary
                                                                        } else {
                                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                                        },
                                                                    modifier = Modifier.size(20.dp),
                                                                )
                                                            }
                                                        }
                                                        DropdownMenu(
                                                            expanded = sortMenuExpanded,
                                                            onDismissRequest = { sortMenuExpanded = false },
                                                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                                            shape = MaterialTheme.shapes.large,
                                                        ) {
                                                            NetworkSortMode.entries.forEach { mode ->
                                                                val selected = mode == sortMode
                                                                DropdownMenuItem(
                                                                    text = {
                                                                        Text(
                                                                            text = stringResource(mode.labelRes()),
                                                                            color =
                                                                                if (selected) {
                                                                                    MaterialTheme.colorScheme.primary
                                                                                } else {
                                                                                    MaterialTheme.colorScheme.onSurface
                                                                                },
                                                                            fontWeight =
                                                                                if (selected) {
                                                                                    FontWeight.Medium
                                                                                } else {
                                                                                    FontWeight.Normal
                                                                                },
                                                                        )
                                                                    },
                                                                    trailingIcon =
                                                                        if (selected) {
                                                                            {
                                                                                Icon(
                                                                                    imageVector = Icons.Filled.Check,
                                                                                    contentDescription = null,
                                                                                    tint = MaterialTheme.colorScheme.primary,
                                                                                    modifier = Modifier.size(18.dp),
                                                                                )
                                                                            }
                                                                        } else {
                                                                            null
                                                                        },
                                                                    onClick = {
                                                                        sortMenuExpanded = false
                                                                        onSelectSortMode(mode)
                                                                    },
                                                                    modifier =
                                                                        Modifier.testTag(
                                                                            "networks_sort_option_${mode.wireValue}",
                                                                        ),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                )
                                Spacer(Modifier.height(4.dp))
                            }
                            item(key = "search_bar", contentType = "search_bar") {
                                AnimatedVisibility(
                                    visible = showInlineSearchBar,
                                    enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                                    exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                                ) {
                                    InlineSearchBar(
                                        query = searchQuery,
                                        onQueryChange = onSearchQueryChange,
                                        onClose = onCloseSearch,
                                        placeholder = stringResource(R.string.networks_search_placeholder),
                                        autoFocus = autoFocusSearch,
                                        modifier =
                                            Modifier
                                                .padding(bottom = 8.dp)
                                                .testTag("networks_inline_search_bar"),
                                    )
                                }
                            }
                        }

                        if (!hasSavedNetworks) {
                            item(key = "empty") {
                                NetworksEmptyOnboarding(
                                    onCreateNetwork = onCreateNetwork,
                                    onOpenAddSheet = onOpenAddSheet,
                                    onScanQr = onScanQr,
                                    onImportFile = onImportFile,
                                    onOpenGuide = onOpenGuide,
                                )
                            }
                        } else if (networks.isEmpty()) {
                            item(key = "search_empty") {
                                EmptyState(
                                    icon = Icons.Filled.Search,
                                    title = stringResource(R.string.networks_search_empty_title),
                                    hint = stringResource(R.string.networks_search_empty_hint),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(top = 24.dp)
                                            .testTag("networks_search_empty_state"),
                                    action = {
                                        OutlinedButton(onClick = onCloseSearch) {
                                            Text(stringResource(R.string.networks_search_reset))
                                        }
                                    },
                                )
                            }
                        } else {
                            val renderNetworks = if (isReorderMode) localNetworks else networks
                            val isAnyDragging = draggingNetworkId != null
                            itemsIndexed(
                                items = renderNetworks,
                                key = { _, network -> network.id },
                                contentType = { _, _ -> "network_row" },
                            ) { index, network ->
                                val isFirstInGroup =
                                    index == 0 || renderNetworks[index - 1].isPinned != network.isPinned
                                val isLastInGroup =
                                    index == renderNetworks.lastIndex ||
                                        renderNetworks[index + 1].isPinned != network.isPinned
                                val isUnpinnedGroupStart =
                                    index > 0 && renderNetworks[index - 1].isPinned && !network.isPinned
                                val isSelected = isSelectionMode && network.id in selectedIds
                                val isDragging = draggingNetworkId == network.id
                                val rowSurfaceColor =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLowest
                                    }
                                val currentNetwork by rememberUpdatedState(network)
                                val currentOnToggleEnabled by rememberUpdatedState(onToggleEnabled)
                                val currentOnTogglePinned by rememberUpdatedState(onTogglePinned)
                                val currentOnDuplicateNetwork by rememberUpdatedState(onDuplicateNetwork)
                                val currentOnExportNetwork by rememberUpdatedState(onExportNetwork)
                                val currentOnRequestDelete by rememberUpdatedState(onRequestDelete)
                                val currentOnEnterSelectionMode by rememberUpdatedState(onEnterSelectionMode)
                                val currentOnToggleSelection by rememberUpdatedState(onToggleSelection)
                                val onToggle: (Boolean) -> Unit =
                                    remember(network.id) {
                                        { on -> currentOnToggleEnabled(currentNetwork, on) }
                                    }
                                val onPinToggle: (Boolean) -> Unit =
                                    remember(network.id) {
                                        { pinned -> currentOnTogglePinned(currentNetwork, pinned) }
                                    }
                                val onEdit =
                                    remember(network.id, onEditNetwork) {
                                        { onEditNetwork(network.id) }
                                    }
                                val onDuplicate =
                                    remember(network.id) {
                                        { currentOnDuplicateNetwork(currentNetwork) }
                                    }
                                val onExport =
                                    remember(network.id) {
                                        { currentOnExportNetwork(currentNetwork) }
                                    }
                                val onDelete =
                                    remember(network.id) {
                                        { currentOnRequestDelete(currentNetwork) }
                                    }
                                val onLongPress =
                                    remember(network.id) {
                                        { currentOnEnterSelectionMode(network.id) }
                                    }
                                val onSelectToggle =
                                    remember(network.id) {
                                        { currentOnToggleSelection(network.id) }
                                    }
                                val dragHandleModifier =
                                    if (isReorderMode && !isTelevision) {
                                        Modifier.pointerInput(network.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    draggingNetworkId = network.id
                                                    dragOffsetY = 0f
                                                    haptics.heavy()
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    val list = currentNetworksState.value
                                                    val fromIndex = list.indexOfFirst { it.id == network.id }
                                                    if (fromIndex == -1) return@detectDragGestures

                                                    val canMoveDown =
                                                        canSwapNetworkOrder(list, fromIndex, fromIndex + 1)
                                                    val canMoveUp =
                                                        canSwapNetworkOrder(list, fromIndex, fromIndex - 1)
                                                    var nextOffsetY = dragOffsetY + dragAmount.y
                                                    if (nextOffsetY > 0f && !canMoveDown) {
                                                        nextOffsetY = 0f
                                                    } else if (nextOffsetY < 0f && !canMoveUp) {
                                                        nextOffsetY = 0f
                                                    }
                                                    dragOffsetY = nextOffsetY

                                                    if (canMoveDown) {
                                                        val nextItem = list[fromIndex + 1]
                                                        val nextHeight = rowHeights[nextItem.id] ?: defaultRowHeightPx
                                                        if (dragOffsetY > nextHeight * 0.5f) {
                                                            val updated = list.toMutableList()
                                                            updated[fromIndex] = nextItem
                                                            updated[fromIndex + 1] = list[fromIndex]
                                                            localNetworks = updated
                                                            var postSwapOffsetY = dragOffsetY - nextHeight
                                                            val newIndex = fromIndex + 1
                                                            if (
                                                                postSwapOffsetY > 0f &&
                                                                !canSwapNetworkOrder(updated, newIndex, newIndex + 1)
                                                            ) {
                                                                postSwapOffsetY = 0f
                                                            }
                                                            dragOffsetY = postSwapOffsetY
                                                            haptics.toggle(true)
                                                            return@detectDragGestures
                                                        }
                                                    }

                                                    if (canMoveUp) {
                                                        val prevItem = list[fromIndex - 1]
                                                        val prevHeight = rowHeights[prevItem.id] ?: defaultRowHeightPx
                                                        if (dragOffsetY < -prevHeight * 0.5f) {
                                                            val updated = list.toMutableList()
                                                            updated[fromIndex] = prevItem
                                                            updated[fromIndex - 1] = list[fromIndex]
                                                            localNetworks = updated
                                                            var postSwapOffsetY = dragOffsetY + prevHeight
                                                            val newIndex = fromIndex - 1
                                                            if (
                                                                postSwapOffsetY < 0f &&
                                                                !canSwapNetworkOrder(updated, newIndex, newIndex - 1)
                                                            ) {
                                                                postSwapOffsetY = 0f
                                                            }
                                                            dragOffsetY = postSwapOffsetY
                                                            haptics.toggle(true)
                                                        }
                                                    }
                                                },
                                                onDragEnd = {
                                                    val finalOrder = currentNetworksState.value
                                                    draggingNetworkId = null
                                                    dragOffsetY = 0f
                                                    if (finalOrder.map { it.id } != persistedNetworksState.value.map { it.id }) {
                                                        currentOnSaveCustomOrder(finalOrder)
                                                    }
                                                },
                                                onDragCancel = {
                                                    val finalOrder = currentNetworksState.value
                                                    draggingNetworkId = null
                                                    dragOffsetY = 0f
                                                    if (finalOrder.map { it.id } != persistedNetworksState.value.map { it.id }) {
                                                        currentOnSaveCustomOrder(finalOrder)
                                                    }
                                                },
                                            )
                                        }
                                    } else {
                                        Modifier
                                    }
                                val onMoveUp: (() -> Unit)? =
                                    if (isReorderMode && canSwapNetworkOrder(renderNetworks, index, index - 1)) {
                                        {
                                            val updated =
                                                moveNetworkInGroup(
                                                    networks = currentNetworksState.value,
                                                    networkId = network.id,
                                                    direction = -1,
                                                )
                                            if (updated != null) {
                                                localNetworks = updated
                                                currentOnSaveCustomOrder(updated)
                                                haptics.toggle(true)
                                            }
                                        }
                                    } else {
                                        null
                                    }
                                val onMoveDown: (() -> Unit)? =
                                    if (isReorderMode && canSwapNetworkOrder(renderNetworks, index, index + 1)) {
                                        {
                                            val updated =
                                                moveNetworkInGroup(
                                                    networks = currentNetworksState.value,
                                                    networkId = network.id,
                                                    direction = 1,
                                                )
                                            if (updated != null) {
                                                localNetworks = updated
                                                currentOnSaveCustomOrder(updated)
                                                haptics.toggle(true)
                                            }
                                        }
                                    } else {
                                        null
                                    }
                                GroupedListItemSurface(
                                    isFirst = isFirstInGroup,
                                    isLast = isLastInGroup,
                                    modifier =
                                        Modifier
                                            .zIndex(if (isDragging) 1f else 0f)
                                            .then(
                                                if (isUnpinnedGroupStart) {
                                                    Modifier.padding(top = 12.dp)
                                                } else {
                                                    Modifier
                                                },
                                            ).onSizeChanged { rowHeights[network.id] = it.height }
                                            .graphicsLayer {
                                                translationY = if (isDragging) dragOffsetY else 0f
                                                scaleX = if (isDragging) 1.015f else 1f
                                                scaleY = if (isDragging) 1.015f else 1f
                                            },
                                    containerColor = rowSurfaceColor,
                                    shadowElevation = if (isDragging) 6.dp else 0.dp,
                                    shapeOverride = if (isDragging) RoundedCornerShape(12.dp) else null,
                                ) {
                                    NetworkRow(
                                        network = network,
                                        status = rowStatuses[network.id] ?: NetworkRowStatus.Stopped,
                                        onToggleEnabled = onToggle,
                                        onTogglePinned = onPinToggle,
                                        onEdit = onEdit,
                                        onDuplicate = onDuplicate,
                                        onExport = onExport,
                                        onDelete = onDelete,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = isSelected,
                                        rowBackgroundColor = rowSurfaceColor,
                                        onLongPress = onLongPress,
                                        onToggleSelection = onSelectToggle,
                                        showDragHandle = isReorderMode && !isTelevision,
                                        isDragging = isDragging,
                                        isAnyDragging = isAnyDragging,
                                        dragHandleModifier = dragHandleModifier,
                                        onMoveUp = onMoveUp,
                                        onMoveDown = onMoveDown,
                                        isTelevisionDevice = isTelevision,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (isImportingFile) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.28f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ).testTag("networks_import_loading"),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.toml_import_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworksSelectionTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    allSelectedPinned: Boolean,
    onClose: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onTogglePin: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val canDuplicate = selectedCount == 1
    val hasSelection = selectedCount > 0
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("networks_selection_top_bar"),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.networks_selection_close),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.networks_selection_count, selectedCount),
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
            )
            IconButton(onClick = onToggleSelectAll) {
                Icon(
                    imageVector = if (allSelected) AppIcons.Deselect else AppIcons.SelectAll,
                    contentDescription =
                        stringResource(
                            if (allSelected) {
                                R.string.networks_selection_deselect_all
                            } else {
                                R.string.networks_selection_select_all
                            },
                        ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onTogglePin,
                enabled = hasSelection,
                modifier = Modifier.testTag("networks_selection_pin_button"),
            ) {
                Icon(
                    imageVector = if (allSelectedPinned) AppIcons.PushPinOutlined else AppIcons.PushPin,
                    contentDescription =
                        stringResource(
                            if (allSelectedPinned) {
                                R.string.networks_selection_unpin
                            } else {
                                R.string.networks_selection_pin
                            },
                        ),
                    tint =
                        if (hasSelection) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onDuplicate,
                enabled = canDuplicate,
            ) {
                Icon(
                    imageVector = AppIcons.ContentCopy,
                    contentDescription = stringResource(R.string.networks_selection_duplicate),
                    tint =
                        if (canDuplicate) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onExport,
                enabled = hasSelection,
            ) {
                Icon(
                    imageVector = AppIcons.IosShare,
                    contentDescription = stringResource(R.string.common_export),
                    tint =
                        if (hasSelection) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(
                onClick = onDelete,
                enabled = hasSelection,
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.common_delete),
                    tint =
                        if (hasSelection) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                        },
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun NetworksSelectionFilterBar(query: String) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("networks_selection_filter_bar"),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.networks_selection_filter_indicator, query),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun NetworksHeroSkeleton() {
    val placeholderColor = rememberSkeletonPulseColor()
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("networks_loading_hero"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SkeletonBox(
                    modifier = Modifier.size(8.dp),
                    shape = CircleShape,
                    color = placeholderColor,
                )
                SkeletonBox(
                    modifier =
                        Modifier
                            .width(136.dp)
                            .height(14.dp),
                    shape = RoundedCornerShape(7.dp),
                    color = placeholderColor,
                )
            }
            SkeletonBox(
                modifier =
                    Modifier
                        .width(48.dp)
                        .height(28.dp),
                shape = RoundedCornerShape(14.dp),
                color = placeholderColor,
            )
        }
    }
}

@Composable
private fun NetworkRowSkeleton() {
    val placeholderColor = rememberSkeletonPulseColor()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(start = 6.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
                .testTag("networks_loading_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            SkeletonBox(
                modifier = Modifier.size(22.dp),
                shape = CircleShape,
                color = placeholderColor,
            )
        }
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(start = 6.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SkeletonBox(
                modifier =
                    Modifier
                        .width(140.dp)
                        .height(15.dp),
                shape = RoundedCornerShape(6.dp),
                color = placeholderColor,
            )
            SkeletonBox(
                modifier =
                    Modifier
                        .width(92.dp)
                        .height(11.dp),
                shape = RoundedCornerShape(5.dp),
                color = placeholderColor,
            )
        }
        SkeletonBox(
            modifier = Modifier.size(20.dp),
            shape = CircleShape,
            color = placeholderColor,
        )
    }
}

/**
 * 独立作用域的 Hero 卡片容器：局部收集 heroSummary / lifecycleState / isNetworkAvailable，
 * 使 2 秒流量计数更新仅重组 ServiceHeroCard 而不波及下方列表。
 */
@Composable
private fun NetworksHeroItem(
    vm: NetworksViewModel,
    onStartService: () -> Unit,
    onOpenStatus: () -> Unit,
    interactive: Boolean = true,
) {
    val summary by vm.heroSummary.collectAsStateWithLifecycle()
    val lifecycleState by vm.lifecycleState.collectAsStateWithLifecycle()
    val isNetworkAvailable by vm.isNetworkAvailable.collectAsStateWithLifecycle()
    val effectiveState =
        when {
            lifecycleState == ServiceLifecycleState.Stopped -> {
                ServiceLifecycleState.Stopped
            }

            lifecycleState == ServiceLifecycleState.Offline -> {
                ServiceLifecycleState.Offline
            }

            !isNetworkAvailable && summary.requiresNetwork -> {
                ServiceLifecycleState.Offline
            }

            lifecycleState == ServiceLifecycleState.Running && summary.activeCount == 0 -> {
                ServiceLifecycleState.Starting
            }

            else -> {
                lifecycleState
            }
        }

    ServiceHeroCard(
        lifecycleState = effectiveState,
        statusText =
            when (effectiveState) {
                ServiceLifecycleState.Stopped -> {
                    if (summary.enabledCount == 0) {
                        stringResource(R.string.networks_hero_not_running_no_selection)
                    } else {
                        stringResource(R.string.networks_hero_not_running, summary.enabledCount)
                    }
                }

                ServiceLifecycleState.Starting -> {
                    stringResource(R.string.networks_hero_connecting)
                }

                ServiceLifecycleState.Offline -> {
                    stringResource(R.string.networks_hero_offline)
                }

                ServiceLifecycleState.Running -> {
                    pluralStringResource(
                        R.plurals.networks_hero_running,
                        summary.totalCount,
                        summary.activeCount,
                        summary.totalCount,
                    )
                }
            },
        headline =
            when {
                effectiveState == ServiceLifecycleState.Stopped ||
                    effectiveState == ServiceLifecycleState.Starting ||
                    summary.runningCount == 0 -> {
                    null
                }

                summary.runningCount == 1 -> {
                    summary.singleRunningIp
                }

                else -> {
                    pluralStringResource(
                        R.plurals.networks_hero_multi_running,
                        summary.runningCount,
                        summary.runningCount,
                    )
                }
            },
        // 箭头方向由 Hero 卡内图标表达，字符串不再带 ↑/↓ 前缀避免双重箭头
        stats =
            if (
                effectiveState == ServiceLifecycleState.Stopped ||
                effectiveState == ServiceLifecycleState.Starting ||
                summary.runningCount == 0
            ) {
                emptyList()
            } else {
                buildList {
                    add(pluralStringResource(R.plurals.networks_hero_nodes, summary.nodeCount, summary.nodeCount))
                    add(Format.bytes(summary.txTotal))
                    add(Format.bytes(summary.rxTotal))
                }
            },
        onToggle = { on ->
            if (!interactive) return@ServiceHeroCard
            if (on) {
                onStartService()
            } else {
                vm.stopService()
            }
        },
        onClick = if (interactive && effectiveState != ServiceLifecycleState.Stopped) onOpenStatus else null,
    )
}

/** 首页活跃出口节点横幅：展示当前生效的远端出口节点或本机出口节点托管状态与一键关闭/停止按钮。 */
@Composable
internal fun ActiveExitNodeBannerCard(
    entries: List<ActiveExitNodeBanner>,
    allowLanAccess: Boolean,
    pendingExitNodeNetworks: Set<String> = emptySet(),
    onDisable: (savedNetworkId: String?, networkName: String) -> Unit,
    onStopHosting: (savedNetworkId: String?, networkName: String) -> Unit = { _, _ -> },
    interactive: Boolean = true,
) {
    val statusColors = LocalStatusColors.current
    val single = entries.singleOrNull()
    val hostingBadgeLabel = stringResource(R.string.status_exit_node_hosting_badge)
    val showLanAllowedBadge =
        allowLanAccess && entries.any { !it.isHostingExitNode && it.status == ExitNodeEffectiveStatus.ACTIVE }
    AppCard(
        modifier =
            Modifier
                .testTag("networks_active_exit_node_banner")
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = AppIcons.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.status_exit_node),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showLanAllowedBadge) {
                        PillBadge(
                            text = stringResource(R.string.status_exit_node_lan_allowed_badge),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (single != null) {
                        if (single.isHostingExitNode) {
                            PillBadge(
                                text = hostingBadgeLabel,
                                containerColor = statusColors.warningContainer,
                                labelColor = statusColors.onWarningContainer,
                            )
                        } else {
                            ExitNodeStatusBadge(status = single.status)
                        }
                    }
                }
            }

            entries.forEach { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (entry.showNetworkName || single == null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(bottom = 2.dp),
                            ) {
                                if (entry.showNetworkName) {
                                    Text(
                                        text = entry.networkName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (single == null) {
                                    if (entry.isHostingExitNode) {
                                        PillBadge(
                                            text = hostingBadgeLabel,
                                            containerColor = statusColors.warningContainer,
                                            labelColor = statusColors.onWarningContainer,
                                        )
                                    } else {
                                        ExitNodeStatusBadge(status = entry.status)
                                    }
                                }
                            }
                        }
                        if (entry.isHostingExitNode) {
                            Text(
                                text = stringResource(R.string.status_exit_node_hosting_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.status_exit_node_hosting_caution),
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColors.onWarningContainer,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        } else if (entry.peerHostname != null) {
                            Text(
                                text = entry.peerHostname,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = entry.peerIp,
                                style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        } else {
                            Text(
                                text = entry.peerIp,
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                        fontWeight = FontWeight.Medium,
                                    ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val isEntryPending =
                        exitNodePendingKey(entry.savedNetworkId, entry.networkName) in pendingExitNodeNetworks
                    if (entry.isHostingExitNode) {
                        ExitNodeStopHostingButton(
                            enabled = interactive && !isEntryPending,
                            onClick = {
                                if (!interactive) return@ExitNodeStopHostingButton
                                onStopHosting(entry.savedNetworkId, entry.networkName)
                            },
                            modifier =
                                Modifier.testTag(
                                    if (single != null) {
                                        "networks_exit_node_stop_hosting"
                                    } else {
                                        "networks_exit_node_stop_hosting_${entry.networkName}"
                                    },
                                ),
                        )
                    } else {
                        ExitNodeInlineToggleButton(
                            isActive = true,
                            enabled = interactive && !isEntryPending,
                            onClick = {
                                if (!interactive) return@ExitNodeInlineToggleButton
                                onDisable(entry.savedNetworkId, entry.networkName)
                            },
                            modifier =
                                Modifier.testTag(
                                    if (single != null) {
                                        "networks_exit_node_disable"
                                    } else {
                                        "networks_exit_node_disable_${entry.networkName}"
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 分组网络行：Things 3 圆形勾选框 + 名称与等宽状态/IP 副标题 + 48dp 更多操作菜单按钮。
 * 点按行编辑，菜单支持编辑与删除，左滑快捷删除；长按进入多选模式，隐藏圆形开关并禁用左滑。
 */
@Composable
internal fun NetworkRow(
    network: SavedNetwork,
    status: NetworkRowStatus,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTogglePinned: (Boolean) -> Unit = {},
    onDuplicate: () -> Unit = {},
    onExport: () -> Unit = {},
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    rowBackgroundColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    onLongPress: () -> Unit = {},
    onToggleSelection: () -> Unit = {},
    showDragHandle: Boolean = false,
    isDragging: Boolean = false,
    isAnyDragging: Boolean = false,
    dragHandleModifier: Modifier = Modifier,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    isTelevisionDevice: Boolean = rememberIsTelevisionDevice(),
) {
    val statusColors = LocalStatusColors.current
    val haptics = rememberHaptics()
    val editAction = stringResource(R.string.networks_a11y_edit)
    val pinAction =
        stringResource(
            if (network.isPinned) {
                R.string.networks_a11y_unpin
            } else {
                R.string.networks_a11y_pin
            },
        )
    val moveUpAction = stringResource(R.string.networks_a11y_move_up)
    val moveDownAction = stringResource(R.string.networks_a11y_move_down)
    val duplicateAction = stringResource(R.string.networks_a11y_duplicate)
    val exportAction = stringResource(R.string.networks_a11y_export)
    val selectAction = stringResource(R.string.networks_a11y_select)
    val deleteAction = stringResource(R.string.networks_a11y_delete)
    val swipeDeleteLabel = stringResource(R.string.networks_a11y_swipe_delete)
    val moreActionsLabel = stringResource(R.string.networks_row_more_actions, network.config.networkName)
    var menuExpanded by remember(network.id) { mutableStateOf(false) }

    val runningIp = (status as? NetworkRowStatus.Running)?.virtualIp
    val runningIpText = runningIp?.let { stringResource(R.string.networks_state_running_ip, it) }
    val rawSubtitleColor =
        when (status) {
            NetworkRowStatus.Connecting -> statusColors.warning
            is NetworkRowStatus.Running -> statusColors.success
            NetworkRowStatus.Starting -> statusColors.warning
            is NetworkRowStatus.Error -> MaterialTheme.colorScheme.error
            NetworkRowStatus.Stopped -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val subtitleColor by animateColorAsState(
        targetValue = rawSubtitleColor,
        animationSpec = tween(durationMillis = 250),
        label = "networkRowSubtitleColor",
    )
    val subtitleFallback =
        when (status) {
            NetworkRowStatus.Connecting -> stringResource(R.string.state_connecting)
            is NetworkRowStatus.Running -> stringResource(R.string.networks_state_running)
            NetworkRowStatus.Starting -> stringResource(R.string.state_starting)
            is NetworkRowStatus.Error -> status.message
            NetworkRowStatus.Stopped -> stringResource(network.config.networkingMethod.labelRes)
        }
    val subtitleAnnotated =
        remember(runningIp, runningIpText, subtitleFallback) {
            if (runningIp != null && runningIpText != null) {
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
            } else {
                buildAnnotatedString { append(subtitleFallback) }
            }
        }

    val currentOnDelete by rememberUpdatedState(onDelete)
    val scope = rememberCoroutineScope()
    val swipeGesturesEnabled = !isSelectionMode && !isTelevisionDevice
    // 左滑越过阈值触发删除确认后立即 reset，松手自动回弹到 Settled
    val dismissState = rememberSwipeToDismissBoxState()
    LaunchedEffect(dismissState) {
        snapshotFlow { dismissState.targetValue }
            .filter { it == SwipeToDismissBoxValue.EndToStart }
            .collect { haptics.heavy() }
    }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics {
                    if (!isSelectionMode && !isDragging) {
                        customActions =
                            buildList {
                                add(
                                    CustomAccessibilityAction(pinAction) {
                                        onTogglePinned(!network.isPinned)
                                        true
                                    },
                                )
                                if (onMoveUp != null) {
                                    add(
                                        CustomAccessibilityAction(moveUpAction) {
                                            onMoveUp()
                                            true
                                        },
                                    )
                                }
                                if (onMoveDown != null) {
                                    add(
                                        CustomAccessibilityAction(moveDownAction) {
                                            onMoveDown()
                                            true
                                        },
                                    )
                                }
                                add(
                                    CustomAccessibilityAction(editAction) {
                                        onEdit()
                                        true
                                    },
                                )
                                add(
                                    CustomAccessibilityAction(duplicateAction) {
                                        onDuplicate()
                                        true
                                    },
                                )
                                add(
                                    CustomAccessibilityAction(exportAction) {
                                        onExport()
                                        true
                                    },
                                )
                                add(
                                    CustomAccessibilityAction(selectAction) {
                                        onLongPress()
                                        true
                                    },
                                )
                                add(
                                    CustomAccessibilityAction(deleteAction) {
                                        onDelete()
                                        true
                                    },
                                )
                            }
                    }
                },
    ) {
        val swipeEnabled = !isSelectionMode && !isAnyDragging
        SwipeToDismissBox(
            state = dismissState,
            enableDismissFromStartToEnd = false,
            enableDismissFromEndToStart = swipeEnabled && swipeGesturesEnabled,
            gesturesEnabled = swipeEnabled && swipeGesturesEnabled,
            onDismiss = { direction ->
                if (!swipeEnabled || direction != SwipeToDismissBoxValue.EndToStart) return@SwipeToDismissBox
                currentOnDelete()
                scope.launch { dismissState.reset() }
            },
            backgroundContent = {
                val direction = dismissState.dismissDirection
                val isSwiping =
                    direction == SwipeToDismissBoxValue.EndToStart ||
                        dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
                val armed = dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
                val iconScale =
                    if (isSwiping) {
                        animateFloatAsState(
                            targetValue = if (armed) 1.15f else 0.88f,
                            animationSpec =
                                spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMedium,
                                ),
                            label = "swipeIconScale",
                        ).value
                    } else {
                        0.88f
                    }
                val bgColor =
                    if (direction == SwipeToDismissBoxValue.EndToStart) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        Color.Transparent
                    }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(bgColor)
                            .padding(horizontal = 22.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    if (direction == SwipeToDismissBoxValue.EndToStart) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = swipeDeleteLabel,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.scale(iconScale),
                        )
                    }
                }
            },
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(rowBackgroundColor)
                        .dpadFocusRing(shape = RoundedCornerShape(12.dp))
                        .semantics {
                            if (isSelectionMode) {
                                selected = isSelected
                            }
                        }.combinedClickable(
                            enabled = !isDragging,
                            onClick = if (isSelectionMode) onToggleSelection else onEdit,
                            onLongClick = {
                                haptics.heavy()
                                if (isSelectionMode) {
                                    onToggleSelection()
                                } else {
                                    onLongPress()
                                }
                            },
                        ).heightIn(min = 68.dp)
                        .padding(
                            start = if (showDragHandle && !isSelectionMode) 2.dp else 6.dp,
                            end = if (isSelectionMode) 16.dp else 4.dp,
                            top = 12.dp,
                            bottom = 12.dp,
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showDragHandle && !isSelectionMode) {
                    Box(
                        modifier =
                            dragHandleModifier
                                .size(48.dp)
                                .testTag("network_row_drag_handle_${network.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = AppIcons.DragIndicator,
                            contentDescription = stringResource(R.string.networks_drag_reorder_cd),
                            tint =
                                if (isDragging) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    appSecondaryIconTint()
                                },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (isSelectionMode) {
                    SelectionCheckbox(checked = isSelected)
                } else {
                    RoundCheckbox(
                        checked = network.enabled,
                        onCheckedChange = if (isDragging) null else onToggleEnabled,
                    )
                }
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(start = 6.dp, end = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = network.config.networkName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (network.isPinned) {
                            Icon(
                                imageVector = AppIcons.PushPin,
                                contentDescription = stringResource(R.string.networks_pinned_cd),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier =
                                    Modifier
                                        .size(14.dp)
                                        .testTag("network_row_pin_indicator_${network.id}"),
                            )
                        }
                    }
                    Text(
                        text = subtitleAnnotated,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = if (status is NetworkRowStatus.Error) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (!isSelectionMode) {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            enabled = !isDragging,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .dpadFocusRing(shape = CircleShape),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = moreActionsLabel,
                                tint = appSecondaryIconTint(),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ) {
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = {
                                    Text(
                                        stringResource(
                                            if (network.isPinned) {
                                                R.string.networks_action_unpin
                                            } else {
                                                R.string.networks_action_pin
                                            },
                                        ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector =
                                            if (network.isPinned) {
                                                AppIcons.PushPinOutlined
                                            } else {
                                                AppIcons.PushPin
                                            },
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onTogglePinned(!network.isPinned)
                                },
                            )
                            if (onMoveUp != null) {
                                DropdownMenuItem(
                                    modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                    text = { Text(moveUpAction) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = AppIcons.ArrowUpward,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onMoveUp()
                                    },
                                )
                            }
                            if (onMoveDown != null) {
                                DropdownMenuItem(
                                    modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                    text = { Text(moveDownAction) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = AppIcons.ArrowDownward,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onMoveDown()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = { Text(stringResource(R.string.common_edit)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                },
                            )
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = { Text(stringResource(R.string.networks_selection_duplicate)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDuplicate()
                                },
                            )
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = { Text(stringResource(R.string.common_export)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.IosShare,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onExport()
                                },
                            )
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = { Text(stringResource(R.string.networks_row_select)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.SelectAll,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onLongPress()
                                },
                            )
                            DropdownMenuItem(
                                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                                text = {
                                    Text(
                                        text = stringResource(R.string.common_delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 多选模式圆角方形勾选指示器（20dp，6dp 圆角）：与圆形 VPN 启用开关 [RoundCheckbox] 视觉显著区分。
 */
@Composable
internal fun SelectionCheckbox(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(6.dp)
    val fillColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = tween(durationMillis = 150),
        label = "selectionCheckboxFill",
    )
    val strokeColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = tween(durationMillis = 150),
        label = "selectionCheckboxStroke",
    )
    Box(
        modifier =
            modifier
                .size(48.dp)
                .clearAndSetSemantics {
                    hideFromAccessibility()
                    testTag = "selection_checkbox"
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(20.dp)
                    .background(fillColor, shape)
                    .border(2.dp, strokeColor, shape),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = checked,
                enter = scaleIn(tween(120)) + fadeIn(tween(120)),
                exit = scaleOut(tween(100)) + fadeOut(tween(90)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp),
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
internal fun RoundCheckbox(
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
            .dpadFocusRing(shape = CircleShape)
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
                    Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(checked)
                    }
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
                enter =
                    scaleIn(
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

@Composable
private fun NetworksEmptyOnboarding(
    onCreateNetwork: () -> Unit,
    onOpenAddSheet: () -> Unit,
    onScanQr: () -> Unit,
    onImportFile: () -> Unit,
    onOpenGuide: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            icon = AppIcons.CloudOff,
            title = stringResource(R.string.networks_empty_title),
            hint = stringResource(R.string.networks_empty_hint),
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onCreateNetwork,
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
        ) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.networks_empty_create_button),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Spacer(Modifier.height(28.dp))
        AppCard {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NetworkActionRow(
                    icon = AppIcons.QrCodeScanner,
                    title = stringResource(R.string.networks_add_scan_qr),
                    subtitle = stringResource(R.string.networks_add_scan_qr_subtitle),
                    onClick = onScanQr,
                )
                NetworkActionRow(
                    icon = AppIcons.FolderOpen,
                    title = stringResource(R.string.networks_add_import_file),
                    subtitle = stringResource(R.string.networks_add_import_file_subtitle),
                    onClick = onImportFile,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onOpenAddSheet,
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
        ) {
            Text(text = stringResource(R.string.networks_empty_more_import_options))
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onOpenGuide,
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Icon(
                imageVector = AppIcons.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.networks_empty_guide_button),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
