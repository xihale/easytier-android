package com.easytier.android.ui.screens.status

import android.content.ClipData
import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.clash.ParsedCidr
import com.easytier.android.core.engine.EngineErrorClassifier
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.LatencyTier
import com.easytier.android.data.model.NatType
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.PeerLatencyBadge
import com.easytier.android.data.model.PeerRoutePair
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.peerLatencyBadge
import com.easytier.android.data.model.peerRoutePairs
import com.easytier.android.data.model.publicIps
import com.easytier.android.data.model.publicListeners
import com.easytier.android.ui.components.AppCard
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedListItemSurface
import com.easytier.android.ui.components.InfoRow
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.RateChart
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.SharedPulseProvider
import com.easytier.android.ui.components.StatusDot
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.appSwitchColors
import com.easytier.android.ui.components.dpadFocusRing
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberProxyModeEnabledFeedback
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

/** 不可变对等节点行展示模型：仅包含 PeerRow 渲染所需的稳定基础类型，便于 Compose 跳过未变化行的重组。 */
@Immutable
data class PeerRowUiModel(
    val key: String,
    val network: String,
    val peerId: Long,
    val hostname: String,
    val ip: String?,
    val isDirect: Boolean,
    val isPublicServer: Boolean,
    val cost: Long,
    val protoLabel: String?,
    val latencyBadge: PeerLatencyBadge,
    val showNetworkName: Boolean,
    val pinKey: String? = null,
    val legacyPinKey: String? = null,
    val isPinned: Boolean = false,
)

/** 出口节点选择器候选项：仅包含具备合法 IPv4 地址的在线对等节点。 */
@Immutable
data class ExitNodeCandidateUiModel(
    val key: String,
    val network: String,
    val peerId: Long,
    val hostname: String,
    val ip: String,
    val isExitCapable: Boolean,
    val isSelected: Boolean,
    val isDirect: Boolean,
    val latencyBadge: PeerLatencyBadge,
)

/** 出口节点实际生效状态：避免“选中但对端未通告默认路由 / 不在线 / 手动路由覆盖”时静默失效。 */
enum class ExitNodeEffectiveStatus {
    NONE,
    ACTIVE,
    WAITING_ADVERTISE,
    OFFLINE,
    OVERRIDDEN_BY_MANUAL_ROUTES,
}

/** 不可变本机节点展示模型：仅包含 NodeInfoCard 与 NodeDetails 渲染所需的稳定字段。 */
@Immutable
data class LocalNodeUiModel(
    val network: String,
    val virtualIpv4: String? = null,
    val hostname: String? = null,
    val peerId: Long = 0L,
    val natType: NatType? = null,
    val publicIps: List<String> = emptyList(),
    val version: String? = null,
    val listenerLabels: List<String> = emptyList(),
)

/** 本机节点不可变列表包装，避免 Compose 对原始 List 退化为引用相等比较。 */
@Immutable
data class LocalNodeListUiModel(
    val items: List<LocalNodeUiModel> = emptyList(),
)

/** 出口节点摘要卡片不可变展示模型：不含候选延迟列表，避免候选延迟波动触发摘要卡重组。 */
@Immutable
data class ExitNodeSummaryUiModel(
    val network: String,
    val savedNetworkId: String? = null,
    val activePeerHostname: String? = null,
    val activePeerIp: String? = null,
    val configuredExitNodes: List<String> = emptyList(),
    val status: ExitNodeEffectiveStatus = ExitNodeEffectiveStatus.NONE,
    val lastUsedExitNode: String? = null,
    val lastUsedExitNodeHostname: String? = null,
    val manualRoutesActive: Boolean = false,
    val isHostingExitNode: Boolean = false,
)

/** 出口节点摘要不可变列表包装，避免 Compose 对原始 List 退化为引用相等比较。 */
@Immutable
data class ExitNodeSummaryListUiModel(
    val items: List<ExitNodeSummaryUiModel> = emptyList(),
)

/** 单个运行中网络的出口节点汇总与候选列表。 */
@Immutable
data class NetworkExitNodeUiModel(
    val network: String,
    val savedNetworkId: String?,
    val activePeerHostname: String?,
    val activePeerIp: String?,
    val configuredExitNodes: List<String>,
    val manualRoutesActive: Boolean,
    val candidates: List<ExitNodeCandidateUiModel>,
    val status: ExitNodeEffectiveStatus = ExitNodeEffectiveStatus.NONE,
    val isHostingExitNode: Boolean = false,
)

/** 单个远端对等节点通告的非默认子网路由条目。 */
@Immutable
data class RemoteSubnetRouteUiModel(
    val key: String,
    val network: String,
    val cidr: String,
    val advertisingPeers: List<String>,
    val isExcluded: Boolean,
)

/** 单个运行中网络的远端子网路由汇总与列表。 */
@Immutable
data class NetworkSubnetRoutesUiModel(
    val network: String,
    val savedNetworkId: String?,
    val acceptPeerSubnets: Boolean,
    val manualRoutesActive: Boolean,
    val routes: List<RemoteSubnetRouteUiModel>,
) {
    val totalCount: Int get() = routes.size
    val activeCount: Int
        get() =
            if (manualRoutesActive || !acceptPeerSubnets) {
                0
            } else {
                routes.count { !it.isExcluded }
            }
}

/** 对等节点连接类型单选筛选枚举。 */
enum class PeerFilterType {
    ALL,
    P2P,
    RELAY,
    PUBLIC_SERVER,
}

/** 单个运行中网络的累计收发字节快照，供速率采样器按网络独立计算增量。 */
@Immutable
data class NetworkTrafficBytes(
    val rxBytes: Long,
    val txBytes: Long,
)

/** 状态页实时流量汇总：从 engine.states 轻量聚合，仅由 TrafficCard 与 TrafficRateTracker 订阅。 */
@Immutable
data class StatusTrafficSummary(
    val rxTotal: Long = 0L,
    val txTotal: Long = 0L,
    val networkTrafficTotals: Map<String, NetworkTrafficBytes> = emptyMap(),
)

/** 单个对等节点的实时遥测指标（延迟胶囊与传输协议标签），供叶节点组件按 key 局部订阅。 */
@Immutable
data class PeerLiveMetrics(
    val latencyBadge: PeerLatencyBadge = PeerLatencyBadge(connecting = true, latencyMs = null, tier = LatencyTier.NEUTRAL),
    val protoLabel: String? = null,
)

/** 运行中网络的精简元数据，供零节点排查提示与快捷编辑跳转使用。 */
@Immutable
data class ActiveNetworkMeta(
    val displayName: String,
    val savedNetworkId: String?,
    val networkingMethod: NetworkingMethod?,
)

/** 状态页不可变拓扑快照：在后台线程完成排序、投影与筛选，不含高频字节计数与原始运行态快照。 */
@Immutable
data class StatusUiState(
    val runningNetworks: List<String> = emptyList(),
    val activeNetworks: List<ActiveNetworkMeta> = emptyList(),
    val localNodes: LocalNodeListUiModel = LocalNodeListUiModel(),
    val magicDnsZones: Map<String, String> = emptyMap(),
    val networkPinScopes: Map<String, String> = emptyMap(),
    val peers: List<PeerRowUiModel> = emptyList(),
    val exitNodes: List<NetworkExitNodeUiModel> = emptyList(),
    val exitNodeSummaries: ExitNodeSummaryListUiModel = projectExitNodeSummaries(exitNodes),
    val subnetRoutes: List<NetworkSubnetRoutesUiModel> = emptyList(),
    val filteredPeers: List<PeerRowUiModel> = peers,
    val pinnedPeerRows: List<PeerRowUiModel> = filteredPeers.filter { it.isPinned },
    val unpinnedPeerRows: List<PeerRowUiModel> = filteredPeers.filterNot { it.isPinned },
    val pinnedPeers: Set<String> = emptySet(),
    val hasDirectPeer: Boolean = false,
    val hasMultiplePeerTypes: Boolean = false,
    val isStarting: Boolean = false,
    val errorMessage: String? = null,
    val enabledNetworkCount: Int = 0,
    val failedNetworkId: String? = null,
) {
    val hasRunningNetworks: Boolean
        get() = runningNetworks.isNotEmpty() || localNodes.items.isNotEmpty()
}

private fun projectLocalNode(
    network: String,
    info: NetworkInstanceRunningInfo,
): LocalNodeUiModel {
    val myNode = info.myNodeInfo
    val stunInfo = myNode?.stunInfo
    return LocalNodeUiModel(
        network = network,
        virtualIpv4 = myNode?.virtualIpv4?.toIpString(),
        hostname = myNode?.hostname,
        peerId = myNode?.peerId ?: 0L,
        natType = stunInfo?.udpNatType,
        publicIps = stunInfo?.publicIps().orEmpty(),
        version = myNode?.version,
        listenerLabels = listenerLabels(myNode?.publicListeners().orEmpty()),
    )
}

private fun projectLocalNodesFromStates(
    states: Map<String, InstanceState>,
    savedNetworks: List<SavedNetwork> = emptyList(),
): LocalNodeListUiModel {
    if (states.isEmpty()) return LocalNodeListUiModel()
    val savedById = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.id }
    val savedByName = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.config.networkName }
    val items =
        states.entries
            .mapNotNull { (instanceKey, state) ->
                val runningState = state as? InstanceState.Running ?: return@mapNotNull null
                val saved = savedById[instanceKey] ?: savedByName[instanceKey]
                val displayName = saved?.config?.networkName?.takeIf { it.isNotBlank() } ?: instanceKey
                projectLocalNode(displayName, runningState.info)
            }.sortedBy { it.network }
    return if (items.isEmpty()) LocalNodeListUiModel() else LocalNodeListUiModel(items)
}

internal fun projectStatusTrafficSummary(states: Map<String, InstanceState>): StatusTrafficSummary {
    if (states.isEmpty()) return StatusTrafficSummary()
    var rxTotal = 0L
    var txTotal = 0L
    var networkTrafficTotals: LinkedHashMap<String, NetworkTrafficBytes>? = null
    for ((instanceKey, state) in states) {
        val runningState = state as? InstanceState.Running ?: continue
        var networkRx = 0L
        var networkTx = 0L
        for (peer in runningState.info.peers) {
            for (conn in peer.conns) {
                val stats = conn.stats
                if (stats != null) {
                    networkRx += stats.rxBytesLong
                    networkTx += stats.txBytesLong
                }
            }
        }
        val totals = networkTrafficTotals ?: LinkedHashMap<String, NetworkTrafficBytes>().also { networkTrafficTotals = it }
        totals[instanceKey] = NetworkTrafficBytes(rxBytes = networkRx, txBytes = networkTx)
        rxTotal += networkRx
        txTotal += networkTx
    }
    val totals = networkTrafficTotals ?: return StatusTrafficSummary()
    return StatusTrafficSummary(
        rxTotal = rxTotal,
        txTotal = txTotal,
        networkTrafficTotals = totals,
    )
}

internal fun projectPeerLiveMetrics(
    states: Map<String, InstanceState>,
    savedNetworks: List<SavedNetwork> = emptyList(),
): Map<String, PeerLiveMetrics> {
    if (states.isEmpty()) return emptyMap()
    val savedById = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.id }
    val savedByName = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.config.networkName }
    var metrics: LinkedHashMap<String, PeerLiveMetrics>? = null
    for ((instanceKey, state) in states) {
        val runningState = state as? InstanceState.Running ?: continue
        val info = runningState.info
        if (info.routes.isEmpty()) continue
        val saved = savedById[instanceKey] ?: savedByName[instanceKey]
        val network = saved?.config?.networkName?.takeIf { it.isNotBlank() } ?: instanceKey
        val peersById =
            if (info.peers.isEmpty()) {
                emptyMap()
            } else {
                info.peers.associateBy { it.peerId }
            }
        val map = metrics ?: LinkedHashMap<String, PeerLiveMetrics>(info.routes.size).also { metrics = it }
        for (route in info.routes) {
            val conn = peersById[route.peerId]?.defaultConn
            map["$network-${route.peerId}"] =
                PeerLiveMetrics(
                    latencyBadge = peerLatencyBadge(conn?.stats?.latencyMs, route.pathLatency),
                    protoLabel = conn?.tunnel?.protoLabel,
                )
        }
    }
    return metrics ?: emptyMap()
}

internal fun projectLocalNodes(
    states: Map<String, InstanceState>,
    savedNetworks: List<SavedNetwork> = emptyList(),
): LocalNodeListUiModel = projectLocalNodesFromStates(states, savedNetworks)

private fun projectExitNodeSummaries(exitNodes: List<NetworkExitNodeUiModel>): ExitNodeSummaryListUiModel =
    if (exitNodes.isEmpty()) {
        ExitNodeSummaryListUiModel()
    } else {
        ExitNodeSummaryListUiModel(
            exitNodes.map { entry ->
                ExitNodeSummaryUiModel(
                    network = entry.network,
                    savedNetworkId = entry.savedNetworkId,
                    activePeerHostname = entry.activePeerHostname,
                    activePeerIp = entry.activePeerIp,
                    configuredExitNodes = entry.configuredExitNodes,
                    status = entry.status,
                    manualRoutesActive = entry.manualRoutesActive,
                    isHostingExitNode = entry.isHostingExitNode,
                )
            },
        )
    }

/** 节点详情弹窗按需解析结果：仅在用户点击打开弹窗时构建，只解析单个下一跳主机名而不分配全量映射表。 */
internal data class PeerDetailData(
    val network: String,
    val pair: PeerRoutePair,
    val nextHopHostname: String? = null,
    val magicDnsFqdn: String? = null,
    val pinKey: String? = null,
    val legacyPinKey: String? = null,
    val isPinned: Boolean = false,
)

private data class RunningNetworkEntry(
    val displayName: String,
    val info: NetworkInstanceRunningInfo,
    val saved: SavedNetwork?,
    val pinScope: String,
)

/**
 * 为对等节点生成跨重启稳定的置顶键：
 * 优先使用「稳定网络标识 + 归一化主机名」，若原始主机名为空则回退至 IPv4 地址；
 * 两者均缺失时返回 null（隐藏置顶入口，避免依赖会随重启变化的 peerId）。
 */
internal fun peerPinKey(
    network: String,
    rawHostname: String,
    ip: String?,
): String? {
    val normalizedNetwork = network.trim()
    if (normalizedNetwork.isEmpty()) return null
    val normalizedHost = rawHostname.trim().lowercase(Locale.ROOT)
    if (normalizedHost.isNotEmpty()) {
        return "$normalizedNetwork|host|$normalizedHost"
    }
    val normalizedIp = ip?.trim()?.takeIf { it.isNotEmpty() && it != "0.0.0.0" }
    if (normalizedIp != null) {
        return "$normalizedNetwork|ip|$normalizedIp"
    }
    return null
}

internal fun isPeerPinned(
    pinKey: String?,
    legacyPinKey: String?,
    pinnedPeers: Set<String>,
): Boolean = (pinKey != null && pinKey in pinnedPeers) || (legacyPinKey != null && legacyPinKey in pinnedPeers)

internal fun projectStatusUiState(
    states: Map<String, InstanceState>,
    savedNetworks: List<SavedNetwork> = emptyList(),
    pinnedPeers: Set<String> = emptySet(),
): StatusUiState {
    val savedById = savedNetworks.associateBy { it.id }
    val savedByName = savedNetworks.associateBy { it.config.networkName }
    val enabledNetworkCount = savedNetworks.count { it.enabled }
    val runningEntries =
        states.entries
            .mapNotNull { (instanceKey, state) ->
                val runningState = state as? InstanceState.Running ?: return@mapNotNull null
                val saved = savedById[instanceKey] ?: savedByName[instanceKey]
                val displayName = saved?.config?.networkName?.takeIf { it.isNotBlank() } ?: instanceKey
                val pinScope = saved?.id?.takeIf { it.isNotBlank() } ?: instanceKey
                RunningNetworkEntry(
                    displayName = displayName,
                    info = runningState.info,
                    saved = saved,
                    pinScope = pinScope,
                )
            }.sortedBy { it.displayName }
    val runningNetworks = runningEntries.map { entry -> entry.displayName }
    if (runningNetworks.isEmpty()) {
        val isStarting = states.values.any { it is InstanceState.Starting }
        val errorEntry = states.entries.firstOrNull { it.value is InstanceState.Error }
        val errorMessage = (errorEntry?.value as? InstanceState.Error)?.message
        val failedSaved = errorEntry?.key?.let { key -> savedById[key] ?: savedByName[key] }
        return StatusUiState(
            pinnedPeers = pinnedPeers,
            isStarting = isStarting,
            errorMessage = errorMessage,
            enabledNetworkCount = enabledNetworkCount,
            failedNetworkId = failedSaved?.id,
        )
    }
    val activeNetworks =
        runningEntries.map { entry ->
            ActiveNetworkMeta(
                displayName = entry.displayName,
                savedNetworkId = entry.saved?.id,
                networkingMethod = entry.saved?.config?.networkingMethod,
            )
        }
    val multi = runningNetworks.size > 1
    var hasDirectPeer = false
    val magicDnsZones = LinkedHashMap<String, String>()
    val networkPinScopes = LinkedHashMap<String, String>(runningNetworks.size)
    val peers = ArrayList<PeerRowUiModel>()
    val localNodes = ArrayList<LocalNodeUiModel>(runningNetworks.size)
    val exitNodes = ArrayList<NetworkExitNodeUiModel>(runningNetworks.size)
    val exitNodeSummaries = ArrayList<ExitNodeSummaryUiModel>(runningNetworks.size)
    val subnetRoutes = ArrayList<NetworkSubnetRoutesUiModel>(runningNetworks.size)
    for ((network, info, saved, pinScope) in runningEntries) {
        networkPinScopes[network] = pinScope
        localNodes.add(projectLocalNode(network, info))
        val config = saved?.config
        if (config?.enableMagicDns == true) {
            magicDnsZones[network] = TomlGenerator.effectiveDnsZone(config)
        }
        val manualRoutesActive = config?.enableManualRoutes == true && !config.routes.isNullOrEmpty()
        val acceptPeerSubnets = config?.acceptPeerSubnets ?: true
        val excludedSubnetSet =
            config
                ?.excludedPeerSubnets
                .orEmpty()
                .mapNotNullTo(HashSet()) { TunRoutePlanner.parseTargetCidr(it) }
        val configuredExitNodes =
            config
                ?.exitNodes
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val exitNodeIndex = TunRoutePlanner.ExitNodeIndex.from(configuredExitNodes)
        val exitCapableCandidates = ArrayList<ExitNodeCandidateUiModel>()
        val otherCandidates = ArrayList<ExitNodeCandidateUiModel>()
        val advertisedByCidr = LinkedHashMap<ParsedCidr, LinkedHashSet<String>>()

        for (pair in info.peerRoutePairs()) {
            val route = pair.route
            val isDirect = route.isDirect
            if (isDirect) hasDirectPeer = true
            val conn = pair.defaultConn
            val hostname = route.hostname.takeIf { it.isNotBlank() } ?: "peer-${route.peerId}"
            val peerIpv4Addr = route.ipv4Addr?.address?.addr
            val peerIp = route.ipv4Addr?.toIpString()
            val latencyBadge = peerLatencyBadge(conn?.stats?.latencyMs, route.pathLatency)
            val key = "$network-${route.peerId}"
            val pinKey = peerPinKey(network = pinScope, rawHostname = route.hostname, ip = peerIp)
            val legacyPinKey =
                if (network != pinScope) {
                    peerPinKey(network = network, rawHostname = route.hostname, ip = peerIp)
                        ?.takeIf { it != pinKey }
                } else {
                    null
                }
            val isPinned = isPeerPinned(pinKey = pinKey, legacyPinKey = legacyPinKey, pinnedPeers = pinnedPeers)
            peers.add(
                PeerRowUiModel(
                    key = key,
                    network = network,
                    peerId = route.peerId,
                    hostname = hostname,
                    ip = peerIp,
                    isDirect = isDirect,
                    isPublicServer = route.isPublicServer,
                    cost = route.cost,
                    protoLabel = conn?.tunnel?.protoLabel,
                    latencyBadge = latencyBadge,
                    showNetworkName = multi,
                    pinKey = pinKey,
                    legacyPinKey = legacyPinKey,
                    isPinned = isPinned,
                ),
            )
            var isExitCapable = false
            for (proxy in route.proxyCidrs) {
                val parsed = TunRoutePlanner.parseTargetCidr(proxy) ?: continue
                if (TunRoutePlanner.isDefaultRouteCidr(parsed)) {
                    isExitCapable = true
                } else if (TunRoutePlanner.isSafePeerProxyCidr(parsed, allowDefaultRoute = false)) {
                    advertisedByCidr.getOrPut(parsed) { LinkedHashSet() }.add(hostname)
                }
            }
            if (peerIp != null && peerIpv4Addr != null && (peerIpv4Addr and 0xFFFFFFFFL) != 0L) {
                val candidate =
                    ExitNodeCandidateUiModel(
                        key = key,
                        network = network,
                        peerId = route.peerId,
                        hostname = hostname,
                        ip = peerIp,
                        isExitCapable = isExitCapable,
                        isSelected = TunRoutePlanner.matchesExitNode(route, exitNodeIndex),
                        isDirect = isDirect,
                        latencyBadge = latencyBadge,
                    )
                if (isExitCapable) {
                    exitCapableCandidates.add(candidate)
                } else {
                    otherCandidates.add(candidate)
                }
            }
        }
        if (advertisedByCidr.isNotEmpty()) {
            val routeItems =
                advertisedByCidr.entries
                    .map { (parsedCidr, advertisingPeers) ->
                        val cidr = parsedCidr.format()
                        RemoteSubnetRouteUiModel(
                            key = "$network-$cidr",
                            network = network,
                            cidr = cidr,
                            advertisingPeers = advertisingPeers.toList(),
                            isExcluded = parsedCidr in excludedSubnetSet,
                        )
                    }.sortedBy { it.cidr }
            subnetRoutes.add(
                NetworkSubnetRoutesUiModel(
                    network = network,
                    savedNetworkId = saved?.id,
                    acceptPeerSubnets = acceptPeerSubnets,
                    manualRoutesActive = manualRoutesActive,
                    routes = routeItems,
                ),
            )
        }
        val rankedCandidates = exitCapableCandidates + otherCandidates
        val activeCandidate = rankedCandidates.firstOrNull { it.isSelected }
        val lastUsedExitNode =
            saved
                ?.lastUsedExitNode
                ?.trim()
                ?.takeIf { TunRoutePlanner.isValidExitNodeIpv4(it) }
        val lastUsedExitNodeHostname =
            lastUsedExitNode?.let { rememberedIp ->
                rankedCandidates
                    .firstOrNull { it.ip.equals(rememberedIp, ignoreCase = true) }
                    ?.hostname
            }
        val exitNodeStatus =
            when {
                configuredExitNodes.isEmpty() -> ExitNodeEffectiveStatus.NONE
                manualRoutesActive -> ExitNodeEffectiveStatus.OVERRIDDEN_BY_MANUAL_ROUTES
                activeCandidate == null -> ExitNodeEffectiveStatus.OFFLINE
                activeCandidate.isExitCapable -> ExitNodeEffectiveStatus.ACTIVE
                else -> ExitNodeEffectiveStatus.WAITING_ADVERTISE
            }
        val isHostingExitNode = config?.enableExitNode == true
        exitNodes.add(
            NetworkExitNodeUiModel(
                network = network,
                savedNetworkId = saved?.id,
                activePeerHostname = activeCandidate?.hostname,
                activePeerIp = activeCandidate?.ip,
                configuredExitNodes = configuredExitNodes,
                manualRoutesActive = manualRoutesActive,
                candidates = rankedCandidates,
                status = exitNodeStatus,
                isHostingExitNode = isHostingExitNode,
            ),
        )
        exitNodeSummaries.add(
            ExitNodeSummaryUiModel(
                network = network,
                savedNetworkId = saved?.id,
                activePeerHostname = activeCandidate?.hostname,
                activePeerIp = activeCandidate?.ip,
                configuredExitNodes = configuredExitNodes,
                status = exitNodeStatus,
                lastUsedExitNode = lastUsedExitNode,
                lastUsedExitNodeHostname = lastUsedExitNodeHostname,
                manualRoutesActive = manualRoutesActive,
                isHostingExitNode = isHostingExitNode,
            ),
        )
    }
    val (pinnedPeerRows, unpinnedPeerRows) = peers.partition { it.isPinned }
    return StatusUiState(
        runningNetworks = runningNetworks,
        activeNetworks = activeNetworks,
        localNodes = LocalNodeListUiModel(localNodes),
        magicDnsZones = magicDnsZones,
        networkPinScopes = networkPinScopes,
        peers = peers,
        exitNodes = exitNodes,
        exitNodeSummaries = ExitNodeSummaryListUiModel(exitNodeSummaries),
        subnetRoutes = subnetRoutes,
        filteredPeers = peers,
        pinnedPeerRows = pinnedPeerRows,
        unpinnedPeerRows = unpinnedPeerRows,
        pinnedPeers = pinnedPeers,
        hasDirectPeer = hasDirectPeer,
        hasMultiplePeerTypes = hasMultiplePeerTypes(peers),
        enabledNetworkCount = enabledNetworkCount,
    )
}

internal fun hasMultiplePeerTypes(peers: List<PeerRowUiModel>): Boolean {
    var hasP2p = false
    var hasRelay = false
    var hasPublicServer = false
    var typeCount = 0
    for (peer in peers) {
        when {
            peer.isPublicServer -> {
                if (!hasPublicServer) {
                    hasPublicServer = true
                    typeCount++
                }
            }

            peer.isDirect -> {
                if (!hasP2p) {
                    hasP2p = true
                    typeCount++
                }
            }

            else -> {
                if (!hasRelay) {
                    hasRelay = true
                    typeCount++
                }
            }
        }
        if (typeCount > 1) return true
    }
    return false
}

internal fun filterPeers(
    peers: List<PeerRowUiModel>,
    query: String,
    filter: PeerFilterType,
): List<PeerRowUiModel> {
    val trimmed = query.trim()
    if (trimmed.isEmpty() && filter == PeerFilterType.ALL) return peers
    return peers.filter { peer ->
        val matchesType =
            when (filter) {
                PeerFilterType.ALL -> true
                PeerFilterType.P2P -> peer.isDirect
                PeerFilterType.RELAY -> !peer.isDirect && !peer.isPublicServer
                PeerFilterType.PUBLIC_SERVER -> peer.isPublicServer
            }
        if (!matchesType) return@filter false
        if (trimmed.isEmpty()) return@filter true
        peer.hostname.contains(trimmed, ignoreCase = true) ||
            (peer.ip?.contains(trimmed, ignoreCase = true) == true) ||
            peer.network.contains(trimmed, ignoreCase = true) ||
            (peer.protoLabel?.contains(trimmed, ignoreCase = true) == true)
    }
}

internal fun resolvePeerDetail(
    running: List<Pair<String, NetworkInstanceRunningInfo>>,
    network: String,
    peerId: Long,
    magicDnsZones: Map<String, String> = emptyMap(),
    pinnedPeers: Set<String> = emptySet(),
    networkPinScopes: Map<String, String> = emptyMap(),
): PeerDetailData? {
    val info = running.firstOrNull { it.first == network }?.second ?: return null
    val route = info.routes.firstOrNull { it.peerId == peerId } ?: return null
    val peer = info.peers.firstOrNull { it.peerId == peerId }
    val nextHopHostname =
        if (route.nextHopPeerId != 0L && route.nextHopPeerId != route.peerId) {
            info.routes
                .firstOrNull { it.peerId == route.nextHopPeerId }
                ?.let { nextHop -> nextHop.hostname.takeIf { it.isNotBlank() } ?: "peer-${nextHop.peerId}" }
        } else {
            null
        }
    val magicDnsFqdn =
        resolveMagicDnsFqdn(
            hostname = route.hostname,
            dnsZone = magicDnsZones[network],
            isPublicServer = route.isPublicServer,
            hasIpv4 = route.ipv4Addr != null,
        )
    val pinScope = networkPinScopes[network]?.takeIf { it.isNotBlank() } ?: network
    val peerIp = route.ipv4Addr?.toIpString()
    val pinKey = peerPinKey(network = pinScope, rawHostname = route.hostname, ip = peerIp)
    val legacyPinKey =
        if (network != pinScope) {
            peerPinKey(network = network, rawHostname = route.hostname, ip = peerIp)
                ?.takeIf { it != pinKey }
        } else {
            null
        }
    return PeerDetailData(
        network = network,
        pair = PeerRoutePair(route = route, peer = peer),
        nextHopHostname = nextHopHostname,
        magicDnsFqdn = magicDnsFqdn,
        pinKey = pinKey,
        legacyPinKey = legacyPinKey,
        isPinned = isPeerPinned(pinKey = pinKey, legacyPinKey = legacyPinKey, pinnedPeers = pinnedPeers),
    )
}

internal fun resolvePeerDetailFromStates(
    states: Map<String, InstanceState>,
    network: String,
    peerId: Long,
    savedNetworks: List<SavedNetwork> = emptyList(),
    magicDnsZones: Map<String, String> = emptyMap(),
    pinnedPeers: Set<String> = emptySet(),
    networkPinScopes: Map<String, String> = emptyMap(),
): PeerDetailData? {
    val savedById = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.id }
    val savedByName = if (savedNetworks.isEmpty()) emptyMap() else savedNetworks.associateBy { it.config.networkName }
    val info =
        states.entries
            .firstNotNullOfOrNull { (instanceKey, state) ->
                val runningState = state as? InstanceState.Running ?: return@firstNotNullOfOrNull null
                val saved = savedById[instanceKey] ?: savedByName[instanceKey]
                val displayName = saved?.config?.networkName?.takeIf { it.isNotBlank() } ?: instanceKey
                if (displayName == network) runningState.info else null
            } ?: return null
    return resolvePeerDetail(
        running = listOf(network to info),
        network = network,
        peerId = peerId,
        magicDnsZones = magicDnsZones,
        pinnedPeers = pinnedPeers,
        networkPinScopes = networkPinScopes,
    )
}

internal fun resolveMagicDnsFqdn(
    hostname: String,
    dnsZone: String?,
    isPublicServer: Boolean,
    hasIpv4: Boolean,
): String? {
    if (isPublicServer || !hasIpv4) return null
    val normalizedZone = dnsZone?.trim()?.trimEnd('.').orEmpty()
    if (normalizedZone.isEmpty()) return null
    val normalizedHost = hostname.trim().trimEnd('.')
    if (normalizedHost.isEmpty()) return null
    return if (normalizedHost.endsWith(".$normalizedZone", ignoreCase = true)) {
        normalizedHost
    } else {
        "$normalizedHost.$normalizedZone"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun projectStatusUiStateFlow(
    states: StateFlow<Map<String, InstanceState>>,
    savedNetworks: Flow<List<SavedNetwork>> = flowOf(emptyList()),
    pinnedPeers: Flow<Set<String>> = flowOf(emptySet()),
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    projector: (Map<String, InstanceState>, List<SavedNetwork>, Set<String>) -> StatusUiState = ::projectStatusUiState,
): StateFlow<StatusUiState> =
    combine(
        states,
        savedNetworks.onStart { emit(emptyList()) },
        pinnedPeers.onStart { emit(emptySet()) }.distinctUntilChanged(),
    ) { stateMap, networks, pinned ->
        Triple(stateMap, networks, pinned)
    }.mapLatest { (stateMap, networks, pinned) -> projector(stateMap, networks, pinned) }
        .flowOn(dispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusUiState(),
        )

internal fun projectStatusTrafficSummaryFlow(
    states: StateFlow<Map<String, InstanceState>>,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<StatusTrafficSummary> =
    states
        .map(::projectStatusTrafficSummary)
        .flowOn(dispatcher)
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusTrafficSummary(),
        )

internal fun projectPeerLiveMetricsFlow(
    states: StateFlow<Map<String, InstanceState>>,
    savedNetworks: Flow<List<SavedNetwork>> = flowOf(emptyList()),
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<Map<String, PeerLiveMetrics>> =
    combine(
        states,
        savedNetworks.onStart { emit(emptyList()) },
        ::projectPeerLiveMetrics,
    ).flowOn(dispatcher)
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyMap(),
        )

internal fun projectLocalNodesFlow(
    states: StateFlow<Map<String, InstanceState>>,
    savedNetworks: Flow<List<SavedNetwork>> = flowOf(emptyList()),
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<LocalNodeListUiModel> =
    combine(
        states,
        savedNetworks.onStart { emit(emptyList()) },
        ::projectLocalNodesFromStates,
    ).flowOn(dispatcher)
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LocalNodeListUiModel(),
        )

/** 出口节点配置变更与单实例重载结果。 */
internal sealed interface ExitNodeMutationResult {
    data class Applied(
        val previousExitNode: String? = null,
    ) : ExitNodeMutationResult

    data object NoOp : ExitNodeMutationResult

    data object InvalidAddress : ExitNodeMutationResult

    data object ManualRoutesActive : ExitNodeMutationResult

    data object BlockedByRemoteExitNode : ExitNodeMutationResult

    data object BlockedByHostingExitNode : ExitNodeMutationResult

    data class ReloadFailed(
        val message: String? = null,
    ) : ExitNodeMutationResult
}

internal fun ExitNodeMutationResult.toErrorMessage(context: Context): String? =
    when (this) {
        is ExitNodeMutationResult.ReloadFailed -> {
            message?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.status_exit_node_toast_reload_failed)
        }

        ExitNodeMutationResult.ManualRoutesActive -> {
            context.getString(R.string.status_exit_node_toast_manual_routes)
        }

        ExitNodeMutationResult.InvalidAddress -> {
            context.getString(R.string.status_exit_node_toast_invalid)
        }

        ExitNodeMutationResult.BlockedByHostingExitNode -> {
            context.getString(R.string.status_exit_node_toast_remote_blocked_by_hosting)
        }

        ExitNodeMutationResult.BlockedByRemoteExitNode -> {
            context.getString(R.string.status_exit_node_toast_hosting_blocked_by_remote)
        }

        is ExitNodeMutationResult.Applied,
        ExitNodeMutationResult.NoOp,
        -> {
            null
        }
    }

internal fun exitNodePendingKey(
    savedNetworkId: String?,
    networkName: String,
): String = savedNetworkId ?: networkName

/** 原子跟踪正在执行变更的网络键集合，防止同一网络并发重复提交。 */
internal class PendingKeyTracker {
    private val _pendingKeys = MutableStateFlow<Set<String>>(emptySet())
    val pendingKeys: StateFlow<Set<String>> = _pendingKeys.asStateFlow()

    fun tryAcquire(key: String): Boolean {
        while (true) {
            val current = _pendingKeys.value
            if (key in current) return false
            if (_pendingKeys.compareAndSet(current, current + key)) return true
        }
    }

    fun release(key: String) {
        _pendingKeys.update { it - key }
    }

    fun launchIfIdle(
        scope: CoroutineScope,
        key: String,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        block: suspend () -> Unit,
    ): Boolean {
        if (!tryAcquire(key)) return false
        val released = AtomicBoolean(false)
        val releaseOnce = {
            if (released.compareAndSet(false, true)) {
                release(key)
            }
        }
        try {
            val job =
                scope.launch(dispatcher) {
                    try {
                        block()
                    } finally {
                        releaseOnce()
                    }
                }
            job.invokeOnCompletion { releaseOnce() }
        } catch (t: Throwable) {
            releaseOnce()
            throw t
        }
        return true
    }
}

private sealed interface SavedNetworkTransformResult<out R> {
    data class Abort<R>(
        val result: R,
    ) : SavedNetworkTransformResult<R>

    data class Update(
        val updated: SavedNetwork,
    ) : SavedNetworkTransformResult<Nothing>
}

private suspend fun <R> mutateSavedNetwork(
    networkName: String,
    savedNetworkId: String?,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    onNotFound: () -> R,
    guardManualRoutes: Boolean = true,
    onManualRoutesActive: () -> R = onNotFound,
    transform: (SavedNetwork) -> SavedNetworkTransformResult<R>,
    afterSave: suspend (SavedNetwork) -> R,
): R {
    val current =
        findTargetSavedNetwork(loadSavedNetworks(), savedNetworkId, networkName)
            ?: return onNotFound()
    if (guardManualRoutes && current.config.enableManualRoutes == true && !current.config.routes.isNullOrEmpty()) {
        return onManualRoutesActive()
    }
    return when (val step = transform(current)) {
        is SavedNetworkTransformResult.Abort -> {
            step.result
        }

        is SavedNetworkTransformResult.Update -> {
            saveNetwork(step.updated)
            afterSave(step.updated)
        }
    }
}

/**
 * 持久化并单实例重载出口节点选择：
 * - [peerIp] 非空时仅接受合法非零 IPv4 地址；
 * - 手动路由覆盖生效时拒绝自动修改；
 * - 实际配置未变化时跳过保存与重载；
 * - 等待 [reloadNetwork] 完成后再返回最终结果。
 */
internal suspend fun applyExitNodeSelection(
    networkName: String,
    peerIp: String?,
    savedNetworkId: String? = null,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    reloadNetwork: suspend (SavedNetwork) -> Result<Unit>,
): ExitNodeMutationResult {
    val normalizedIp = peerIp?.trim()
    if (normalizedIp != null && !TunRoutePlanner.isValidExitNodeIpv4(normalizedIp)) {
        return ExitNodeMutationResult.InvalidAddress
    }
    var previousExitNode: String? = null
    return mutateSavedNetwork(
        networkName = networkName,
        savedNetworkId = savedNetworkId,
        loadSavedNetworks = loadSavedNetworks,
        saveNetwork = saveNetwork,
        onNotFound = { ExitNodeMutationResult.NoOp },
        guardManualRoutes = true,
        onManualRoutesActive = { ExitNodeMutationResult.ManualRoutesActive },
        transform = { current ->
            if (normalizedIp != null && current.config.enableExitNode == true) {
                SavedNetworkTransformResult.Abort(ExitNodeMutationResult.BlockedByHostingExitNode)
            } else {
                val newExitNodes = normalizedIp?.let { listOf(it) }
                val currentNormalized =
                    current.config.exitNodes
                        .orEmpty()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                if (currentNormalized == newExitNodes.orEmpty()) {
                    SavedNetworkTransformResult.Abort(ExitNodeMutationResult.NoOp)
                } else {
                    previousExitNode = currentNormalized.firstOrNull { TunRoutePlanner.isValidExitNodeIpv4(it) }
                    val rememberedExitNode =
                        normalizedIp
                            ?: previousExitNode
                            ?: current.lastUsedExitNode
                    SavedNetworkTransformResult.Update(
                        current.copy(
                            config = current.config.copy(exitNodes = newExitNodes),
                            lastUsedExitNode = rememberedExitNode,
                        ),
                    )
                }
            }
        },
        afterSave = { updated ->
            val reloadResult = reloadNetwork(updated)
            if (reloadResult.isSuccess) {
                ExitNodeMutationResult.Applied(previousExitNode = previousExitNode)
            } else {
                ExitNodeMutationResult.ReloadFailed(reloadResult.exceptionOrNull()?.message)
            }
        },
    )
}

/**
 * 持久化并单实例重载「本机作为出口节点运行」开关（[NetworkConfig.enableExitNode]）：
 * - 已配置远端出口节点时禁止新开启本机托管，但始终允许关闭（停止托管）；
 * - 实际配置未变化时跳过保存与重载；
 * - 等待 [reloadNetwork] 完成后再返回最终结果。
 */
internal suspend fun applyRunAsExitNode(
    networkName: String,
    enable: Boolean,
    savedNetworkId: String? = null,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    reloadNetwork: suspend (SavedNetwork) -> Result<Unit>,
): ExitNodeMutationResult =
    mutateSavedNetwork(
        networkName = networkName,
        savedNetworkId = savedNetworkId,
        loadSavedNetworks = loadSavedNetworks,
        saveNetwork = saveNetwork,
        onNotFound = { ExitNodeMutationResult.NoOp },
        guardManualRoutes = false,
        transform = { current ->
            val currentlyEnabled = current.config.enableExitNode == true
            when {
                enable &&
                    current.config.exitNodes
                        .orEmpty()
                        .any { it.isNotBlank() } -> {
                    SavedNetworkTransformResult.Abort(ExitNodeMutationResult.BlockedByRemoteExitNode)
                }

                currentlyEnabled == enable -> {
                    SavedNetworkTransformResult.Abort(ExitNodeMutationResult.NoOp)
                }

                else -> {
                    SavedNetworkTransformResult.Update(
                        current.copy(
                            config = current.config.copy(enableExitNode = enable),
                        ),
                    )
                }
            }
        },
        afterSave = { updated ->
            val reloadResult = reloadNetwork(updated)
            if (reloadResult.isSuccess) {
                ExitNodeMutationResult.Applied()
            } else {
                ExitNodeMutationResult.ReloadFailed(reloadResult.exceptionOrNull()?.message)
            }
        },
    )

private fun findTargetSavedNetwork(
    savedNetworks: List<SavedNetwork>,
    savedNetworkId: String?,
    networkName: String,
): SavedNetwork? =
    if (savedNetworkId != null) {
        savedNetworks.firstOrNull { it.id == savedNetworkId }
    } else {
        savedNetworks.firstOrNull { it.config.networkName == networkName }
    }

/**
 * 持久化并热更新指定运行中网络的「接收对端子网路由」开关（不重启 Rust 核心实例）：
 * - 优先按 [savedNetworkId] 精确查找目标网络，仅在 [savedNetworkId] 为 null 时回退按 [networkName] 查找；
 * - 手动路由覆盖生效时拒绝自动修改；
 * - 值未变化时跳过保存与 TUN 重建。
 */
internal suspend fun applyAcceptPeerSubnets(
    networkName: String,
    accept: Boolean,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    updateSubnetRouting: (SavedNetwork) -> Unit,
    savedNetworkId: String? = null,
): Boolean =
    mutateSavedNetwork(
        networkName = networkName,
        savedNetworkId = savedNetworkId,
        loadSavedNetworks = loadSavedNetworks,
        saveNetwork = saveNetwork,
        onNotFound = { false },
        guardManualRoutes = true,
        transform = { current ->
            if (current.config.acceptPeerSubnets == accept) {
                SavedNetworkTransformResult.Abort(false)
            } else {
                SavedNetworkTransformResult.Update(
                    current.copy(config = current.config.copy(acceptPeerSubnets = accept)),
                )
            }
        },
        afterSave = { updated ->
            updateSubnetRouting(updated)
            true
        },
    )

/**
 * 持久化并热更新指定运行中网络的单条远端子网排除状态（不重启 Rust 核心实例）：
 * - 优先按 [savedNetworkId] 精确查找目标网络，仅在 [savedNetworkId] 为 null 时回退按 [networkName] 查找；
 * - 通过 [TunRoutePlanner.normalizeTargetCidr] 归一化 CIDR（支持 NAT 映射目标）；
 * - 拒绝非法 CIDR 与默认路由；手动路由覆盖生效时拒绝自动修改；
 * - 归一化列表未变化时跳过保存与 TUN 重建。
 */
internal suspend fun applyToggleExcludedSubnet(
    networkName: String,
    cidr: String,
    included: Boolean,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    updateSubnetRouting: (SavedNetwork) -> Unit,
    savedNetworkId: String? = null,
): Boolean {
    val normalized = TunRoutePlanner.normalizeTargetCidr(cidr) ?: return false
    if (!TunRoutePlanner.isSafeRemoteSubnetCidr(normalized)) return false
    return mutateSavedNetwork(
        networkName = networkName,
        savedNetworkId = savedNetworkId,
        loadSavedNetworks = loadSavedNetworks,
        saveNetwork = saveNetwork,
        onNotFound = { false },
        guardManualRoutes = true,
        transform = { current ->
            val currentNormalized =
                current.config.excludedPeerSubnets
                    .mapNotNull { TunRoutePlanner.normalizeTargetCidr(it) }
                    .distinct()
                    .sorted()
            val nextExcluded =
                if (included) {
                    currentNormalized.filterNot { it == normalized }
                } else {
                    (currentNormalized + normalized).distinct().sorted()
                }
            if (nextExcluded == currentNormalized) {
                SavedNetworkTransformResult.Abort(false)
            } else {
                SavedNetworkTransformResult.Update(
                    current.copy(config = current.config.copy(excludedPeerSubnets = nextExcluded)),
                )
            }
        },
        afterSave = { updated ->
            updateSubnetRouting(updated)
            true
        },
    )
}

internal fun findSubnetRouteGroup(
    subnetRoutes: List<NetworkSubnetRoutesUiModel>,
    savedNetworkId: String?,
    networkName: String,
): NetworkSubnetRoutesUiModel? =
    subnetRoutes.firstOrNull { entry ->
        if (savedNetworkId != null) {
            entry.savedNetworkId == savedNetworkId
        } else {
            entry.network == networkName
        }
    }

internal suspend fun executeSubnetMutation(mutate: suspend () -> Boolean): Boolean =
    try {
        mutate()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

internal fun filterStatusUiStateFlow(
    baseState: StateFlow<StatusUiState>,
    searchQuery: StateFlow<String>,
    filterType: StateFlow<PeerFilterType>,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<StatusUiState> =
    combine(baseState, searchQuery, filterType) { state, query, filter ->
        val filtered = filterPeers(state.peers, query, filter)
        if (filtered === state.filteredPeers) {
            state
        } else {
            val (pinnedRows, unpinnedRows) = filtered.partition { it.isPinned }
            state.copy(
                filteredPeers = filtered,
                pinnedPeerRows = pinnedRows,
                unpinnedPeerRows = unpinnedRows,
            )
        }
    }.flowOn(dispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusUiState(),
        )

@OptIn(ExperimentalCoroutinesApi::class)
internal fun deriveSelectedPeerDetailFlow(
    states: StateFlow<Map<String, InstanceState>>,
    uiState: StateFlow<StatusUiState>,
    selectedPeerKey: MutableStateFlow<Pair<String, Long>?>,
    savedNetworks: Flow<List<SavedNetwork>> = flowOf(emptyList()),
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<PeerDetailData?> =
    selectedPeerKey
        .flatMapLatest { key ->
            if (key == null) {
                flowOf(null)
            } else {
                combine(
                    states,
                    savedNetworks,
                    uiState,
                ) { stateMap, networks, state ->
                    val detail =
                        resolvePeerDetailFromStates(
                            states = stateMap,
                            network = key.first,
                            peerId = key.second,
                            savedNetworks = networks,
                            magicDnsZones = state.magicDnsZones,
                            pinnedPeers = state.pinnedPeers,
                            networkPinScopes = state.networkPinScopes,
                        )
                    if (detail == null) {
                        selectedPeerKey.compareAndSet(key, null)
                    }
                    detail
                }
            }
        }.flowOn(dispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

internal fun shouldEnableSharedPulse(
    hasDirectPeer: Boolean,
    isPeerDetailOpen: Boolean,
    showExitNodePicker: Boolean,
    showSubnetRoutesSheet: Boolean,
): Boolean =
    hasDirectPeer &&
        !isPeerDetailOpen &&
        !showExitNodePicker &&
        !showSubnetRoutesSheet

/**
 * 流量速率采样器：直接复用后台聚合好的 [StatusTrafficSummary.networkTrafficTotals]，
 * 按网络独立计算增量并除以实际单调经过时间，维护 60 拍滚动历史，避免网络切换、计数器重置或后台恢复产生伪峰值。
 */
internal class TrafficRateTracker(
    private val historyLen: Int = HISTORY_LEN,
    private val clockMs: () -> Long = {
        runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }
    },
    private val minElapsedMs: Long = MIN_ELAPSED_MS,
    private val maxElapsedMs: Long = MAX_ELAPSED_MS,
) {
    private val rxHistoryDeque = ArrayDeque<Long>(historyLen)
    private val txHistoryDeque = ArrayDeque<Long>(historyLen)

    private val _rxRateHistory = MutableStateFlow<List<Long>>(emptyList())
    val rxRateHistory: StateFlow<List<Long>> = _rxRateHistory.asStateFlow()

    private val _txRateHistory = MutableStateFlow<List<Long>>(emptyList())
    val txRateHistory: StateFlow<List<Long>> = _txRateHistory.asStateFlow()

    private var lastSnapshots: Map<String, NetworkTrafficBytes> = emptyMap()
    private var lastSampleTimeMs: Long? = null

    /** 重置采样基线并清空历史（服务停止或尚无运行中实例时调用），避免下次启动残留旧曲线或产生跳变峰值。 */
    fun resetBaseline() {
        lastSnapshots = emptyMap()
        lastSampleTimeMs = null
        rxHistoryDeque.clear()
        txHistoryDeque.clear()
        _rxRateHistory.value = emptyList()
        _txRateHistory.value = emptyList()
    }

    /** 根据已聚合的 [StatusTrafficSummary] 按网络计算增量与实际耗时速率并记录一拍样本。 */
    fun sample(summary: StatusTrafficSummary) {
        if (summary.networkTrafficTotals.isEmpty()) {
            resetBaseline()
            return
        }
        val currentSnapshots = summary.networkTrafficTotals
        val nowMs = clockMs()
        val prevTimeMs = lastSampleTimeMs

        val rxRate: Long
        val txRate: Long
        if (prevTimeMs == null || lastSnapshots.isEmpty()) {
            rxRate = 0L
            txRate = 0L
            lastSnapshots = currentSnapshots
            lastSampleTimeMs = nowMs
        } else {
            val elapsedMs = nowMs - prevTimeMs
            if (elapsedMs < 0L || elapsedMs > maxElapsedMs) {
                // 长时间后台切回或时钟回退：刷新基线并发射 0 B/s，避免把后台累计字节除以短间隔造成假峰值
                rxRate = 0L
                txRate = 0L
                lastSnapshots = currentSnapshots
                lastSampleTimeMs = nowMs
            } else if (elapsedMs < minElapsedMs) {
                // 极短时间内快速生命周期重入：跳过除法，保留上一拍基线与历史
                return
            } else {
                var rxDelta = 0L
                var txDelta = 0L
                for ((network, current) in currentSnapshots) {
                    val previous = lastSnapshots[network] ?: continue
                    if (current.rxBytes > previous.rxBytes) {
                        rxDelta += current.rxBytes - previous.rxBytes
                    }
                    if (current.txBytes > previous.txBytes) {
                        txDelta += current.txBytes - previous.txBytes
                    }
                }
                rxRate = (rxDelta * 1_000.0 / elapsedMs).roundToLong().coerceAtLeast(0L)
                txRate = (txDelta * 1_000.0 / elapsedMs).roundToLong().coerceAtLeast(0L)
                lastSnapshots = currentSnapshots
                lastSampleTimeMs = nowMs
            }
        }

        val rxWasFullAndZero = rxRate == 0L && rxHistoryDeque.size >= historyLen && _rxRateHistory.value.all { it == 0L }
        if (rxHistoryDeque.size >= historyLen) rxHistoryDeque.removeFirst()
        rxHistoryDeque.addLast(rxRate)
        if (!rxWasFullAndZero) {
            _rxRateHistory.value = rxHistoryDeque.toList()
        }

        val txWasFullAndZero = txRate == 0L && txHistoryDeque.size >= historyLen && _txRateHistory.value.all { it == 0L }
        if (txHistoryDeque.size >= historyLen) txHistoryDeque.removeFirst()
        txHistoryDeque.addLast(txRate)
        if (!txWasFullAndZero) {
            _txRateHistory.value = txHistoryDeque.toList()
        }
    }

    companion object {
        internal const val HISTORY_LEN = 60
        internal const val TICK_SEC = 2L
        internal const val TICK_INTERVAL_MS = TICK_SEC * 1_000L
        internal const val MIN_ELAPSED_MS = 500L
        internal const val MAX_ELAPSED_MS = TICK_INTERVAL_MS * 3L
    }
}

/**
 * 根据 [serviceRunning] 与生命周期状态门控 2 秒流量速率轮询：
 * - 服务未运行时立即重置采样基线并清空历史，不启动周期性协程唤醒；
 * - 服务运行时仅在 [Lifecycle.State.RESUMED] 期间立即采样首拍，随后按 [intervalMs] 节拍调用 [onTick]。
 */
internal suspend fun runStatusRatePolling(
    lifecycle: Lifecycle,
    serviceRunning: Boolean,
    intervalMs: Long = TrafficRateTracker.TICK_INTERVAL_MS,
    onResetBaseline: () -> Unit,
    onTick: () -> Unit,
) {
    if (!serviceRunning) {
        onResetBaseline()
        return
    }
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        while (true) {
            onTick()
            delay(intervalMs)
        }
    }
}

/** 测试用状态页根内容重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalStatusScreenContentCompositionObserver = staticCompositionLocalOf<(() -> Unit)?> { null }

/** 测试用重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalPeerRowCompositionObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 测试用出口节点选项行重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalExitNodeOptionRowCompositionObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 测试用本机节点卡片重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalNodeInfoCardCompositionObserver = staticCompositionLocalOf<(() -> Unit)?> { null }

/** 测试用出口节点摘要卡重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalExitNodeSummaryCardCompositionObserver = staticCompositionLocalOf<(() -> Unit)?> { null }

/** 状态页 ViewModel：汇总全部运行中实例的流量并在后台线程投影不可变 UI 状态。 */
class StatusViewModel(
    val container: AppContainer,
    projectionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val reloadNetwork: suspend (SavedNetwork) -> Result<Unit> = { updated ->
        container.vpnController.startNetworkAndAwait(updated)
    },
) : ViewModel() {
    val states = container.engine.states
    val topologyStates = container.engine.topologyStates
    val lifecycleState = container.vpnController.lifecycleState
    val serviceRunning = container.vpnController.serviceRunning
    val isNetworkAvailable = container.vpnController.isNetworkAvailable
    val serviceErrors = container.vpnController.serviceErrors

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchActive = MutableStateFlow(false)
    val searchActive: StateFlow<Boolean> = _searchActive.asStateFlow()

    private val _selectedFilter = MutableStateFlow(PeerFilterType.ALL)
    val selectedFilter: StateFlow<PeerFilterType> = _selectedFilter.asStateFlow()

    private val _selectedPeerKey = MutableStateFlow<Pair<String, Long>?>(null)
    val selectedPeerKey: StateFlow<Pair<String, Long>?> = _selectedPeerKey.asStateFlow()

    private val exitNodePendingTracker = PendingKeyTracker()
    val pendingExitNodeNetworks: StateFlow<Set<String>> = exitNodePendingTracker.pendingKeys

    private val baseUiState: StateFlow<StatusUiState> =
        projectStatusUiStateFlow(
            states = topologyStates,
            savedNetworks = container.networksRepository.networks,
            pinnedPeers =
                container.settingsRepository.settings
                    .map { it.pinnedPeers }
                    .distinctUntilChanged(),
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    /** 实时流量汇总流：仅由 TrafficCard 与 TrafficRateTracker 订阅。 */
    val trafficSummary: StateFlow<StatusTrafficSummary> =
        projectStatusTrafficSummaryFlow(
            states = states,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    /** 对等节点实时遥测流（延迟与协议标签）：仅由叶节点 PeerRow / ExitNodeOptionRow 按 key 局部订阅。 */
    val peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>> =
        projectPeerLiveMetricsFlow(
            states = states,
            savedNetworks = container.networksRepository.networks,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    /** 本机节点元数据流（STUN NAT、公网 IP、监听端口）：仅由 NodeInfoCard 局部订阅。 */
    val localNodes: StateFlow<LocalNodeListUiModel> =
        projectLocalNodesFlow(
            states = states,
            savedNetworks = container.networksRepository.networks,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    internal val selectedPeerDetail: StateFlow<PeerDetailData?> =
        deriveSelectedPeerDetailFlow(
            states = states,
            uiState = baseUiState,
            selectedPeerKey = _selectedPeerKey,
            savedNetworks = container.networksRepository.networks,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    /** 切换或清空指定运行中网络的出口节点，持久化到 DataStore 后等待单实例重载完成。 */
    fun selectExitNode(
        networkName: String,
        peerIp: String?,
        savedNetworkId: String? = null,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        val resolvedId =
            savedNetworkId
                ?: uiState.value.exitNodes
                    .firstOrNull { it.network == networkName }
                    ?.savedNetworkId
        val pendingKey = exitNodePendingKey(resolvedId, networkName)
        exitNodePendingTracker.launchIfIdle(viewModelScope, pendingKey) {
            val result =
                applyExitNodeSelection(
                    networkName = networkName,
                    peerIp = peerIp,
                    savedNetworkId = resolvedId,
                    loadSavedNetworks = { container.networksRepository.getAll() },
                    saveNetwork = { updated -> container.networksRepository.save(updated) },
                    reloadNetwork = reloadNetwork,
                )
            if (onFeedback == null) return@launchIfIdle
            when (result) {
                is ExitNodeMutationResult.Applied -> {
                    val msg =
                        if (peerIp.isNullOrBlank()) {
                            container.appContext.getString(R.string.status_exit_node_toast_cleared)
                        } else {
                            val group =
                                uiState.value.exitNodes.firstOrNull {
                                    if (resolvedId != null) it.savedNetworkId == resolvedId else it.network == networkName
                                }
                            val candidate =
                                group?.candidates?.firstOrNull { it.ip.equals(peerIp.trim(), ignoreCase = true) }
                            if (candidate?.isExitCapable == true) {
                                container.appContext.getString(
                                    R.string.status_exit_node_toast_applied,
                                    candidate.hostname,
                                )
                            } else {
                                container.appContext.getString(
                                    R.string.status_exit_node_toast_waiting,
                                    candidate?.hostname ?: peerIp.trim(),
                                )
                            }
                        }
                    onFeedback(msg)
                }

                else -> {
                    result.toErrorMessage(container.appContext)?.let(onFeedback)
                }
            }
        }
    }

    /** 一键关闭当前出口节点，或在清空态下快速恢复上次记忆的出口节点。 */
    fun toggleExitNode(
        networkName: String,
        savedNetworkId: String? = null,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        val summary =
            uiState.value.exitNodeSummaries.items
                .firstOrNull {
                    if (savedNetworkId != null) it.savedNetworkId == savedNetworkId else it.network == networkName
                } ?: return
        if (summary.manualRoutesActive) {
            onFeedback?.invoke(container.appContext.getString(R.string.status_exit_node_toast_manual_routes))
            return
        }
        val targetIp =
            if (summary.configuredExitNodes.isNotEmpty()) {
                null
            } else {
                summary.lastUsedExitNode ?: return
            }
        selectExitNode(
            networkName = networkName,
            peerIp = targetIp,
            savedNetworkId = savedNetworkId ?: summary.savedNetworkId,
            onFeedback = onFeedback,
        )
    }

    /** 切换指定运行中网络的「本机作为出口节点运行」开关，持久化到 DataStore 后等待单实例重载完成。 */
    fun setRunAsExitNode(
        networkName: String,
        enable: Boolean,
        savedNetworkId: String? = null,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        val resolvedId =
            savedNetworkId
                ?: uiState.value.exitNodes
                    .firstOrNull { it.network == networkName }
                    ?.savedNetworkId
        val pendingKey = exitNodePendingKey(resolvedId, networkName)
        exitNodePendingTracker.launchIfIdle(viewModelScope, pendingKey) {
            val result =
                applyRunAsExitNode(
                    networkName = networkName,
                    enable = enable,
                    savedNetworkId = resolvedId,
                    loadSavedNetworks = { container.networksRepository.getAll() },
                    saveNetwork = { updated -> container.networksRepository.save(updated) },
                    reloadNetwork = reloadNetwork,
                )
            if (onFeedback == null) return@launchIfIdle
            when (result) {
                is ExitNodeMutationResult.Applied -> {
                    val msg =
                        if (enable) {
                            container.appContext.getString(R.string.status_exit_node_toast_hosting_enabled)
                        } else {
                            container.appContext.getString(R.string.status_exit_node_toast_hosting_stopped)
                        }
                    onFeedback(msg)
                }

                else -> {
                    result.toErrorMessage(container.appContext)?.let(onFeedback)
                }
            }
        }
    }

    private fun findSubnetRouteGroup(
        savedNetworkId: String?,
        networkName: String,
    ): NetworkSubnetRoutesUiModel? = findSubnetRouteGroup(uiState.value.subnetRoutes, savedNetworkId, networkName)

    private fun launchSubnetMutation(
        networkName: String,
        savedNetworkId: String?,
        onFeedback: ((String) -> Unit)?,
        mutate: suspend () -> Boolean,
        failureMessage: (NetworkSubnetRoutesUiModel?) -> String,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val applied = executeSubnetMutation(mutate)
            if (!applied && onFeedback != null) {
                val group = findSubnetRouteGroup(savedNetworkId, networkName)
                onFeedback(failureMessage(group))
            }
        }
    }

    /** 切换指定运行中网络的「接收对端子网路由」开关，持久化后仅热重建 TUN（不重启核心引擎）。 */
    fun setAcceptPeerSubnets(
        networkName: String,
        accept: Boolean,
        savedNetworkId: String? = null,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        launchSubnetMutation(
            networkName = networkName,
            savedNetworkId = savedNetworkId,
            onFeedback = onFeedback,
            mutate = {
                applyAcceptPeerSubnets(
                    networkName = networkName,
                    accept = accept,
                    savedNetworkId = savedNetworkId,
                    loadSavedNetworks = { container.networksRepository.getAll() },
                    saveNetwork = { updated -> container.networksRepository.save(updated) },
                    updateSubnetRouting = { updated -> container.vpnController.updateSubnetRouting(updated) },
                )
            },
            failureMessage = { group ->
                if (group?.manualRoutesActive == true) {
                    container.appContext.getString(R.string.status_subnet_routes_toast_manual_routes)
                } else {
                    container.appContext.getString(R.string.status_subnet_routes_toast_save_failed)
                }
            },
        )
    }

    /** 切换指定运行中网络单条远端子网的启用/排除状态，持久化后仅热重建 TUN（不重启核心引擎）。 */
    fun setRemoteSubnetIncluded(
        networkName: String,
        cidr: String,
        included: Boolean,
        savedNetworkId: String? = null,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        launchSubnetMutation(
            networkName = networkName,
            savedNetworkId = savedNetworkId,
            onFeedback = onFeedback,
            mutate = {
                applyToggleExcludedSubnet(
                    networkName = networkName,
                    cidr = cidr,
                    included = included,
                    savedNetworkId = savedNetworkId,
                    loadSavedNetworks = { container.networksRepository.getAll() },
                    saveNetwork = { updated -> container.networksRepository.save(updated) },
                    updateSubnetRouting = { updated -> container.vpnController.updateSubnetRouting(updated) },
                )
            },
            failureMessage = { group ->
                val normalized = TunRoutePlanner.normalizeTargetCidr(cidr)
                when {
                    group?.manualRoutesActive == true -> {
                        container.appContext.getString(R.string.status_subnet_routes_toast_manual_routes)
                    }

                    normalized == null || !TunRoutePlanner.isSafeRemoteSubnetCidr(normalized) -> {
                        container.appContext.getString(R.string.status_subnet_routes_toast_invalid_cidr)
                    }

                    else -> {
                        container.appContext.getString(R.string.status_subnet_routes_toast_save_failed)
                    }
                }
            },
        )
    }

    val uiState: StateFlow<StatusUiState> =
        filterStatusUiStateFlow(
            baseState = baseUiState,
            searchQuery = _searchQuery,
            filterType = _selectedFilter,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    fun openSearch() {
        _searchActive.value = true
    }

    fun closeSearch() {
        _searchActive.value = false
        _searchQuery.value = ""
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setFilter(filter: PeerFilterType) {
        _selectedFilter.value = filter
    }

    fun resetPeerFilters() {
        _searchActive.value = false
        _searchQuery.value = ""
        _selectedFilter.value = PeerFilterType.ALL
    }

    fun selectPeer(
        network: String,
        peerId: Long,
    ) {
        _selectedPeerKey.value = network to peerId
    }

    fun clearSelectedPeer() {
        _selectedPeerKey.value = null
    }

    /** 切换指定对等节点的置顶状态并持久化到 DataStore。 */
    fun togglePinnedPeer(
        pinKey: String,
        legacyPinKey: String? = null,
    ) {
        if (pinKey.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsRepository.togglePinnedPeer(pinKey, legacyPinKey)
        }
    }

    /** 切换全局「允许局域网访问」开关并持久化到 DataStore，由 VpnController 自动防抖热重建 TUN。 */
    fun setAllowLanAccess(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsRepository.setAllowLanAccess(enabled)
        }
    }

    private val rateTracker = TrafficRateTracker()

    val rxRateHistory: StateFlow<List<Long>> = rateTracker.rxRateHistory
    val txRateHistory: StateFlow<List<Long>> = rateTracker.txRateHistory

    /** 重置流量速率采样基线（服务停止时调用）。 */
    fun resetRateBaseline() {
        rateTracker.resetBaseline()
    }

    /** 由 UI 周期调用：直接复用后台聚合好的 [StatusTrafficSummary] 计算速率。 */
    fun tick() {
        rateTracker.sample(trafficSummary.value)
    }

    /** 重试启动已勾选的网络；若无勾选网络或当前无网络连接，通过 [onError] 返回错误文案。 */
    fun retry(onError: (String) -> Unit) {
        viewModelScope.launch {
            val enabledNetworks =
                container.networksRepository.networks
                    .first()
                    .filter { it.enabled }
            container.vpnController
                .startService(enabledNetworks)
                .exceptionOrNull()
                ?.message
                ?.let(onError)
        }
    }

    /**
     * 切换到代理 / Clash 模式（原子关闭 VPN 并开启 SOCKS5）后立即重试启动已勾选网络。
     * 在 viewModelScope 中执行，避免导航至 Clash 帮助页时取消写入。
     */
    fun switchToProxyModeAndRetry(
        onStarted: () -> Unit,
        onError: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val error = container.switchToProxyModeAndStartEnabledNetworks()
            if (error != null) {
                onError(error)
            } else {
                onStarted()
            }
        }
    }
}

/** 状态页：Calm Instrument 风格，汇总全部运行中网络的本机信息 / 流量 / 对等节点。 */
@Composable
fun StatusScreen(
    container: AppContainer,
    onOpenLogs: () -> Unit = {},
    onOpenNetworks: () -> Unit = {},
    onEditNetwork: (String) -> Unit = {},
    onOpenClashHelp: (() -> Unit)? = null,
) {
    val vm: StatusViewModel = viewModel { StatusViewModel(container) }
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val lifecycleState by vm.lifecycleState.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val isNetworkAvailable by vm.isNetworkAvailable.collectAsStateWithLifecycle()
    val searchActive by vm.searchActive.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val selectedFilter by vm.selectedFilter.collectAsStateWithLifecycle()
    val pendingExitNodeNetworks by vm.pendingExitNodeNetworks.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val exitNodeSheetSnackbarHostState = remember { SnackbarHostState() }
    val subnetRoutesSheetSnackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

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

    val onProxyModeEnabled =
        rememberProxyModeEnabledFeedback(
            onOpenClashHelp = onOpenClashHelp,
            onShowSnackbar = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
        )

    val retryWithPermission =
        rememberWithVpnPermission(
            enabled = enableVpn,
            onDenied = { haptics.reject() },
            onUseProxyMode = {
                vm.switchToProxyModeAndRetry(
                    onStarted = onProxyModeEnabled,
                    onError = { message ->
                        haptics.reject()
                        scope.launch { snackbarHostState.showSnackbar(message) }
                    },
                )
            },
        ) {
            vm.retry { message ->
                haptics.reject()
                scope.launch { snackbarHostState.showSnackbar(message) }
            }
        }

    LaunchedEffect(Unit) {
        vm.serviceErrors.collect { message ->
            haptics.reject()
            snackbarHostState.showSnackbar(message)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(lifecycleOwner, serviceRunning, vm) {
        if (serviceRunning) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.trafficSummary.collect {}
            }
        }
    }

    LaunchedEffect(lifecycleOwner, serviceRunning) {
        runStatusRatePolling(
            lifecycle = lifecycleOwner.lifecycle,
            serviceRunning = serviceRunning,
            onResetBaseline = vm::resetRateBaseline,
            onTick = vm::tick,
        )
    }

    val showStatusSnackbar: (SnackbarHostState, String) -> Unit = { hostState, msg ->
        scope.launch {
            hostState.currentSnackbarData?.dismiss()
            hostState.showSnackbar(msg)
        }
    }

    StatusScreenContent(
        uiState = uiState,
        serviceRunning = serviceRunning,
        isNetworkAvailable = isNetworkAvailable,
        rxRateHistory = vm.rxRateHistory,
        txRateHistory = vm.txRateHistory,
        trafficSummary = vm.trafficSummary,
        peerLiveMetrics = vm.peerLiveMetrics,
        localNodes = vm.localNodes,
        snackbarHostState = snackbarHostState,
        exitNodeSheetSnackbarHostState = exitNodeSheetSnackbarHostState,
        subnetRoutesSheetSnackbarHostState = subnetRoutesSheetSnackbarHostState,
        pendingExitNodeNetworks = pendingExitNodeNetworks,
        onSelectExitNode = { savedNetworkId, networkName, peerIp ->
            vm.selectExitNode(networkName, peerIp, savedNetworkId) { msg ->
                showStatusSnackbar(snackbarHostState, msg)
            }
        },
        onToggleExitNode = { savedNetworkId, networkName ->
            vm.toggleExitNode(networkName, savedNetworkId) { msg ->
                showStatusSnackbar(snackbarHostState, msg)
            }
        },
        onSetRunAsExitNode = { savedNetworkId, networkName, enable ->
            vm.setRunAsExitNode(networkName, enable, savedNetworkId) { msg ->
                showStatusSnackbar(snackbarHostState, msg)
            }
        },
        onToggleRunAsExitNodeInSheet = { savedNetworkId, networkName, enable ->
            vm.setRunAsExitNode(networkName, enable, savedNetworkId) { msg ->
                showStatusSnackbar(exitNodeSheetSnackbarHostState, msg)
            }
        },
        allowLanAccess = allowLanAccess,
        onToggleAllowLanAccess = vm::setAllowLanAccess,
        onToggleAcceptPeerSubnets = { savedNetworkId, networkName, accept ->
            vm.setAcceptPeerSubnets(networkName, accept, savedNetworkId) { msg ->
                showStatusSnackbar(subnetRoutesSheetSnackbarHostState, msg)
            }
        },
        onToggleRemoteSubnet = { savedNetworkId, networkName, cidr, included ->
            vm.setRemoteSubnetIncluded(networkName, cidr, included, savedNetworkId) { msg ->
                showStatusSnackbar(subnetRoutesSheetSnackbarHostState, msg)
            }
        },
        lifecycleState = lifecycleState,
        searchActive = searchActive,
        onOpenSearch = vm::openSearch,
        onCloseSearch = vm::closeSearch,
        searchQuery = searchQuery,
        onSearchQueryChange = vm::setSearchQuery,
        selectedFilter = selectedFilter,
        onFilterChange = vm::setFilter,
        onResetFilters = vm::resetPeerFilters,
        selectedPeerDetail = vm.selectedPeerDetail,
        onSelectPeer = vm::selectPeer,
        onDismissPeerDetail = vm::clearSelectedPeer,
        onTogglePinPeer = vm::togglePinnedPeer,
        onOpenLogs = onOpenLogs,
        onRetry = retryWithPermission,
        onOpenNetworks = onOpenNetworks,
        onEditNetwork = onEditNetwork,
    )
}

@Composable
internal fun StatusScreenContent(
    uiState: StatusUiState,
    serviceRunning: Boolean,
    isNetworkAvailable: Boolean,
    rxRateHistory: StateFlow<List<Long>>,
    txRateHistory: StateFlow<List<Long>>,
    trafficSummary: StateFlow<StatusTrafficSummary> = remember { MutableStateFlow(StatusTrafficSummary()) },
    peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>> = remember { MutableStateFlow(emptyMap()) },
    localNodes: StateFlow<LocalNodeListUiModel> = remember { MutableStateFlow(LocalNodeListUiModel()) },
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    exitNodeSheetSnackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    subnetRoutesSheetSnackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    pendingExitNodeNetworks: Set<String> = emptySet(),
    onSelectExitNode: (savedNetworkId: String?, networkName: String, peerIp: String?) -> Unit = { _, _, _ -> },
    onToggleExitNode: ((savedNetworkId: String?, networkName: String) -> Unit)? = null,
    onSetRunAsExitNode: (savedNetworkId: String?, networkName: String, enable: Boolean) -> Unit = { _, _, _ -> },
    onToggleRunAsExitNodeInSheet: ((savedNetworkId: String?, networkName: String, enable: Boolean) -> Unit)? = null,
    allowLanAccess: Boolean = false,
    onToggleAllowLanAccess: (Boolean) -> Unit = {},
    onToggleAcceptPeerSubnets: (savedNetworkId: String?, networkName: String, accept: Boolean) -> Unit = { _, _, _ -> },
    onToggleRemoteSubnet: (savedNetworkId: String?, networkName: String, cidr: String, included: Boolean) -> Unit = { _, _, _, _ -> },
    lifecycleState: ServiceLifecycleState =
        if (serviceRunning) {
            ServiceLifecycleState.Running
        } else {
            ServiceLifecycleState.Stopped
        },
    searchActive: Boolean? = null,
    onOpenSearch: (() -> Unit)? = null,
    onCloseSearch: (() -> Unit)? = null,
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    selectedFilter: PeerFilterType = PeerFilterType.ALL,
    onFilterChange: (PeerFilterType) -> Unit = {},
    onResetFilters: () -> Unit = {},
    selectedPeerDetail: StateFlow<PeerDetailData?> = remember { MutableStateFlow(null) },
    onSelectPeer: ((network: String, peerId: Long) -> Unit)? = null,
    onDismissPeerDetail: (() -> Unit)? = null,
    onTogglePinPeer: (pinKey: String, legacyPinKey: String?) -> Unit = { _, _ -> },
    onOpenLogs: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenNetworks: () -> Unit = {},
    onEditNetwork: (String) -> Unit = {},
) {
    LocalStatusScreenContentCompositionObserver.current?.invoke()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val clipboard = LocalClipboard.current
    val copiedLabel = stringResource(R.string.common_copied)
    val undoLabel = stringResource(R.string.common_undo)
    val pinnedSnackbarFmt = stringResource(R.string.status_peer_pinned_snackbar)
    val unpinnedSnackbarFmt = stringResource(R.string.status_peer_unpinned_snackbar)
    val writeIpToClipboard: (String) -> Unit =
        remember(clipboard, scope) {
            { ip ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ip", ip)))
                }
            }
        }
    val copyIpToClipboard: (String) -> Unit =
        remember(clipboard, copiedLabel, scope, snackbarHostState) {
            { ip ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ip", ip)))
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(copiedLabel)
                }
            }
        }
    val handleTogglePinPeer: (PeerRowUiModel) -> Unit =
        remember(onTogglePinPeer, haptics, scope, snackbarHostState, pinnedSnackbarFmt, unpinnedSnackbarFmt, undoLabel) {
            { peer ->
                val pinKey = peer.pinKey
                if (pinKey != null) {
                    val nextPinned = !peer.isPinned
                    haptics.toggle(nextPinned)
                    onTogglePinPeer(pinKey, peer.legacyPinKey)
                    val message = (if (nextPinned) pinnedSnackbarFmt else unpinnedSnackbarFmt).format(peer.hostname)
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val result =
                            snackbarHostState.showSnackbar(
                                message = message,
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed) {
                            haptics.toggle(!nextPinned)
                            onTogglePinPeer(pinKey, peer.legacyPinKey)
                        }
                    }
                }
            }
        }

    val handlePeerSelect: (String, Long) -> Unit =
        remember(onSelectPeer) {
            { network, peerId ->
                onSelectPeer?.invoke(network, peerId)
            }
        }
    val handleDismissPeerDetail: () -> Unit =
        remember(onDismissPeerDetail) {
            {
                onDismissPeerDetail?.invoke()
            }
        }
    val isPeerDetailOpenFlow =
        remember(selectedPeerDetail) {
            selectedPeerDetail
                .map { it != null }
                .distinctUntilChanged()
        }
    val initialPeerDetailOpen = remember(selectedPeerDetail) { selectedPeerDetail.value != null }
    val isPeerDetailOpen by isPeerDetailOpenFlow.collectAsStateWithLifecycle(initialValue = initialPeerDetailOpen)

    var showExitNodePicker by remember { mutableStateOf(false) }
    val openExitNodePicker = remember { { showExitNodePicker = true } }
    var showSubnetRoutesSheet by remember { mutableStateOf(false) }
    var localSearchActive by remember { mutableStateOf(false) }
    val effectiveSearchActive = searchActive ?: localSearchActive
    val isSearchExpanded = effectiveSearchActive || searchQuery.isNotEmpty()
    val openSearch: () -> Unit = {
        if (onOpenSearch != null) {
            onOpenSearch()
        } else {
            localSearchActive = true
        }
    }
    val closeSearch: () -> Unit = {
        if (onCloseSearch != null) {
            onCloseSearch()
        } else {
            localSearchActive = false
            onSearchQueryChange("")
        }
    }
    BackHandler(enabled = isSearchExpanded) {
        closeSearch()
    }
    val showSearchBar = isSearchExpanded && uiState.peers.isNotEmpty()
    val showFilterChips =
        uiState.peers.isNotEmpty() &&
            (showSearchBar || uiState.hasMultiplePeerTypes || selectedFilter != PeerFilterType.ALL)
    val displayedPeers = uiState.filteredPeers

    val isOffline =
        lifecycleState == ServiceLifecycleState.Offline ||
            (lifecycleState != ServiceLifecycleState.Stopped && !isNetworkAvailable)

    Box(Modifier.fillMaxSize()) {
        if (!uiState.hasRunningNetworks) {
            val starting = uiState.isStarting || lifecycleState == ServiceLifecycleState.Starting
            val errorMessage = uiState.errorMessage
            val classifiedError = remember(errorMessage) { errorMessage?.let { EngineErrorClassifier.classify(it) } }
            val offlineEmpty = classifiedError == null && !starting && isOffline
            val hasEnabledNetworks = uiState.enabledNetworkCount > 0
            var showErrorDetails by remember(classifiedError?.rawMessage) { mutableStateOf(false) }
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = AppIcons.CloudOff,
                    title =
                        when {
                            classifiedError != null -> stringResource(classifiedError.summaryRes)
                            offlineEmpty -> stringResource(R.string.status_empty_offline)
                            starting -> stringResource(R.string.state_starting)
                            else -> stringResource(R.string.status_empty_none)
                        },
                    hint =
                        when {
                            classifiedError != null -> {
                                stringResource(classifiedError.hintRes)
                            }

                            offlineEmpty -> {
                                stringResource(R.string.status_empty_offline_hint)
                            }

                            starting -> {
                                stringResource(R.string.status_starting_hint)
                            }

                            hasEnabledNetworks -> {
                                pluralStringResource(
                                    R.plurals.status_empty_ready_hint,
                                    uiState.enabledNetworkCount,
                                    uiState.enabledNetworkCount,
                                )
                            }

                            else -> {
                                stringResource(R.string.status_empty_hint)
                            }
                        },
                    isLoading = starting && classifiedError == null,
                    action =
                        when {
                            classifiedError != null -> {
                                {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Button(
                                            onClick = onRetry,
                                            modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                        ) {
                                            Text(stringResource(R.string.status_action_retry))
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            val failedNetworkId = uiState.failedNetworkId
                                            if (failedNetworkId != null) {
                                                FilledTonalButton(
                                                    onClick = { onEditNetwork(failedNetworkId) },
                                                    modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                                ) {
                                                    Icon(
                                                        Icons.Filled.Edit,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(stringResource(R.string.status_action_edit_network))
                                                }
                                            }
                                            FilledTonalButton(
                                                onClick = onOpenLogs,
                                                modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                            ) {
                                                Icon(
                                                    AppIcons.Terminal,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(stringResource(R.string.status_view_logs))
                                            }
                                        }
                                        if (classifiedError.rawMessage.isNotBlank()) {
                                            TextButton(onClick = { showErrorDetails = !showErrorDetails }) {
                                                Text(
                                                    stringResource(
                                                        if (showErrorDetails) {
                                                            R.string.status_error_details_hide
                                                        } else {
                                                            R.string.status_error_details_show
                                                        },
                                                    ),
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Icon(
                                                    AppIcons.ExpandMore,
                                                    contentDescription = null,
                                                    modifier =
                                                        Modifier
                                                            .size(18.dp)
                                                            .rotate(if (showErrorDetails) 180f else 0f),
                                                )
                                            }
                                            AnimatedVisibility(
                                                visible = showErrorDetails,
                                                enter = expandVertically() + fadeIn(),
                                                exit = shrinkVertically() + fadeOut(),
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Text(
                                                        text = classifiedError.rawMessage,
                                                        style =
                                                            MaterialTheme.typography.bodySmall.copy(
                                                                fontFamily = FontFamily.Monospace,
                                                            ),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(12.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            offlineEmpty -> {
                                {
                                    FilledTonalButton(onClick = onRetry) {
                                        Text(stringResource(R.string.status_action_retry))
                                    }
                                }
                            }

                            !starting && hasEnabledNetworks -> {
                                {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Button(
                                            onClick = onRetry,
                                            modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                        ) {
                                            Icon(
                                                AppIcons.PowerSettingsNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.status_action_start))
                                        }
                                        FilledTonalButton(
                                            onClick = onOpenNetworks,
                                            modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                        ) {
                                            Text(stringResource(R.string.status_action_open_networks))
                                        }
                                    }
                                }
                            }

                            !starting -> {
                                {
                                    FilledTonalButton(
                                        onClick = onOpenNetworks,
                                        modifier = Modifier.dpadFocusRing(shape = CircleShape),
                                    ) {
                                        Text(stringResource(R.string.status_action_open_networks))
                                    }
                                }
                            }

                            else -> {
                                null
                            }
                        },
                )
            }
        } else {
            SharedPulseProvider(
                enabled =
                    shouldEnableSharedPulse(
                        hasDirectPeer = uiState.hasDirectPeer,
                        isPeerDetailOpen = isPeerDetailOpen,
                        showExitNodePicker = showExitNodePicker,
                        showSubnetRoutesSheet = showSubnetRoutesSheet,
                    ),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
                ) {
                    if (isOffline) {
                        item(key = "offline_banner", contentType = "offline_banner") {
                            Box(Modifier.padding(bottom = 20.dp)) {
                                AppCard {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            AppIcons.CloudOff,
                                            contentDescription = null,
                                            tint = LocalStatusColors.current.warning,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            stringResource(R.string.status_offline_banner),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = LocalStatusColors.current.warning,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "local_node", contentType = "local_node") {
                        Box(Modifier.padding(bottom = 20.dp)) {
                            NodeInfoCard(
                                localNodes = uiState.localNodes,
                                onCopyIp = copyIpToClipboard,
                                localNodesFlow = localNodes,
                            )
                        }
                    }

                    item(key = "traffic", contentType = "traffic") {
                        Box(Modifier.padding(bottom = 20.dp)) {
                            TrafficCard(
                                rxRateHistory = rxRateHistory,
                                txRateHistory = txRateHistory,
                                trafficSummary = trafficSummary,
                            )
                        }
                    }

                    if (uiState.exitNodeSummaries.items.isNotEmpty()) {
                        item(key = "exit_node", contentType = "exit_node") {
                            Box(Modifier.padding(bottom = 20.dp)) {
                                ExitNodeSummaryCard(
                                    exitNodes = uiState.exitNodeSummaries,
                                    allowLanAccess = allowLanAccess,
                                    pendingExitNodeNetworks = pendingExitNodeNetworks,
                                    onClick = openExitNodePicker,
                                    onToggleExitNode = { entry ->
                                        if (onToggleExitNode != null) {
                                            onToggleExitNode(entry.savedNetworkId, entry.network)
                                        } else {
                                            val targetIp =
                                                if (entry.configuredExitNodes.isNotEmpty()) {
                                                    null
                                                } else {
                                                    entry.lastUsedExitNode
                                                }
                                            if (entry.configuredExitNodes.isNotEmpty() || targetIp != null) {
                                                onSelectExitNode(entry.savedNetworkId, entry.network, targetIp)
                                            }
                                        }
                                    },
                                    onStopHosting = { entry ->
                                        onSetRunAsExitNode(entry.savedNetworkId, entry.network, false)
                                    },
                                )
                            }
                        }
                    }

                    if (uiState.subnetRoutes.isNotEmpty()) {
                        item(key = "subnet_routes", contentType = "subnet_routes") {
                            Box(Modifier.padding(bottom = 20.dp)) {
                                SubnetRoutesSummaryCard(
                                    subnetRoutes = uiState.subnetRoutes,
                                    onClick = { showSubnetRoutesSheet = true },
                                )
                            }
                        }
                    }

                    item(key = "peers_header", contentType = "peers_header") {
                        SectionHeader(
                            title = stringResource(R.string.status_peers_header, displayedPeers.size),
                            trailing =
                                if (uiState.peers.isNotEmpty()) {
                                    {
                                        IconButton(
                                            onClick = {
                                                if (isSearchExpanded) {
                                                    closeSearch()
                                                } else {
                                                    openSearch()
                                                }
                                            },
                                            modifier =
                                                Modifier
                                                    .size(48.dp)
                                                    .dpadFocusRing(shape = CircleShape),
                                        ) {
                                            Icon(
                                                imageVector = if (isSearchExpanded) AppIcons.Close else Icons.Filled.Search,
                                                contentDescription =
                                                    if (isSearchExpanded) {
                                                        stringResource(R.string.common_close)
                                                    } else {
                                                        stringResource(R.string.common_search)
                                                    },
                                                tint =
                                                    if (isSearchExpanded) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                        )
                    }

                    if (showSearchBar) {
                        item(key = "peers_search_bar", contentType = "peers_search_bar") {
                            InlineSearchBar(
                                query = searchQuery,
                                onQueryChange = onSearchQueryChange,
                                onClose = closeSearch,
                                placeholder = stringResource(R.string.status_peers_search_placeholder),
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }

                    if (showFilterChips) {
                        item(key = "peers_filter_chips", contentType = "peers_filter_chips") {
                            PeerFilterChipsRow(
                                selected = selectedFilter,
                                onSelect = onFilterChange,
                                modifier = Modifier.padding(bottom = 10.dp),
                            )
                        }
                    }

                    if (uiState.peers.isEmpty()) {
                        item(key = "peers_empty", contentType = "peers_empty") {
                            ZeroPeerRecoveryCard(
                                activeNetworks = uiState.activeNetworks,
                                onEditNetwork = onEditNetwork,
                                onOpenNetworks = onOpenNetworks,
                                onOpenLogs = onOpenLogs,
                            )
                        }
                    } else if (displayedPeers.isEmpty()) {
                        item(key = "peers_filter_empty", contentType = "peers_filter_empty") {
                            GroupedListItemSurface(isFirst = true, isLast = true) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.status_peers_filter_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(
                                        onClick = {
                                            if (searchActive == null) {
                                                localSearchActive = false
                                            }
                                            onResetFilters()
                                        },
                                    ) {
                                        Text(stringResource(R.string.status_peers_filter_reset))
                                    }
                                }
                            }
                        }
                    } else {
                        val pinnedPeers = uiState.pinnedPeerRows
                        val unpinnedPeers = uiState.unpinnedPeerRows
                        if (pinnedPeers.isNotEmpty()) {
                            item(key = "peers_pinned_header", contentType = "peers_sub_header") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.animateItem().padding(start = 4.dp, bottom = 8.dp),
                                ) {
                                    Icon(
                                        imageVector = AppIcons.PushPin,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.status_peers_pinned_header),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            peerRowSectionItems(
                                peers = pinnedPeers,
                                peerLiveMetrics = peerLiveMetrics,
                                onSelectPeer = handlePeerSelect,
                                onCopyIp = copyIpToClipboard,
                                onTogglePinPeer = handleTogglePinPeer,
                            )
                            if (unpinnedPeers.isNotEmpty()) {
                                item(key = "peers_other_header", contentType = "peers_sub_header") {
                                    Text(
                                        text = stringResource(R.string.status_peers_other_header),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.animateItem().padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
                                    )
                                }
                                peerRowSectionItems(
                                    peers = unpinnedPeers,
                                    peerLiveMetrics = peerLiveMetrics,
                                    onSelectPeer = handlePeerSelect,
                                    onCopyIp = copyIpToClipboard,
                                    onTogglePinPeer = handleTogglePinPeer,
                                )
                            }
                        } else {
                            peerRowSectionItems(
                                peers = displayedPeers,
                                peerLiveMetrics = peerLiveMetrics,
                                onSelectPeer = handlePeerSelect,
                                onCopyIp = copyIpToClipboard,
                                onTogglePinPeer = handleTogglePinPeer,
                            )
                        }
                    }
                }
            }
        }

        AppSnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        PeerDetailDialogHost(
            selectedPeerDetail = selectedPeerDetail,
            onTogglePinPeer = onTogglePinPeer,
            onCopyIp = writeIpToClipboard,
            onDismiss = handleDismissPeerDetail,
        )

        if (showExitNodePicker && uiState.exitNodes.isNotEmpty()) {
            val handleSelectExitNode =
                remember(onSelectExitNode, exitNodeSheetSnackbarHostState) {
                    { savedNetworkId: String?, networkName: String, peerIp: String? ->
                        exitNodeSheetSnackbarHostState.currentSnackbarData?.dismiss()
                        showExitNodePicker = false
                        onSelectExitNode(savedNetworkId, networkName, peerIp)
                    }
                }
            val handleDismissExitNodePicker =
                remember(exitNodeSheetSnackbarHostState) {
                    {
                        exitNodeSheetSnackbarHostState.currentSnackbarData?.dismiss()
                        showExitNodePicker = false
                    }
                }
            ExitNodePickerSheet(
                exitNodes = uiState.exitNodes,
                allowLanAccess = allowLanAccess,
                pendingExitNodeNetworks = pendingExitNodeNetworks,
                peerLiveMetrics = peerLiveMetrics,
                snackbarHostState = exitNodeSheetSnackbarHostState,
                onToggleAllowLanAccess = onToggleAllowLanAccess,
                onSelect = handleSelectExitNode,
                onToggleRunAsExitNode = onToggleRunAsExitNodeInSheet ?: onSetRunAsExitNode,
                onDismiss = handleDismissExitNodePicker,
            )
        }

        if (showSubnetRoutesSheet && uiState.subnetRoutes.isNotEmpty()) {
            SubnetRoutesSheet(
                subnetRoutes = uiState.subnetRoutes,
                snackbarHostState = subnetRoutesSheetSnackbarHostState,
                onToggleAcceptPeerSubnets = onToggleAcceptPeerSubnets,
                onToggleRemoteSubnet = onToggleRemoteSubnet,
                onDismiss = {
                    subnetRoutesSheetSnackbarHostState.currentSnackbarData?.dismiss()
                    showSubnetRoutesSheet = false
                },
            )
        }
    }
}

private fun LazyListScope.peerRowSectionItems(
    peers: List<PeerRowUiModel>,
    peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>>? = null,
    onSelectPeer: (network: String, peerId: Long) -> Unit,
    onCopyIp: (String) -> Unit,
    onTogglePinPeer: (PeerRowUiModel) -> Unit,
) {
    val lastIndex = peers.lastIndex
    itemsIndexed(
        items = peers,
        key = { _, peer -> peer.key },
        contentType = { _, _ -> "peer_row" },
    ) { index, peer ->
        val onPeerClick =
            remember(peer.network, peer.peerId, onSelectPeer) {
                { onSelectPeer(peer.network, peer.peerId) }
            }
        val onPeerLongClick =
            remember(peer.ip, onCopyIp) {
                {
                    peer.ip?.let(onCopyIp)
                    Unit
                }
            }
        val onPeerTogglePin =
            remember(peer.pinKey, peer.legacyPinKey, peer.isPinned, peer.hostname, onTogglePinPeer) {
                peer.pinKey?.let {
                    { onTogglePinPeer(peer) }
                }
            }
        GroupedListItemSurface(
            isFirst = index == 0,
            isLast = index == lastIndex,
            modifier = Modifier.animateItem(),
        ) {
            PeerRow(
                peer = peer,
                peerLiveMetrics = peerLiveMetrics,
                onClick = onPeerClick,
                onLongClick = onPeerLongClick,
                onTogglePin = onPeerTogglePin,
            )
        }
    }
}

/** 对等节点连接类型单选筛选条（全部 / P2P / 中转 / 公共服务器）。 */
@Composable
private fun PeerFilterChipsRow(
    selected: PeerFilterType,
    onSelect: (PeerFilterType) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PeerFilterType.entries.forEach { type ->
            val labelRes =
                when (type) {
                    PeerFilterType.ALL -> R.string.status_peers_filter_all
                    PeerFilterType.P2P -> R.string.status_peers_filter_p2p
                    PeerFilterType.RELAY -> R.string.status_peers_filter_relay
                    PeerFilterType.PUBLIC_SERVER -> R.string.status_peers_filter_public_server
                }
            FilterChip(
                selected = selected == type,
                onClick = { onSelect(type) },
                modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(8.dp)),
                label = {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            )
        }
    }
}

/** 监听胶囊：按端口合并协议，v4/v6 不重复（如 UDP+TCP 11010 / WG 11011）。 */
@Composable
private fun ListenerChip(label: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            label,
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

/**
 * 监听 URL → 按端口分组的标签。
 * tcp/0.0.0.0:11010 与 tcp://[::]:11010 是同一个端口，只显示一次。
 * 协议顺序固定（TCP/UDP/WG/WS/WSS/QUIC），端口相同则合并为 "UDP+TCP 11010"。
 */
private fun listenerLabels(urls: List<String>): List<String> {
    data class Entry(
        val protos: MutableSet<String>,
        val port: Int?,
    )
    val byPort = LinkedHashMap<Int?, Entry>()
    urls.forEach { url ->
        val scheme = url.substringBefore("://", missingDelimiterValue = "").uppercase()
        if (scheme.isBlank()) return@forEach
        val port = url.substringAfterLast(':').trimEnd('/').toIntOrNull()
        val entry = byPort.getOrPut(port) { Entry(mutableSetOf(), port) }
        entry.protos.add(scheme)
    }
    return byPort.values
        .sortedBy { it.port ?: Int.MAX_VALUE }
        .map { e ->
            val protos = e.protos.toList().sortedBy { PROTO_ORDER.indexOf(it) }
            val port = e.port?.toString() ?: "--"
            "${protos.joinToString("+")} $port"
        }
}

private val PROTO_ORDER = listOf("TCP", "UDP", "WG", "WS", "WSS", "QUIC", "TLS")

/** 本机节点信息面板：扁平 16dp 圆角容器、零边框零分割线、等宽 tnum IP + 可折叠详情。 */
@Composable
internal fun NodeInfoCard(
    localNodes: LocalNodeListUiModel,
    onCopyIp: (String) -> Unit,
    localNodesFlow: StateFlow<LocalNodeListUiModel>? = null,
) {
    val liveLocalNodes =
        if (localNodesFlow != null) {
            val collected by localNodesFlow.collectAsStateWithLifecycle()
            collected
        } else {
            LocalNodeListUiModel()
        }
    val effectiveLocalNodes =
        if (liveLocalNodes.items.isNotEmpty()) {
            liveLocalNodes
        } else {
            localNodes
        }
    LocalNodeInfoCardCompositionObserver.current?.invoke()
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "chevron",
    )
    val single = effectiveLocalNodes.items.singleOrNull()
    val hostLabel = stringResource(R.string.status_hostname)
    val copyIpLabel = stringResource(R.string.common_copy_ip)

    AppCard {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 16.dp).fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.status_local_node),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.common_details),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        AppIcons.ExpandMore,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 2.dp).size(16.dp).rotate(chevronRotation),
                    )
                }
            }

            if (single != null) {
                val ip = single.virtualIpv4
                if (ip != null) {
                    Row(
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClickLabel = copyIpLabel) { onCopyIp(ip) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            ip,
                            style =
                                MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Icon(
                            AppIcons.ContentCopy,
                            contentDescription = copyIpLabel,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp).size(16.dp),
                        )
                    }
                }
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    InfoRow(hostLabel, single.hostname ?: "--", monospace = false)
                    InfoRow(
                        stringResource(R.string.status_peer_id),
                        single.peerId
                            .takeIf { it != 0L }
                            ?.toString() ?: "--",
                    )
                    AnimatedVisibility(
                        visible = expanded,
                        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                    ) {
                        Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            NodeDetails(single)
                        }
                    }
                }
            } else {
                Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    effectiveLocalNodes.items.forEach { node ->
                        val ip = node.virtualIpv4
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .then(
                                    if (ip != null) {
                                        Modifier.clickable(onClickLabel = copyIpLabel) { onCopyIp(ip) }
                                    } else {
                                        Modifier
                                    },
                                ).padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                node.network,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    ip ?: "--",
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (ip != null) {
                                    Icon(
                                        AppIcons.ContentCopy,
                                        contentDescription = copyIpLabel,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 6.dp).size(14.dp),
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = expanded,
                            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                        ) {
                            Column(
                                Modifier.padding(start = 8.dp, bottom = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                InfoRow(hostLabel, node.hostname ?: "--", monospace = false)
                                InfoRow(
                                    stringResource(R.string.status_peer_id),
                                    node.peerId
                                        .takeIf { it != 0L }
                                        ?.toString() ?: "--",
                                )
                                NodeDetails(node)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeDetails(node: LocalNodeUiModel) {
    val natTypeLabel = stringResource(R.string.status_nat_type)
    val publicIpLabel = stringResource(R.string.status_public_ip)
    val versionLabel = stringResource(R.string.status_version)
    val listenersLabel = stringResource(R.string.status_listeners)
    val noListenersLabel = stringResource(R.string.status_no_listeners)
    node.natType?.let { natType ->
        InfoRow(natTypeLabel, stringResource(natType.labelRes), monospace = false)
        node.publicIps.takeIf { it.isNotEmpty() }?.let { ips ->
            InfoRow(publicIpLabel, ips.joinToString("\n"))
        }
    }
    InfoRow(versionLabel, node.version ?: "--")
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
        Text(
            listenersLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        if (node.listenerLabels.isEmpty()) {
            Text(
                noListenersLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        } else {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                node.listenerLabels.forEach { label -> ListenerChip(label) }
            }
        }
    }
}

/** 流量卡：极简无网格双线面积图 + 并列两列等宽 tnum 速率统计（无竖线分隔）。 */
@Composable
private fun TrafficCard(
    rxRateHistory: StateFlow<List<Long>>,
    txRateHistory: StateFlow<List<Long>>,
    trafficSummary: StateFlow<StatusTrafficSummary>,
) {
    val rxHistory by rxRateHistory.collectAsStateWithLifecycle()
    val txHistory by txRateHistory.collectAsStateWithLifecycle()
    val summary by trafficSummary.collectAsStateWithLifecycle()
    val rxTotal = summary.rxTotal
    val txTotal = summary.txTotal
    val rxRate = rxHistory.lastOrNull() ?: 0
    val txRate = txHistory.lastOrNull() ?: 0
    val downLabel = stringResource(R.string.status_downlink)
    val upLabel = stringResource(R.string.status_uplink)
    AppCard {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.status_traffic),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            RateChart(rxHistory = rxHistory, txHistory = txHistory)
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                TrafficStat(
                    icon = AppIcons.ArrowDownward,
                    label = downLabel,
                    rate = Format.bps(rxRate),
                    total = Format.bytes(rxTotal),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TrafficStat(
                    icon = AppIcons.ArrowUpward,
                    label = upLabel,
                    rate = Format.bps(txRate),
                    total = Format.bytes(txTotal),
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 单方向速率块：方向标题 + 实时速率（等宽 tnum 加粗）+ 累计流量（等宽 tnum）。 */
@Composable
private fun TrafficStat(
    icon: ImageVector,
    label: String,
    rate: String,
    total: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(14.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = tint,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Text(
            rate,
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            stringResource(R.string.status_total, total),
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 分组列表内的单个对等节点行：无边框、无分割线，依赖充足纵向留白与对齐呼吸。
 * 左：7dp 状态点 + 主机名 / 等宽 IP · 路由类型；右：紧凑语义延迟胶囊。
 */
@Composable
internal fun PeerRow(
    peer: PeerRowUiModel,
    peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>>? = null,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onTogglePin: (() -> Unit)? = null,
) {
    val liveMetrics: PeerLiveMetrics? =
        if (peerLiveMetrics != null) {
            val metricsFlow =
                remember(peerLiveMetrics, peer.key) {
                    peerLiveMetrics
                        .map { it[peer.key] }
                        .distinctUntilChanged()
                }
            val initialMetrics = remember(peerLiveMetrics, peer.key) { peerLiveMetrics.value[peer.key] }
            val collected by metricsFlow.collectAsStateWithLifecycle(initialValue = initialMetrics)
            collected
        } else {
            null
        }
    LocalPeerRowCompositionObserver.current?.invoke(peer.key)
    val statusColors = LocalStatusColors.current
    val isDirect = peer.isDirect
    val ip = peer.ip ?: "--"
    val proto = if (liveMetrics != null) liveMetrics.protoLabel else peer.protoLabel
    val connectingLabel = stringResource(R.string.status_peer_connecting)
    val latencyFmt = stringResource(R.string.status_peer_latency)
    val viewPeerLabel = stringResource(R.string.status_a11y_view_peer)
    val copyIpLabel = stringResource(R.string.common_copy_ip)
    val routeTypeLabel =
        when {
            peer.isPublicServer -> stringResource(R.string.method_public_server)
            isDirect && proto != null -> stringResource(R.string.status_cost_p2p_proto, proto)
            isDirect -> stringResource(R.string.status_cost_p2p)
            else -> stringResource(R.string.status_cost_relay, peer.cost)
        }

    val badge = liveMetrics?.latencyBadge ?: peer.latencyBadge
    val latencyText =
        if (badge.connecting) {
            connectingLabel
        } else {
            latencyFmt.format(badge.latencyMs ?: 0L)
        }
    val (rawLatencyContainer, rawLatencyLabel) =
        when (badge.tier) {
            LatencyTier.NEUTRAL -> {
                Pair(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            LatencyTier.GOOD -> {
                Pair(statusColors.successContainer, statusColors.onSuccessContainer)
            }

            LatencyTier.FAIR -> {
                Pair(statusColors.warningContainer, statusColors.onWarningContainer)
            }

            LatencyTier.BAD -> {
                Pair(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    val latencyContainer by animateColorAsState(
        targetValue = rawLatencyContainer,
        animationSpec = tween(durationMillis = 250),
        label = "peerLatencyContainer",
    )
    val latencyLabel by animateColorAsState(
        targetValue = rawLatencyLabel,
        animationSpec = tween(durationMillis = 250),
        label = "peerLatencyLabel",
    )

    val dotColor =
        when {
            peer.isPublicServer -> MaterialTheme.colorScheme.primary
            isDirect -> statusColors.success
            else -> statusColors.warning
        }

    val showPinButton = onTogglePin != null && peer.pinKey != null

    Row(
        Modifier
            .fillMaxWidth()
            .dpadFocusRing(shape = RoundedCornerShape(12.dp))
            .combinedClickable(
                onClickLabel = viewPeerLabel,
                onLongClickLabel = copyIpLabel,
                onClick = onClick,
                onLongClick = onLongClick,
            ).padding(
                start = 16.dp,
                end = if (showPinButton) 4.dp else 16.dp,
                top = if (showPinButton) 10.dp else 14.dp,
                bottom = if (showPinButton) 10.dp else 14.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(
            color = dotColor,
            size = 7.dp,
            pulse = isDirect,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    peer.hostname,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (peer.showNetworkName) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        peer.network,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                "$ip · $routeTypeLabel",
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Surface(
            color = latencyContainer,
            shape = RoundedCornerShape(50),
        ) {
            Text(
                latencyText,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = if (badge.connecting) FontFamily.Default else FontFamily.Monospace,
                        fontFeatureSettings = if (badge.connecting) null else "tnum",
                        fontWeight = FontWeight.Medium,
                    ),
                color = latencyLabel,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        if (showPinButton) {
            Spacer(Modifier.width(4.dp))
            val pinDescription =
                if (peer.isPinned) {
                    stringResource(R.string.status_peer_unpin, peer.hostname)
                } else {
                    stringResource(R.string.status_peer_pin, peer.hostname)
                }
            IconButton(
                onClick = onTogglePin,
                modifier =
                    Modifier
                        .size(48.dp)
                        .dpadFocusRing(shape = CircleShape),
            ) {
                Icon(
                    imageVector = if (peer.isPinned) AppIcons.PushPin else AppIcons.PushPinOutlined,
                    contentDescription = pinDescription,
                    tint =
                        if (peer.isPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** 底部弹窗分组小标题：克制中性色，无分割线，依赖上方留白区分层次。 */
@Composable
private fun SheetSectionTitle(title: String) {
    Text(
        title,
        style =
            MaterialTheme.typography.bodySmall.copy(
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
            ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 14.dp),
    )
}

/** 底部弹窗 Key-Value 行：直接落在纯净底色上，无灰框无分割线。 */
@Composable
private fun SheetKeyValueRow(
    label: String,
    value: String,
    monospace: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 16.dp),
        )
        Text(
            value,
            style =
                if (monospace) {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Medium,
                    )
                } else {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                    )
                },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 底部弹窗顶部 3 列核心遥测指标：直接落在纯净底色上，无内嵌灰盒、无边框、无分割线。 */
@Composable
private fun HeroMetricColumn(
    value: String,
    label: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            value,
            style =
                MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                ),
            color = valueColor,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun PeerDetailDialogHost(
    selectedPeerDetail: StateFlow<PeerDetailData?>,
    onTogglePinPeer: (pinKey: String, legacyPinKey: String?) -> Unit,
    onCopyIp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val detail by selectedPeerDetail.collectAsStateWithLifecycle()
    detail?.let { current ->
        PeerDetailDialog(
            network = current.network,
            pair = current.pair,
            nextHopHostname = current.nextHopHostname,
            magicDnsFqdn = current.magicDnsFqdn,
            pinKey = current.pinKey,
            isPinned = current.isPinned,
            onTogglePin = current.pinKey?.let { pinKey -> { onTogglePinPeer(pinKey, current.legacyPinKey) } },
            onCopyIp = onCopyIp,
            onDismiss = onDismiss,
        )
    }
}

/**
 * 对等节点详情底部弹窗（ModalBottomSheet）：
 * 纯净 surfaceContainerLowest 背景（浅色 #FFFFFF / 深色 #15171C），
 * 零水平分割线、零内嵌灰色底块，仅依靠字号字重对比、等宽 tnum 对齐与充足留白分层。
 */
@Composable
private fun PeerDetailDialog(
    network: String,
    pair: PeerRoutePair,
    nextHopHostname: String?,
    magicDnsFqdn: String?,
    pinKey: String? = null,
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    onCopyIp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val route = pair.route
    val conn = pair.defaultConn
    val stats = conn?.stats
    val hostname = route.hostname.takeIf { it.isNotBlank() } ?: "peer-${route.peerId}"
    val ip = route.ipv4Addr?.toIpString()
    val lossPercent = (conn?.lossRate ?: 0f) * 100f

    val hostLabel = stringResource(R.string.status_hostname)
    val peerIdLabel = stringResource(R.string.status_peer_id)
    val versionLabel = stringResource(R.string.status_version)
    val natTypeLabel = stringResource(R.string.status_nat_type)
    val connTypeLabelTitle = stringResource(R.string.status_conn_type)
    val pathLatencyLabel = stringResource(R.string.status_path_latency)
    val nextHopLabel = stringResource(R.string.status_next_hop)
    val nextHopNone = stringResource(R.string.status_next_hop_none)
    val nextHopFmt = stringResource(R.string.status_next_hop_peer)
    val proxyCidrsLabel = stringResource(R.string.status_proxy_cidrs)
    val protoLabel = stringResource(R.string.status_proto)
    val localAddrLabel = stringResource(R.string.status_local_addr)
    val remoteAddrLabel = stringResource(R.string.status_remote_addr)
    val rxTxLabel = stringResource(R.string.status_rx_tx)
    val connIdLabel = stringResource(R.string.status_conn_id)
    val latencyFmt = stringResource(R.string.status_peer_latency)
    val copyIpLabel = stringResource(R.string.common_copy_ip)
    val copyMagicDnsLabel = stringResource(R.string.common_copy_magic_dns)
    val copiedLabel = stringResource(R.string.common_copied)
    val undoLabel = stringResource(R.string.common_undo)
    val pinnedSnackbarFmt = stringResource(R.string.status_peer_pinned_snackbar)
    val unpinnedSnackbarFmt = stringResource(R.string.status_peer_unpinned_snackbar)
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val handleCopyAddress: (String) -> Unit =
        remember(onCopyIp, scope, snackbarHostState, copiedLabel) {
            { value ->
                onCopyIp(value)
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(copiedLabel)
                }
            }
        }
    val handleTogglePin: () -> Unit =
        remember(
            onTogglePin,
            isPinned,
            hostname,
            haptics,
            scope,
            snackbarHostState,
            pinnedSnackbarFmt,
            unpinnedSnackbarFmt,
            undoLabel,
        ) {
            {
                if (onTogglePin != null) {
                    val nextPinned = !isPinned
                    haptics.toggle(nextPinned)
                    onTogglePin()
                    val message = (if (nextPinned) pinnedSnackbarFmt else unpinnedSnackbarFmt).format(hostname)
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val result =
                            snackbarHostState.showSnackbar(
                                message = message,
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed) {
                            haptics.toggle(!nextPinned)
                            onTogglePin()
                        }
                    }
                }
            }
        }

    val dotColor =
        when {
            route.isPublicServer -> MaterialTheme.colorScheme.primary
            route.isDirect -> statusColors.success
            else -> statusColors.warning
        }
    val (shortBadgeText, badgeContainer, badgeLabel) =
        when {
            route.isPublicServer -> {
                Triple(
                    stringResource(R.string.method_public_server),
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            route.isDirect -> {
                Triple(
                    stringResource(R.string.status_cost_p2p),
                    statusColors.successContainer,
                    statusColors.onSuccessContainer,
                )
            }

            else -> {
                Triple(
                    stringResource(R.string.status_conn_relay),
                    statusColors.warningContainer,
                    statusColors.onWarningContainer,
                )
            }
        }
    val connTypeLabel =
        when {
            route.isPublicServer -> stringResource(R.string.method_public_server)
            route.isDirect -> stringResource(R.string.status_conn_p2p)
            else -> stringResource(R.string.status_conn_relay)
        }

    val latencyBadge = peerLatencyBadge(stats?.latencyMs, route.pathLatency)
    val heroLatencyText = latencyBadge.latencyMs?.let { latencyFmt.format(it) } ?: "--"
    val heroLatencyColor =
        when (latencyBadge.tier) {
            LatencyTier.GOOD -> statusColors.success
            LatencyTier.FAIR -> statusColors.warning
            LatencyTier.BAD -> MaterialTheme.colorScheme.error
            LatencyTier.NEUTRAL -> MaterialTheme.colorScheme.onSurface
        }
    val heroLossText =
        if (conn != null) {
            if (lossPercent > 0.05f) "%.1f%%".format(lossPercent) else "0%"
        } else {
            "--"
        }
    val heroLossColor =
        if (lossPercent > 5f) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurface
        }

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        snackbarHostState = snackbarHostState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // 头部：状态点 + 22sp Bold 主机名 + 语义胶囊 + 关闭按钮
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(
                            color = dotColor,
                            size = 8.dp,
                            pulse = false,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            hostname,
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 22.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        PillBadge(
                            text = shortBadgeText,
                            containerColor = badgeContainer,
                            labelColor = badgeLabel,
                        )
                    }
                    if (ip != null) {
                        val ipInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .offset(x = (-8).dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clickable(
                                    interactionSource = ipInteraction,
                                    indication = null,
                                    onClickLabel = copyIpLabel,
                                ) { handleCopyAddress(ip) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Row(
                                Modifier
                                    .clip(MaterialTheme.shapes.small)
                                    .indication(ipInteraction, ripple())
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    ip,
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Icon(
                                    AppIcons.ContentCopy,
                                    contentDescription = copyIpLabel,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 6.dp).size(14.dp),
                                )
                            }
                        }
                    }
                    if (magicDnsFqdn != null) {
                        val dnsInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .offset(x = (-8).dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clickable(
                                    interactionSource = dnsInteraction,
                                    indication = null,
                                    onClickLabel = copyMagicDnsLabel,
                                ) { handleCopyAddress(magicDnsFqdn) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Row(
                                Modifier
                                    .clip(MaterialTheme.shapes.small)
                                    .indication(dnsInteraction, ripple())
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    magicDnsFqdn,
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    AppIcons.ContentCopy,
                                    contentDescription = copyMagicDnsLabel,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 6.dp).size(14.dp),
                                )
                            }
                        }
                    }
                }
                if (onTogglePin != null && pinKey != null) {
                    val pinDescription =
                        if (isPinned) {
                            stringResource(R.string.status_peer_unpin, hostname)
                        } else {
                            stringResource(R.string.status_peer_pin, hostname)
                        }
                    IconButton(
                        onClick = handleTogglePin,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isPinned) AppIcons.PushPin else AppIcons.PushPinOutlined,
                            contentDescription = pinDescription,
                            tint =
                                if (isPinned) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        AppIcons.Close,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // 3 列核心遥测指标（直接落在纯净白底/深色底上，无灰框无分割线）
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                HeroMetricColumn(
                    value = heroLatencyText,
                    label =
                        if (conn == null && route.pathLatency > 0) {
                            pathLatencyLabel
                        } else {
                            stringResource(R.string.status_latency)
                        },
                    valueColor = heroLatencyColor,
                    modifier = Modifier.weight(1f),
                )
                HeroMetricColumn(
                    value = heroLossText,
                    label = stringResource(R.string.status_loss_rate),
                    valueColor = heroLossColor,
                    modifier = Modifier.weight(1f),
                )
                HeroMetricColumn(
                    value = route.cost.toString(),
                    label = stringResource(R.string.status_hops),
                    modifier = Modifier.weight(1f),
                )
            }

            // 连接详情
            Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
                SheetSectionTitle(stringResource(R.string.status_section_connection))
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SheetKeyValueRow(connTypeLabelTitle, connTypeLabel, monospace = false)
                    SheetKeyValueRow(
                        pathLatencyLabel,
                        if (route.pathLatency > 0) latencyFmt.format(route.pathLatency) else "--",
                    )
                    SheetKeyValueRow(
                        nextHopLabel,
                        when {
                            route.nextHopPeerId == 0L -> "--"
                            route.nextHopPeerId == route.peerId -> nextHopNone
                            else -> nextHopHostname ?: nextHopFmt.format(route.nextHopPeerId)
                        },
                        monospace = false,
                    )
                    if (route.proxyCidrs.isNotEmpty()) {
                        SheetKeyValueRow(proxyCidrsLabel, route.proxyCidrs.joinToString("\n"))
                    }
                    if (conn != null) {
                        conn.tunnel?.let { tunnel ->
                            SheetKeyValueRow(protoLabel, tunnel.protoLabel)
                            tunnel.localAddr?.url?.takeIf { it.isNotBlank() }?.let {
                                SheetKeyValueRow(localAddrLabel, it)
                            }
                            tunnel.remoteAddr?.url?.takeIf { it.isNotBlank() }?.let {
                                SheetKeyValueRow(remoteAddrLabel, it)
                            }
                        }
                        stats?.let {
                            SheetKeyValueRow(
                                rxTxLabel,
                                "↓ ${Format.bytes(it.rxBytesLong)} / ↑ ${Format.bytes(it.txBytesLong)}",
                            )
                        }
                        if (conn.connId.isNotBlank()) {
                            SheetKeyValueRow(connIdLabel, conn.connId)
                        }
                    }
                }
            }

            // 版本与环境
            Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 24.dp)) {
                SheetSectionTitle(stringResource(R.string.status_section_node_info))
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SheetKeyValueRow(hostLabel, route.hostname.ifBlank { "--" }, monospace = false)
                    SheetKeyValueRow(peerIdLabel, route.peerId.toString())
                    SheetKeyValueRow(versionLabel, route.version.ifBlank { "--" })
                    route.stunInfo?.let {
                        SheetKeyValueRow(natTypeLabel, stringResource(it.udpNatType.labelRes), monospace = false)
                    }
                    SheetKeyValueRow(stringResource(R.string.status_network), network, monospace = false)
                }
            }
        }
    }
}

@Composable
internal fun ExitNodeStatusBadge(
    status: ExitNodeEffectiveStatus,
    modifier: Modifier = Modifier,
) {
    val statusColors = LocalStatusColors.current
    when (status) {
        ExitNodeEffectiveStatus.OVERRIDDEN_BY_MANUAL_ROUTES -> {
            PillBadge(
                text = stringResource(R.string.status_exit_node_manual_routes_short),
                containerColor = statusColors.warningContainer,
                labelColor = statusColors.onWarningContainer,
                modifier = modifier,
            )
        }

        ExitNodeEffectiveStatus.ACTIVE -> {
            PillBadge(
                text = stringResource(R.string.status_exit_node_status_active),
                containerColor = statusColors.successContainer,
                labelColor = statusColors.onSuccessContainer,
                modifier = modifier,
            )
        }

        ExitNodeEffectiveStatus.WAITING_ADVERTISE,
        ExitNodeEffectiveStatus.OFFLINE,
        -> {
            PillBadge(
                text = stringResource(R.string.status_exit_node_status_waiting),
                containerColor = statusColors.warningContainer,
                labelColor = statusColors.onWarningContainer,
                modifier = modifier,
            )
        }

        ExitNodeEffectiveStatus.NONE -> {}
    }
}

@Composable
private fun ExitNodeWarningHint(
    status: ExitNodeEffectiveStatus,
    modifier: Modifier = Modifier,
) {
    if (status != ExitNodeEffectiveStatus.WAITING_ADVERTISE && status != ExitNodeEffectiveStatus.OFFLINE) {
        return
    }
    val statusColors = LocalStatusColors.current
    Text(
        text =
            if (status == ExitNodeEffectiveStatus.OFFLINE) {
                stringResource(R.string.status_exit_node_offline_hint)
            } else {
                stringResource(R.string.status_exit_node_waiting_hint)
            },
        style = MaterialTheme.typography.bodySmall,
        color = statusColors.onWarningContainer,
        modifier = modifier,
    )
}

@Composable
private fun ExitNodePillButton(
    text: String,
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    textStyle: TextStyle,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    border: BorderStroke? = null,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .then(
                    if (!enabled) {
                        Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Text(
                text = text,
                style = textStyle,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun ExitNodeInlineToggleButton(
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    ExitNodePillButton(
        text =
            stringResource(
                if (isActive) {
                    R.string.status_exit_node_action_disable
                } else {
                    R.string.status_exit_node_action_enable
                },
            ),
        onClick = onClick,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
        textStyle = MaterialTheme.typography.labelMedium,
        horizontalPadding = 14.dp,
        modifier = modifier,
        enabled = enabled,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = contentAlpha)),
    )
}

@Composable
internal fun ExitNodeStopHostingButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val statusColors = LocalStatusColors.current
    val containerAlpha = if (enabled) 1f else 0.5f
    val contentAlpha = if (enabled) 1f else 0.38f
    ExitNodePillButton(
        text = stringResource(R.string.status_exit_node_action_stop),
        onClick = onClick,
        containerColor = statusColors.warningContainer.copy(alpha = containerAlpha),
        contentColor = statusColors.onWarningContainer.copy(alpha = contentAlpha),
        textStyle = MaterialTheme.typography.labelLarge,
        horizontalPadding = 16.dp,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
private fun ExitNodeHostingNotice(
    stopButtonTestTag: String,
    onStopHosting: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val statusColors = LocalStatusColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.status_exit_node_hosting_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            ExitNodeStopHostingButton(
                onClick = onStopHosting,
                enabled = enabled,
                modifier = Modifier.testTag(stopButtonTestTag),
            )
        }
        Text(
            text = stringResource(R.string.status_exit_node_hosting_caution),
            style = MaterialTheme.typography.bodySmall,
            color = statusColors.onWarningContainer,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** 出口节点摘要卡：展示当前激活的出口节点主机名与 IPv4（或「无」），并在本机托管出口节点时展示警示与一键停止按钮。 */
@Composable
private fun ExitNodeSummaryCard(
    exitNodes: ExitNodeSummaryListUiModel,
    allowLanAccess: Boolean = false,
    pendingExitNodeNetworks: Set<String> = emptySet(),
    onClick: () -> Unit,
    onToggleExitNode: (ExitNodeSummaryUiModel) -> Unit = {},
    onStopHosting: (ExitNodeSummaryUiModel) -> Unit = {},
) {
    LocalExitNodeSummaryCardCompositionObserver.current?.invoke()
    val statusColors = LocalStatusColors.current
    val noneLabel = stringResource(R.string.status_exit_node_none)
    val pickLabel = stringResource(R.string.status_a11y_pick_exit_node)
    val hostingBadgeLabel = stringResource(R.string.status_exit_node_hosting_badge)
    val single = exitNodes.items.singleOrNull()
    val anyHosting = exitNodes.items.any { it.isHostingExitNode }
    val showLanAllowedBadge = allowLanAccess && exitNodes.items.any { it.status == ExitNodeEffectiveStatus.ACTIVE }
    val showHeaderBadges =
        showLanAllowedBadge ||
            (single != null && (single.isHostingExitNode || single.status != ExitNodeEffectiveStatus.NONE))

    AppCard(
        modifier =
            if (anyHosting) {
                Modifier.border(
                    width = 1.dp,
                    color = statusColors.warning.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.large,
                )
            } else {
                Modifier
            },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = pickLabel, onClick = onClick)
                .padding(16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        AppIcons.Language,
                        contentDescription = null,
                        tint = if (anyHosting) statusColors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        stringResource(R.string.status_exit_node),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (anyHosting) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    AppIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (showHeaderBadges) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showLanAllowedBadge) {
                        PillBadge(
                            text = stringResource(R.string.status_exit_node_lan_allowed_badge),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (single != null && single.isHostingExitNode) {
                        PillBadge(
                            text = hostingBadgeLabel,
                            containerColor = statusColors.warningContainer,
                            labelColor = statusColors.onWarningContainer,
                        )
                    }
                    if (single != null) {
                        ExitNodeStatusBadge(status = single.status)
                    }
                }
            }

            if (single != null) {
                val hasActive = single.configuredExitNodes.isNotEmpty()
                val canToggle = !single.manualRoutesActive && (hasActive || single.lastUsedExitNode != null)
                val isPending = exitNodePendingKey(single.savedNetworkId, single.network) in pendingExitNodeNetworks
                if (single.isHostingExitNode && !hasActive) {
                    ExitNodeHostingNotice(
                        stopButtonTestTag = "status_exit_node_stop_hosting",
                        onStopHosting = { onStopHosting(single) },
                        enabled = !isPending,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                } else {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            when {
                                single.activePeerHostname != null && single.activePeerIp != null -> {
                                    Text(
                                        single.activePeerHostname,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        single.activePeerIp,
                                        style =
                                            MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }

                                single.configuredExitNodes.isNotEmpty() -> {
                                    Text(
                                        single.configuredExitNodes.joinToString(", "),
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

                                else -> {
                                    Text(
                                        noneLabel,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val rememberedLabel = single.lastUsedExitNodeHostname ?: single.lastUsedExitNode
                                    if (!single.manualRoutesActive && rememberedLabel != null) {
                                        Text(
                                            text = stringResource(R.string.status_exit_node_last_used, rememberedLabel),
                                            style =
                                                MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily =
                                                        if (single.lastUsedExitNodeHostname == null) {
                                                            FontFamily.Monospace
                                                        } else {
                                                            FontFamily.Default
                                                        },
                                                    fontFeatureSettings =
                                                        if (single.lastUsedExitNodeHostname == null) "tnum" else null,
                                                ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                        if (canToggle) {
                            ExitNodeInlineToggleButton(
                                isActive = hasActive,
                                onClick = { onToggleExitNode(single) },
                                enabled = !isPending,
                                modifier = Modifier.testTag("status_exit_node_toggle"),
                            )
                        }
                    }
                    ExitNodeWarningHint(
                        status = single.status,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (single.isHostingExitNode) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 10.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        )
                        ExitNodeHostingNotice(
                            stopButtonTestTag = "status_exit_node_stop_hosting",
                            onStopHosting = { onStopHosting(single) },
                            enabled = !isPending,
                        )
                    }
                }
            } else {
                Column(
                    Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    exitNodes.items.forEach { entry ->
                        val summaryText =
                            when {
                                entry.activePeerHostname != null && entry.activePeerIp != null -> {
                                    "${entry.activePeerHostname} · ${entry.activePeerIp}"
                                }

                                entry.configuredExitNodes.isNotEmpty() -> {
                                    entry.configuredExitNodes.joinToString(", ")
                                }

                                else -> {
                                    noneLabel
                                }
                            }
                        val hasActive = entry.activePeerIp != null || entry.configuredExitNodes.isNotEmpty()
                        val canToggle =
                            !entry.manualRoutesActive &&
                                (entry.configuredExitNodes.isNotEmpty() || entry.lastUsedExitNode != null)
                        val isEntryPending =
                            exitNodePendingKey(entry.savedNetworkId, entry.network) in pendingExitNodeNetworks
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    entry.network,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (entry.isHostingExitNode) {
                                    PillBadge(
                                        text = hostingBadgeLabel,
                                        containerColor = statusColors.warningContainer,
                                        labelColor = statusColors.onWarningContainer,
                                    )
                                }
                                ExitNodeStatusBadge(status = entry.status)
                            }
                            if (entry.isHostingExitNode && !hasActive) {
                                ExitNodeHostingNotice(
                                    stopButtonTestTag = "status_exit_node_stop_hosting_${entry.network}",
                                    onStopHosting = { onStopHosting(entry) },
                                    enabled = !isEntryPending,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            } else {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            summaryText,
                                            style =
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontFamily = if (hasActive) FontFamily.Monospace else FontFamily.Default,
                                                    fontFeatureSettings = if (hasActive) "tnum" else null,
                                                    fontWeight = if (hasActive) FontWeight.Medium else FontWeight.Normal,
                                                ),
                                            color =
                                                if (hasActive) {
                                                    MaterialTheme.colorScheme.onSurface
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        val rememberedLabel = entry.lastUsedExitNodeHostname ?: entry.lastUsedExitNode
                                        if (!hasActive && !entry.manualRoutesActive && rememberedLabel != null) {
                                            Text(
                                                text = stringResource(R.string.status_exit_node_last_used, rememberedLabel),
                                                style =
                                                    MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily =
                                                            if (entry.lastUsedExitNodeHostname == null) {
                                                                FontFamily.Monospace
                                                            } else {
                                                                FontFamily.Default
                                                            },
                                                        fontFeatureSettings =
                                                            if (entry.lastUsedExitNodeHostname == null) "tnum" else null,
                                                    ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                    }
                                    if (canToggle) {
                                        ExitNodeInlineToggleButton(
                                            isActive = entry.configuredExitNodes.isNotEmpty(),
                                            onClick = { onToggleExitNode(entry) },
                                            enabled = !isEntryPending,
                                            modifier = Modifier.testTag("status_exit_node_toggle_${entry.network}"),
                                        )
                                    }
                                }
                                ExitNodeWarningHint(
                                    status = entry.status,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                                if (entry.isHostingExitNode) {
                                    ExitNodeHostingNotice(
                                        stopButtonTestTag = "status_exit_node_stop_hosting_${entry.network}",
                                        onStopHosting = { onStopHosting(entry) },
                                        enabled = !isEntryPending,
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 出口节点选择底部弹窗（ModalBottomSheet）：按运行网络分组，优先展示通告默认路由的节点，支持一键切换、清空或将本机作为出口节点运行。 */
@Composable
internal fun ExitNodePickerSheet(
    exitNodes: List<NetworkExitNodeUiModel>,
    allowLanAccess: Boolean,
    onToggleAllowLanAccess: (Boolean) -> Unit,
    onSelect: (savedNetworkId: String?, networkName: String, peerIp: String?) -> Unit,
    onToggleRunAsExitNode: (savedNetworkId: String?, networkName: String, enable: Boolean) -> Unit = { _, _, _ -> },
    onDismiss: () -> Unit,
    pendingExitNodeNetworks: Set<String> = emptySet(),
    peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>>? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val statusColors = LocalStatusColors.current
    val multiNetwork = exitNodes.size > 1
    val noneLabel = stringResource(R.string.status_exit_node_none)
    val noneSubtitle = stringResource(R.string.status_exit_node_none_subtitle)
    val capableBadge = stringResource(R.string.status_exit_node_capable_badge)
    val manualNotice = stringResource(R.string.status_exit_node_manual_routes_notice)
    val hostingBlocksRemoteNotice = stringResource(R.string.status_exit_node_hosting_blocks_remote_notice)
    val emptyPeersHint = stringResource(R.string.status_exit_node_empty_peers)
    val notAdvertisedLabel = stringResource(R.string.status_exit_node_not_advertised)
    val runAsExitNodeTitle = stringResource(R.string.status_exit_node_run_as_exit_node)
    val runAsExitNodeCaution = stringResource(R.string.status_exit_node_hosting_caution)
    val runAsExitNodeDisabledSubtitle = stringResource(R.string.status_exit_node_run_as_exit_node_disabled_subtitle)
    val latencyFmt = stringResource(R.string.status_peer_latency)

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        snackbarHostState = snackbarHostState,
    ) {
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            item(key = "header", contentType = "header") {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.status_exit_node_picker_title),
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 22.sp,
                                lineHeight = 28.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            AppIcons.Close,
                            contentDescription = stringResource(R.string.common_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            item(key = "allow_lan", contentType = "allow_lan") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SwitchRow(
                        title = stringResource(R.string.status_exit_node_allow_lan),
                        subtitle = stringResource(R.string.status_exit_node_allow_lan_subtitle),
                        checked = allowLanAccess,
                        onCheckedChange = onToggleAllowLanAccess,
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(top = 16.dp, bottom = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
            }

            exitNodes.forEachIndexed { groupIndex, group ->
                val groupKey = group.savedNetworkId ?: "${group.network}-$groupIndex"
                val isGroupPending =
                    exitNodePendingKey(group.savedNetworkId, group.network) in pendingExitNodeNetworks
                val enabled = !group.manualRoutesActive && !isGroupPending
                val remoteSelectionEnabled = enabled && !group.isHostingExitNode
                val isNoneSelected = group.configuredExitNodes.isEmpty()

                if (groupIndex > 0) {
                    item(key = "group-spacer-$groupKey", contentType = "group_spacer") {
                        Spacer(Modifier.height(20.dp))
                    }
                }

                if (multiNetwork) {
                    item(key = "group-title-$groupKey", contentType = "group_title") {
                        SheetSectionTitle(group.network)
                    }
                }

                item(key = "run-as-exit-$groupKey", contentType = "run_as_exit") {
                    val hasRemoteExitNode = group.configuredExitNodes.isNotEmpty()
                    val runAsExitEnabled = (group.isHostingExitNode || !hasRemoteExitNode) && !isGroupPending
                    Surface(
                        color =
                            if (group.isHostingExitNode) {
                                statusColors.warningContainer.copy(alpha = 0.5f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        shape = RoundedCornerShape(16.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                    ) {
                        SwitchRow(
                            title = runAsExitNodeTitle,
                            subtitle =
                                if (!group.isHostingExitNode && hasRemoteExitNode) {
                                    runAsExitNodeDisabledSubtitle
                                } else {
                                    runAsExitNodeCaution
                                },
                            checked = group.isHostingExitNode,
                            enabled = runAsExitEnabled,
                            onCheckedChange = { next ->
                                onToggleRunAsExitNode(group.savedNetworkId, group.network, next)
                            },
                            modifier =
                                Modifier.testTag(
                                    if (multiNetwork) {
                                        "exit_node_picker_run_as_exit_${group.network}"
                                    } else {
                                        "exit_node_picker_run_as_exit"
                                    },
                                ),
                        )
                    }
                }

                if (group.manualRoutesActive) {
                    item(key = "group-manual-$groupKey", contentType = "manual_routes_notice") {
                        Surface(
                            color = statusColors.warningContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                        ) {
                            Text(
                                manualNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColors.onWarningContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                } else if (group.isHostingExitNode) {
                    item(key = "group-hosting-$groupKey", contentType = "hosting_blocks_remote_notice") {
                        Surface(
                            color = statusColors.warningContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                        ) {
                            Text(
                                hostingBlocksRemoteNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColors.onWarningContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                }

                item(key = "none-$groupKey", contentType = "exit_node_option") {
                    val onSelectNone =
                        remember(onSelect, group.savedNetworkId, group.network) {
                            { onSelect(group.savedNetworkId, group.network, null) }
                        }
                    ExitNodeOptionRow(
                        observationKey = "none-${group.network}",
                        title = noneLabel,
                        subtitle = noneSubtitle,
                        selected = isNoneSelected,
                        enabled = enabled,
                        monospaceSubtitle = false,
                        onClick = onSelectNone,
                    )
                }

                if (group.candidates.isEmpty()) {
                    item(key = "empty-$groupKey", contentType = "empty_hint") {
                        Text(
                            emptyPeersHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                        )
                    }
                } else {
                    items(
                        items = group.candidates,
                        key = { candidate -> "candidate-$groupKey-${candidate.key}" },
                        contentType = { "exit_node_option" },
                    ) { candidate ->
                        val latencyText =
                            candidate.latencyBadge
                                .takeIf { !it.connecting }
                                ?.latencyMs
                                ?.let { latencyFmt.format(it) }
                        val onSelectCandidate =
                            remember(onSelect, group.savedNetworkId, group.network, candidate.ip) {
                                { onSelect(group.savedNetworkId, group.network, candidate.ip) }
                            }
                        ExitNodeOptionRow(
                            observationKey = candidate.key,
                            title = candidate.hostname,
                            subtitle =
                                if (candidate.isExitCapable) {
                                    candidate.ip
                                } else {
                                    "${candidate.ip} · $notAdvertisedLabel"
                                },
                            selected = candidate.isSelected,
                            enabled = remoteSelectionEnabled && candidate.isExitCapable,
                            monospaceSubtitle = candidate.isExitCapable,
                            badgeText = if (candidate.isExitCapable) capableBadge else null,
                            dotColor = if (candidate.isDirect) statusColors.success else statusColors.warning,
                            trailingMeta = latencyText,
                            peerLiveMetrics = peerLiveMetrics,
                            liveMetricsKey = candidate.key,
                            onClick = onSelectCandidate,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExitNodeOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    monospaceSubtitle: Boolean,
    badgeText: String? = null,
    dotColor: Color? = null,
    trailingMeta: String? = null,
    observationKey: String? = null,
    peerLiveMetrics: StateFlow<Map<String, PeerLiveMetrics>>? = null,
    liveMetricsKey: String? = null,
    onClick: () -> Unit,
) {
    val liveBadge: PeerLatencyBadge? =
        if (peerLiveMetrics != null && liveMetricsKey != null) {
            val badgeFlow =
                remember(peerLiveMetrics, liveMetricsKey) {
                    peerLiveMetrics
                        .map { it[liveMetricsKey]?.latencyBadge }
                        .distinctUntilChanged()
                }
            val initialBadge = remember(peerLiveMetrics, liveMetricsKey) { peerLiveMetrics.value[liveMetricsKey]?.latencyBadge }
            val collected by badgeFlow.collectAsStateWithLifecycle(initialValue = initialBadge)
            collected
        } else {
            null
        }
    val effectiveTrailingMeta =
        if (liveBadge != null) {
            liveBadge
                .takeIf { !it.connecting }
                ?.latencyMs
                ?.let { stringResource(R.string.status_peer_latency, it) }
        } else {
            trailingMeta
        }
    if (observationKey != null) {
        LocalExitNodeOptionRowCompositionObserver.current?.invoke(observationKey)
    }
    val rowBg =
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        } else {
            Color.Transparent
        }
    val rowShape = RoundedCornerShape(12.dp)
    Surface(
        color = rowBg,
        shape = rowShape,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .alpha(if (enabled) 1f else 0.45f)
                .clip(rowShape)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dotColor != null) {
                StatusDot(color = dotColor, size = 7.dp, pulse = false)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (badgeText != null) {
                        PillBadge(
                            text = badgeText,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
                Text(
                    subtitle,
                    style =
                        if (monospaceSubtitle) {
                            MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            )
                        } else {
                            MaterialTheme.typography.bodySmall
                        },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (monospaceSubtitle) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (effectiveTrailingMeta != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    effectiveTrailingMeta,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Spacer(Modifier.width(10.dp))
                Icon(
                    AppIcons.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** 子网路由摘要卡：展示远端对等节点通告的子网启用数量、关闭态或手动路由覆盖提示，点击打开管理弹窗。 */
@Composable
private fun SubnetRoutesSummaryCard(
    subnetRoutes: List<NetworkSubnetRoutesUiModel>,
    onClick: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val offLabel = stringResource(R.string.status_subnet_routes_off)
    val manualShortLabel = stringResource(R.string.status_exit_node_manual_routes_short)
    val activeBadgeLabel = stringResource(R.string.status_exit_node_status_active)
    val openLabel = stringResource(R.string.status_subnet_routes_a11y_open)
    val single = subnetRoutes.singleOrNull()

    AppCard {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = openLabel, onClick = onClick)
                .padding(16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        AppIcons.AltRoute,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        stringResource(R.string.status_subnet_routes),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    AppIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (single != null) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val summaryText =
                        when {
                            single.manualRoutesActive -> {
                                stringResource(
                                    R.string.status_subnet_routes_summary_manual_override,
                                    single.totalCount,
                                )
                            }

                            !single.acceptPeerSubnets -> {
                                stringResource(
                                    R.string.status_subnet_routes_summary_disabled,
                                    single.totalCount,
                                )
                            }

                            else -> {
                                stringResource(
                                    R.string.status_subnet_routes_active_of_total,
                                    single.activeCount,
                                    single.totalCount,
                                )
                            }
                        }
                    Text(
                        summaryText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight =
                            if (!single.manualRoutesActive && single.acceptPeerSubnets && single.activeCount > 0) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Medium
                            },
                        color =
                            if (!single.manualRoutesActive && single.acceptPeerSubnets && single.activeCount > 0) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    when {
                        single.manualRoutesActive -> {
                            Spacer(Modifier.width(8.dp))
                            PillBadge(
                                text = manualShortLabel,
                                containerColor = statusColors.warningContainer,
                                labelColor = statusColors.onWarningContainer,
                            )
                        }

                        !single.acceptPeerSubnets || single.activeCount == 0 -> {
                            Spacer(Modifier.width(8.dp))
                            PillBadge(
                                text = offLabel,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        else -> {
                            Spacer(Modifier.width(8.dp))
                            PillBadge(
                                text = activeBadgeLabel,
                                containerColor = statusColors.successContainer,
                                labelColor = statusColors.onSuccessContainer,
                            )
                        }
                    }
                }
            } else {
                Column(
                    Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    subnetRoutes.forEach { entry ->
                        val summaryText =
                            when {
                                entry.manualRoutesActive -> {
                                    manualShortLabel
                                }

                                !entry.acceptPeerSubnets -> {
                                    offLabel
                                }

                                else -> {
                                    stringResource(
                                        R.string.status_subnet_routes_active_of_total,
                                        entry.activeCount,
                                        entry.totalCount,
                                    )
                                }
                            }
                        val isActive = !entry.manualRoutesActive && entry.acceptPeerSubnets && entry.activeCount > 0
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                entry.network,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                summaryText,
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                                    ),
                                color =
                                    when {
                                        entry.manualRoutesActive -> statusColors.warning
                                        isActive -> MaterialTheme.colorScheme.onSurface
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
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

/** 子网路由管理底部弹窗（ModalBottomSheet）：按网络分组提供总开关与单条 CIDR 排除开关。 */
@Composable
internal fun SubnetRoutesSheet(
    subnetRoutes: List<NetworkSubnetRoutesUiModel>,
    onToggleAcceptPeerSubnets: (savedNetworkId: String?, networkName: String, accept: Boolean) -> Unit,
    onToggleRemoteSubnet: (savedNetworkId: String?, networkName: String, cidr: String, included: Boolean) -> Unit,
    onDismiss: () -> Unit,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val statusColors = LocalStatusColors.current
    val haptics = rememberHaptics()
    val single = subnetRoutes.singleOrNull()
    val totalActive = subnetRoutes.sumOf { it.activeCount }
    val totalCount = subnetRoutes.sumOf { it.totalCount }
    val headerSubtitle =
        if (single != null) {
            stringResource(
                R.string.status_subnet_routes_subtitle_single,
                single.activeCount,
                single.totalCount,
                single.network,
            )
        } else {
            stringResource(
                R.string.status_subnet_routes_active_of_total,
                totalActive,
                totalCount,
            )
        }
    val manualNotice = stringResource(R.string.status_subnet_routes_manual_routes_notice)

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        snackbarHostState = snackbarHostState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.status_subnet_routes),
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 22.sp,
                                lineHeight = 28.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        headerSubtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        AppIcons.Close,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            subnetRoutes.forEachIndexed { groupIndex, group ->
                if (groupIndex > 0) {
                    Spacer(Modifier.height(24.dp))
                }
                if (single == null) {
                    SheetSectionTitle(
                        stringResource(
                            R.string.status_subnet_routes_subtitle_single,
                            group.activeCount,
                            group.totalCount,
                            group.network,
                        ),
                    )
                }

                if (group.manualRoutesActive) {
                    Surface(
                        color = statusColors.warningContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 14.dp),
                    ) {
                        Text(
                            manualNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColors.onWarningContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }

                val masterEnabled = !group.manualRoutesActive
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .alpha(if (masterEnabled) 1f else 0.55f),
                ) {
                    SwitchRow(
                        title = stringResource(R.string.status_subnet_routes_accept_title),
                        subtitle = stringResource(R.string.status_subnet_routes_accept_subtitle),
                        checked = group.acceptPeerSubnets,
                        enabled = masterEnabled,
                        onCheckedChange = { checked ->
                            onToggleAcceptPeerSubnets(group.savedNetworkId, group.network, checked)
                        },
                    )
                }

                Spacer(Modifier.height(20.dp))

                Text(
                    stringResource(R.string.status_subnet_routes_advertised_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )

                val rowSwitchEnabled = !group.manualRoutesActive && group.acceptPeerSubnets
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .alpha(if (rowSwitchEnabled) 1f else 0.55f),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        group.routes.forEach { item ->
                            val included = !item.isExcluded
                            val peersText = item.advertisingPeers.joinToString(", ")
                            val subtitle =
                                if (item.isExcluded) {
                                    stringResource(R.string.status_subnet_routes_via_excluded, peersText)
                                } else {
                                    stringResource(R.string.status_subnet_routes_via, peersText)
                                }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = included,
                                        enabled = rowSwitchEnabled,
                                        role = Role.Switch,
                                        onValueChange = { next ->
                                            haptics.toggle(next)
                                            onToggleRemoteSubnet(group.savedNetworkId, group.network, item.cidr, next)
                                        },
                                    ).padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        item.cidr,
                                        style =
                                            MaterialTheme.typography.bodyMedium.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontFeatureSettings = "tnum",
                                                fontWeight = FontWeight.Medium,
                                            ),
                                        color =
                                            if (included && rowSwitchEnabled) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                Switch(
                                    checked = included,
                                    onCheckedChange = null,
                                    enabled = rowSwitchEnabled,
                                    colors = appSwitchColors(),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                stringResource(R.string.status_subnet_routes_footer_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ZeroPeerRecoveryCard(
    activeNetworks: List<ActiveNetworkMeta>,
    onEditNetwork: (String) -> Unit,
    onOpenNetworks: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val methods = activeNetworks.mapNotNull { it.networkingMethod }
    val isStandaloneOnly = methods.isNotEmpty() && methods.all { it == NetworkingMethod.Standalone }
    val isManualOnly = methods.isNotEmpty() && methods.all { it == NetworkingMethod.Manual }
    val titleRes =
        if (isStandaloneOnly) {
            R.string.status_peers_empty_standalone_title
        } else {
            R.string.status_peers_empty
        }
    val hintRes =
        when {
            isStandaloneOnly -> R.string.status_peers_empty_standalone_hint
            isManualOnly -> R.string.status_peers_empty_manual_hint
            else -> R.string.status_peers_empty_public_hint
        }
    val singleEditableNetworkId = activeNetworks.singleOrNull()?.savedNetworkId

    GroupedListItemSurface(isFirst = true, isLast = true) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(hintRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                if (singleEditableNetworkId != null) {
                    FilledTonalButton(onClick = { onEditNetwork(singleEditableNetworkId) }) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.status_action_edit_network))
                    }
                } else {
                    FilledTonalButton(onClick = onOpenNetworks) {
                        Text(stringResource(R.string.status_action_open_networks))
                    }
                }
                TextButton(onClick = onOpenLogs) {
                    Icon(
                        AppIcons.Terminal,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.status_view_logs))
                }
            }
        }
    }
}
