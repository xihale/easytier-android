package com.easytier.android.ui.screens.status

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.LatencyTier
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerLatencyBadge
import com.easytier.android.data.model.PeerRoutePair
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.peerLatencyBadge
import com.easytier.android.data.model.peerRoutePairs
import com.easytier.android.data.model.publicIps
import com.easytier.android.data.model.publicListeners
import com.easytier.android.ui.components.AppCard
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedListItemSurface
import com.easytier.android.ui.components.InfoRow
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.components.LatencySparkline
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.RateChart
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.SharedPulseProvider
import com.easytier.android.ui.components.StatusDot
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.Format
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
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
)

/** 对等节点连接类型单选筛选枚举。 */
enum class PeerFilterType {
    ALL,
    P2P,
    RELAY,
    PUBLIC_SERVER,
}

/** 节点实时延迟诊断单次采样。 */
@Immutable
data class PeerLatencySample(
    val latencyMs: Long?,
    val lossPercent: Float?,
    val usesPathLatencyFallback: Boolean,
    val isRelayed: Boolean,
)

/** 节点实时延迟诊断 UI 状态：保存最多 30 拍滚动采样与聚合统计。 */
@Immutable
data class PeerDiagnosticUiState(
    val targetKey: Pair<String, Long>? = null,
    val isRunning: Boolean = false,
    val latencySamples: List<Long> = emptyList(),
    val latestLatencyMs: Long? = null,
    val minLatencyMs: Long? = null,
    val avgLatencyMs: Long? = null,
    val maxLatencyMs: Long? = null,
    val jitterMs: Long? = null,
    val currentLossPercent: Float? = null,
    val usesPathLatency: Boolean = false,
    val isRelayed: Boolean = false,
    val remainingSeconds: Int = 0,
)

/** 状态页不可变聚合快照：在后台线程完成排序、投影、筛选与流量汇总，主线程零推导开销。 */
@Immutable
data class StatusUiState(
    val running: List<Pair<String, NetworkInstanceRunningInfo>> = emptyList(),
    val peers: List<PeerRowUiModel> = emptyList(),
    val exitNodes: List<NetworkExitNodeUiModel> = emptyList(),
    val filteredPeers: List<PeerRowUiModel> = peers,
    val hasDirectPeer: Boolean = false,
    val hasMultiplePeerTypes: Boolean = false,
    val rxTotal: Long = 0L,
    val txTotal: Long = 0L,
    val isStarting: Boolean = false,
    val errorMessage: String? = null,
)

/** 节点详情弹窗按需解析结果：仅在用户点击打开弹窗时构建，轮询期间不分配 hostname 映射表。 */
internal data class PeerDetailData(
    val network: String,
    val pair: PeerRoutePair,
    val hostnames: Map<Long, String>,
)

internal fun projectStatusUiState(
    states: Map<String, InstanceState>,
    savedNetworks: List<SavedNetwork> = emptyList(),
): StatusUiState {
    val running =
        states.entries
            .mapNotNull { (name, state) -> (state as? InstanceState.Running)?.let { name to it.info } }
            .sortedBy { it.first }
    if (running.isEmpty()) {
        val isStarting = states.values.any { it is InstanceState.Starting }
        val errorMessage =
            states.values
                .filterIsInstance<InstanceState.Error>()
                .firstOrNull()
                ?.message
        return StatusUiState(
            isStarting = isStarting,
            errorMessage = errorMessage,
        )
    }
    val savedByName = savedNetworks.associateBy { it.config.networkName }
    val multi = running.size > 1
    var hasDirectPeer = false
    var rxTotal = 0L
    var txTotal = 0L
    val peers = ArrayList<PeerRowUiModel>()
    val exitNodes = ArrayList<NetworkExitNodeUiModel>(running.size)
    for ((network, info) in running) {
        val saved = savedByName[network]
        val config = saved?.config
        val manualRoutesActive = config?.enableManualRoutes == true && !config.routes.isNullOrEmpty()
        val configuredExitNodes =
            config
                ?.exitNodes
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val exitNodeSet = configuredExitNodes.toSet()
        val exitCapableCandidates = ArrayList<ExitNodeCandidateUiModel>()
        val otherCandidates = ArrayList<ExitNodeCandidateUiModel>()

        for (peer in info.peers) {
            for (conn in peer.conns) {
                val stats = conn.stats
                if (stats != null) {
                    rxTotal += stats.rxBytesLong
                    txTotal += stats.txBytesLong
                }
            }
        }
        for (pair in info.peerRoutePairs()) {
            val route = pair.route
            val isDirect = route.isDirect
            if (isDirect) hasDirectPeer = true
            val conn = pair.defaultConn
            val hostname = route.hostname.takeIf { it.isNotBlank() } ?: "peer-${route.peerId}"
            val peerIp = route.ipv4Addr?.toIpString()
            val latencyBadge = peerLatencyBadge(conn?.stats?.latencyMs, route.pathLatency)
            val key = "$network-${route.peerId}"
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
                ),
            )
            if (peerIp != null && TunRoutePlanner.isValidExitNodeIpv4(peerIp)) {
                val isExitCapable = TunRoutePlanner.isExitCapableRoute(route)
                val candidate =
                    ExitNodeCandidateUiModel(
                        key = key,
                        network = network,
                        peerId = route.peerId,
                        hostname = hostname,
                        ip = peerIp,
                        isExitCapable = isExitCapable,
                        isSelected = TunRoutePlanner.matchesExitNode(route, exitNodeSet),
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
        val rankedCandidates = exitCapableCandidates + otherCandidates
        val activeCandidate = rankedCandidates.firstOrNull { it.isSelected }
        exitNodes.add(
            NetworkExitNodeUiModel(
                network = network,
                savedNetworkId = saved?.id,
                activePeerHostname = activeCandidate?.hostname,
                activePeerIp = activeCandidate?.ip,
                configuredExitNodes = configuredExitNodes,
                manualRoutesActive = manualRoutesActive,
                candidates = rankedCandidates,
            ),
        )
    }
    return StatusUiState(
        running = running,
        peers = peers,
        exitNodes = exitNodes,
        filteredPeers = peers,
        hasDirectPeer = hasDirectPeer,
        hasMultiplePeerTypes = hasMultiplePeerTypes(peers),
        rxTotal = rxTotal,
        txTotal = txTotal,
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

internal fun extractPeerDiagnosticSample(pair: PeerRoutePair): PeerLatencySample {
    val route = pair.route
    val conn = pair.defaultConn
    val directLatencyMs = conn?.stats?.latencyMs?.takeIf { it > 0L }
    val pathLatencyMs = route.pathLatency.takeIf { it > 0L }
    val effectiveLatencyMs = directLatencyMs ?: pathLatencyMs
    val usesPathFallback = directLatencyMs == null && (conn == null || pathLatencyMs != null)
    val lossPercent = conn?.let { (it.lossRate * 100f).coerceIn(0f, 100f) }
    val isRelayed = conn == null || (!route.isDirect && !route.isPublicServer)
    return PeerLatencySample(
        latencyMs = effectiveLatencyMs,
        lossPercent = lossPercent,
        usesPathLatencyFallback = usesPathFallback,
        isRelayed = isRelayed,
    )
}

internal fun appendDiagnosticSample(
    current: PeerDiagnosticUiState,
    sample: PeerLatencySample,
    remainingSeconds: Int,
    maxSamples: Int = DIAGNOSTIC_WINDOW_SIZE,
): PeerDiagnosticUiState {
    val updatedSamples =
        if (sample.latencyMs != null) {
            val next = ArrayList<Long>((current.latencySamples.size + 1).coerceAtMost(maxSamples))
            val drop = (current.latencySamples.size + 1 - maxSamples).coerceAtLeast(0)
            for (i in drop until current.latencySamples.size) {
                next.add(current.latencySamples[i])
            }
            next.add(sample.latencyMs)
            next
        } else {
            current.latencySamples
        }

    var minMs: Long? = null
    var maxMs: Long? = null
    var sum = 0L
    for (v in updatedSamples) {
        if (minMs == null || v < minMs) minMs = v
        if (maxMs == null || v > maxMs) maxMs = v
        sum += v
    }
    val avgMs = if (updatedSamples.isEmpty()) null else (sum.toDouble() / updatedSamples.size).roundToLong()
    val jitterMs =
        if (updatedSamples.size >= 2) {
            var deltaSum = 0L
            for (i in 1 until updatedSamples.size) {
                deltaSum += abs(updatedSamples[i] - updatedSamples[i - 1])
            }
            (deltaSum.toDouble() / (updatedSamples.size - 1)).roundToLong()
        } else if (updatedSamples.size == 1) {
            0L
        } else {
            null
        }

    return current.copy(
        latencySamples = updatedSamples,
        latestLatencyMs = sample.latencyMs ?: current.latestLatencyMs,
        minLatencyMs = minMs,
        avgLatencyMs = avgMs,
        maxLatencyMs = maxMs,
        jitterMs = jitterMs,
        currentLossPercent = sample.lossPercent,
        usesPathLatency = sample.usesPathLatencyFallback,
        isRelayed = sample.isRelayed,
        remainingSeconds = remainingSeconds.coerceAtLeast(0),
    )
}

internal const val DIAGNOSTIC_WINDOW_SIZE = 30

internal fun resolvePeerDetail(
    running: List<Pair<String, NetworkInstanceRunningInfo>>,
    network: String,
    peerId: Long,
): PeerDetailData? {
    val info = running.firstOrNull { it.first == network }?.second ?: return null
    val route = info.routes.firstOrNull { it.peerId == peerId } ?: return null
    val peer = info.peers.firstOrNull { it.peerId == peerId }
    val hostnames =
        info.routes.associate { r ->
            r.peerId to (r.hostname.takeIf { it.isNotBlank() } ?: "peer-${r.peerId}")
        }
    return PeerDetailData(
        network = network,
        pair = PeerRoutePair(route = route, peer = peer),
        hostnames = hostnames,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun projectStatusUiStateFlow(
    states: StateFlow<Map<String, InstanceState>>,
    savedNetworks: Flow<List<SavedNetwork>> = flowOf(emptyList()),
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): StateFlow<StatusUiState> =
    combine(
        states,
        savedNetworks.onStart { emit(emptyList()) },
    ) { stateMap, networks ->
        stateMap to networks
    }.mapLatest { (stateMap, networks) -> projectStatusUiState(stateMap, networks) }
        .flowOn(dispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusUiState(),
        )

/**
 * 持久化并单实例重载出口节点选择：
 * - [peerIp] 非空时仅接受合法非零 IPv4 地址；
 * - 手动路由覆盖生效时拒绝自动修改；
 * - 实际配置未变化时跳过保存与重载。
 */
internal suspend fun applyExitNodeSelection(
    networkName: String,
    peerIp: String?,
    loadSavedNetworks: suspend () -> List<SavedNetwork>,
    saveNetwork: suspend (SavedNetwork) -> Unit,
    reloadNetwork: (SavedNetwork) -> Unit,
): Boolean {
    val normalizedIp = peerIp?.trim()
    if (normalizedIp != null && !TunRoutePlanner.isValidExitNodeIpv4(normalizedIp)) {
        return false
    }
    val current = loadSavedNetworks().firstOrNull { it.config.networkName == networkName } ?: return false
    if (current.config.enableManualRoutes == true && !current.config.routes.isNullOrEmpty()) {
        return false
    }
    val newExitNodes = normalizedIp?.let { listOf(it) }
    val currentNormalized =
        current.config.exitNodes
            .orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    if (currentNormalized == newExitNodes.orEmpty()) {
        return false
    }
    val updated = current.copy(config = current.config.copy(exitNodes = newExitNodes))
    saveNetwork(updated)
    reloadNetwork(updated)
    return true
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
        if (filtered === state.filteredPeers) state else state.copy(filteredPeers = filtered)
    }.flowOn(dispatcher)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = StatusUiState(),
        )

/**
 * 流量速率采样器：直接复用后台投影好的 [StatusUiState.rxTotal] / [StatusUiState.txTotal]，
 * 在 O(1) 时间内计算 2 秒窗口速率与 60 拍滚动历史，避免在主线程重复遍历实例与节点连接。
 */
internal class TrafficRateTracker(
    private val historyLen: Int = HISTORY_LEN,
    private val tickSec: Long = TICK_SEC,
) {
    private val rxHistoryDeque = ArrayDeque<Long>(historyLen)
    private val txHistoryDeque = ArrayDeque<Long>(historyLen)

    private val _rxRateHistory = MutableStateFlow<List<Long>>(emptyList())
    val rxRateHistory: StateFlow<List<Long>> = _rxRateHistory.asStateFlow()

    private val _txRateHistory = MutableStateFlow<List<Long>>(emptyList())
    val txRateHistory: StateFlow<List<Long>> = _txRateHistory.asStateFlow()

    private var lastRxTotal: Long = -1L
    private var lastTxTotal: Long = -1L

    /** 重置采样基线（例如服务停止或尚无运行中实例时），避免下次启动产生跳变峰值。 */
    fun resetBaseline() {
        lastRxTotal = -1L
        lastTxTotal = -1L
    }

    /** 根据已投影的 [StatusUiState] 累加字节总数记录一拍速率样本。 */
    fun sample(state: StatusUiState) {
        if (state.running.isEmpty()) {
            resetBaseline()
            return
        }
        val rx = state.rxTotal
        val tx = state.txTotal

        val rxRate = if (lastRxTotal in 0 until rx) (rx - lastRxTotal) / tickSec else 0L
        val txRate = if (lastTxTotal in 0 until tx) (tx - lastTxTotal) / tickSec else 0L
        lastRxTotal = rx
        lastTxTotal = tx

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
    }
}

/**
 * 根据 [serviceRunning] 与生命周期状态门控 2 秒流量速率轮询：
 * - 服务未运行时立即重置采样基线并返回，不启动周期性协程唤醒；
 * - 服务运行时仅在 [Lifecycle.State.RESUMED] 期间以 [intervalMs] 节拍调用 [onTick]。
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
            delay(intervalMs)
            onTick()
        }
    }
}

/** 测试用重组观察点：生产环境恒为 null，无运行时订阅开销。 */
internal val LocalPeerRowCompositionObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 状态页 ViewModel：汇总全部运行中实例的流量并在后台线程投影不可变 UI 状态。 */
class StatusViewModel(
    val container: AppContainer,
    projectionDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    val states = container.engine.states
    val lifecycleState = container.vpnController.lifecycleState
    val serviceRunning = container.vpnController.serviceRunning
    val isNetworkAvailable = container.vpnController.isNetworkAvailable
    val serviceErrors = container.vpnController.serviceErrors

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedFilter = MutableStateFlow(PeerFilterType.ALL)
    val selectedFilter: StateFlow<PeerFilterType> = _selectedFilter.asStateFlow()

    private val baseUiState: StateFlow<StatusUiState> =
        projectStatusUiStateFlow(
            states = states,
            savedNetworks = container.networksRepository.networks,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    /** 切换或清空指定运行中网络的出口节点，持久化到 DataStore 后仅重载该单个实例。 */
    fun selectExitNode(
        networkName: String,
        peerIp: String?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            applyExitNodeSelection(
                networkName = networkName,
                peerIp = peerIp,
                loadSavedNetworks = { container.networksRepository.networks.first() },
                saveNetwork = { updated -> container.networksRepository.save(updated) },
                reloadNetwork = { updated -> container.vpnController.startNetwork(updated) },
            )
        }
    }

    val uiState: StateFlow<StatusUiState> =
        filterStatusUiStateFlow(
            baseState = baseUiState,
            searchQuery = _searchQuery,
            filterType = _selectedFilter,
            scope = viewModelScope,
            dispatcher = projectionDispatcher,
        )

    private val _diagnosticState = MutableStateFlow(PeerDiagnosticUiState())
    val diagnosticState: StateFlow<PeerDiagnosticUiState> = _diagnosticState.asStateFlow()

    private var diagnosticJob: Job? = null

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setFilter(filter: PeerFilterType) {
        _selectedFilter.value = filter
    }

    fun resetPeerFilters() {
        _searchQuery.value = ""
        _selectedFilter.value = PeerFilterType.ALL
    }

    /** 启动针对指定节点的有界 500ms 实时延迟诊断（最长 60 秒，保留最近 30 个采样点）。 */
    fun startPeerDiagnostics(
        network: String,
        peerId: Long,
    ) {
        diagnosticJob?.cancel()
        val target = network to peerId
        val totalSeconds = (DIAGNOSTIC_DURATION_MS / 1000L).toInt()
        _diagnosticState.value =
            PeerDiagnosticUiState(
                targetKey = target,
                isRunning = true,
                remainingSeconds = totalSeconds,
            )
        container.engine.startDiagnosticPolling(DIAGNOSTIC_DURATION_MS)

        diagnosticJob =
            viewModelScope.launch {
                try {
                    val totalSteps = (DIAGNOSTIC_DURATION_MS / DIAGNOSTIC_SAMPLE_INTERVAL_MS).toInt()
                    for (step in 0 until totalSteps) {
                        val remainingMs = DIAGNOSTIC_DURATION_MS - step * DIAGNOSTIC_SAMPLE_INTERVAL_MS
                        val remainingSec = ((remainingMs + 999L) / 1000L).toInt()
                        val runningInfo = (states.value[network] as? InstanceState.Running)?.info
                        if (runningInfo != null) {
                            val route = runningInfo.routes.firstOrNull { it.peerId == peerId }
                            if (route != null) {
                                val peer = runningInfo.peers.firstOrNull { it.peerId == peerId }
                                val sample = extractPeerDiagnosticSample(PeerRoutePair(route = route, peer = peer))
                                _diagnosticState.value =
                                    appendDiagnosticSample(
                                        current = _diagnosticState.value,
                                        sample = sample,
                                        remainingSeconds = remainingSec,
                                    )
                            }
                        }
                        if (!isActive) break
                        delay(DIAGNOSTIC_SAMPLE_INTERVAL_MS)
                    }
                } finally {
                    container.engine.stopDiagnosticPolling()
                    val cur = _diagnosticState.value
                    if (cur.targetKey == target && cur.isRunning) {
                        _diagnosticState.value = cur.copy(isRunning = false, remainingSeconds = 0)
                    }
                }
            }
    }

    /** 停止实时延迟诊断并恢复引擎正常轮询节拍。 */
    fun stopPeerDiagnostics(clearSamples: Boolean = false) {
        diagnosticJob?.cancel()
        diagnosticJob = null
        container.engine.stopDiagnosticPolling()
        _diagnosticState.value =
            if (clearSamples) {
                PeerDiagnosticUiState()
            } else {
                _diagnosticState.value.copy(isRunning = false, remainingSeconds = 0)
            }
    }

    override fun onCleared() {
        stopPeerDiagnostics(clearSamples = true)
        super.onCleared()
    }

    private val rateTracker = TrafficRateTracker()

    val rxRateHistory: StateFlow<List<Long>> = rateTracker.rxRateHistory
    val txRateHistory: StateFlow<List<Long>> = rateTracker.txRateHistory

    /** 重置流量速率采样基线（服务停止时调用）。 */
    fun resetRateBaseline() {
        rateTracker.resetBaseline()
    }

    /** 由 UI 周期调用：直接复用后台投影好的 [StatusUiState.rxTotal] / [StatusUiState.txTotal] 计算速率。 */
    fun tick() {
        rateTracker.sample(baseUiState.value)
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

    companion object {
        internal const val DIAGNOSTIC_SAMPLE_INTERVAL_MS = EasyTierEngine.FAST_POLL_INTERVAL_MS
        internal const val DIAGNOSTIC_DURATION_MS = EasyTierEngine.DIAGNOSTIC_POLL_MAX_DURATION_MS
    }
}

/** 状态页：Calm Instrument 风格，汇总全部运行中网络的本机信息 / 流量 / 对等节点。 */
@Composable
fun StatusScreen(
    container: AppContainer,
    onOpenLogs: () -> Unit = {},
    onOpenNetworks: () -> Unit = {},
) {
    val vm: StatusViewModel = viewModel { StatusViewModel(container) }
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val lifecycleState by vm.lifecycleState.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val isNetworkAvailable by vm.isNetworkAvailable.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val selectedFilter by vm.selectedFilter.collectAsStateWithLifecycle()
    val diagnosticState by vm.diagnosticState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    val enableVpn by remember(container) {
        container.settingsRepository.settings
            .map { it.enableVpn }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = true)

    val retryWithPermission =
        rememberWithVpnPermission(enabled = enableVpn) {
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
    DisposableEffect(lifecycleOwner, vm) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) {
                    vm.stopPeerDiagnostics()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stopPeerDiagnostics(clearSamples = true)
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

    StatusScreenContent(
        uiState = uiState,
        serviceRunning = serviceRunning,
        isNetworkAvailable = isNetworkAvailable,
        rxRateHistory = vm.rxRateHistory,
        txRateHistory = vm.txRateHistory,
        snackbarHostState = snackbarHostState,
        onSelectExitNode = vm::selectExitNode,
        lifecycleState = lifecycleState,
        searchQuery = searchQuery,
        onSearchQueryChange = vm::setSearchQuery,
        selectedFilter = selectedFilter,
        onFilterChange = vm::setFilter,
        onResetFilters = vm::resetPeerFilters,
        diagnosticState = diagnosticState,
        onStartDiagnostics = vm::startPeerDiagnostics,
        onStopDiagnostics = { vm.stopPeerDiagnostics(clearSamples = false) },
        onDismissDiagnostics = { vm.stopPeerDiagnostics(clearSamples = true) },
        onOpenLogs = onOpenLogs,
        onRetry = retryWithPermission,
        onOpenNetworks = onOpenNetworks,
    )
}

@Composable
internal fun StatusScreenContent(
    uiState: StatusUiState,
    serviceRunning: Boolean,
    isNetworkAvailable: Boolean,
    rxRateHistory: StateFlow<List<Long>>,
    txRateHistory: StateFlow<List<Long>>,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onSelectExitNode: (networkName: String, peerIp: String?) -> Unit = { _, _ -> },
    lifecycleState: ServiceLifecycleState =
        if (serviceRunning) {
            ServiceLifecycleState.Running
        } else {
            ServiceLifecycleState.Stopped
        },
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    selectedFilter: PeerFilterType = PeerFilterType.ALL,
    onFilterChange: (PeerFilterType) -> Unit = {},
    onResetFilters: () -> Unit = {},
    diagnosticState: PeerDiagnosticUiState = PeerDiagnosticUiState(),
    onStartDiagnostics: (network: String, peerId: Long) -> Unit = { _, _ -> },
    onStopDiagnostics: () -> Unit = {},
    onDismissDiagnostics: () -> Unit = onStopDiagnostics,
    onOpenLogs: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenNetworks: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val copiedLabel = stringResource(R.string.common_copied)
    val copyIpToClipboard: (String) -> Unit =
        remember(clipboard, copiedLabel, scope, snackbarHostState) {
            { ip ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ip", ip)))
                    snackbarHostState.showSnackbar(copiedLabel)
                }
            }
        }

    var selectedPeerKey by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var showExitNodePicker by remember { mutableStateOf(false) }
    var searchActive by remember { mutableStateOf(false) }
    val showSearchBar = searchActive && uiState.peers.isNotEmpty()
    val showFilterChips =
        uiState.peers.isNotEmpty() &&
            (showSearchBar || uiState.hasMultiplePeerTypes || selectedFilter != PeerFilterType.ALL)
    val displayedPeers = uiState.filteredPeers

    val isOffline =
        lifecycleState == ServiceLifecycleState.Offline ||
            (lifecycleState != ServiceLifecycleState.Stopped && !isNetworkAvailable)

    Box(Modifier.fillMaxSize()) {
        if (uiState.running.isEmpty()) {
            val starting = uiState.isStarting || lifecycleState == ServiceLifecycleState.Starting
            val errorMessage = uiState.errorMessage
            val offlineEmpty = errorMessage == null && !starting && isOffline
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = AppIcons.CloudOff,
                    title =
                        when {
                            errorMessage != null -> stringResource(R.string.status_empty_error)
                            offlineEmpty -> stringResource(R.string.status_empty_offline)
                            starting -> stringResource(R.string.state_starting)
                            else -> stringResource(R.string.status_empty_none)
                        },
                    hint =
                        when {
                            errorMessage != null -> errorMessage
                            offlineEmpty -> stringResource(R.string.status_empty_offline_hint)
                            starting -> stringResource(R.string.status_starting_hint)
                            else -> stringResource(R.string.status_empty_hint)
                        },
                    isLoading = starting && errorMessage == null,
                    action =
                        when {
                            errorMessage != null -> {
                                {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        FilledTonalButton(onClick = onRetry) {
                                            Text(stringResource(R.string.status_action_retry))
                                        }
                                        FilledTonalButton(onClick = onOpenLogs) {
                                            Icon(
                                                AppIcons.Terminal,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.status_view_logs))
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

                            !starting -> {
                                {
                                    FilledTonalButton(onClick = onOpenNetworks) {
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
            SharedPulseProvider(enabled = uiState.hasDirectPeer && selectedPeerKey == null && !showExitNodePicker) {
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
                            NodeInfoCard(uiState.running, onCopyIp = copyIpToClipboard)
                        }
                    }

                    item(key = "traffic", contentType = "traffic") {
                        Box(Modifier.padding(bottom = 20.dp)) {
                            TrafficCard(
                                rxRateHistory = rxRateHistory,
                                txRateHistory = txRateHistory,
                                rxTotal = uiState.rxTotal,
                                txTotal = uiState.txTotal,
                            )
                        }
                    }

                    if (uiState.exitNodes.isNotEmpty()) {
                        item(key = "exit_node", contentType = "exit_node") {
                            Box(Modifier.padding(bottom = 20.dp)) {
                                ExitNodeSummaryCard(
                                    exitNodes = uiState.exitNodes,
                                    onClick = { showExitNodePicker = true },
                                )
                            }
                        }
                    }

                    item(key = "peers_header", contentType = "peers_header") {
                        SectionHeader(
                            title = stringResource(R.string.status_peers_header, displayedPeers.size),
                            modifier = Modifier.padding(top = 0.dp, bottom = 8.dp),
                            trailing =
                                if (uiState.peers.isNotEmpty()) {
                                    {
                                        IconButton(
                                            onClick = {
                                                if (searchActive) {
                                                    searchActive = false
                                                    onSearchQueryChange("")
                                                } else {
                                                    searchActive = true
                                                }
                                            },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (searchActive) AppIcons.Close else Icons.Filled.Search,
                                                contentDescription =
                                                    if (searchActive) {
                                                        stringResource(R.string.common_close)
                                                    } else {
                                                        stringResource(R.string.common_search)
                                                    },
                                                tint =
                                                    if (searchActive) {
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
                                onClose = {
                                    searchActive = false
                                    onSearchQueryChange("")
                                },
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
                            GroupedListItemSurface(isFirst = true, isLast = true) {
                                Text(
                                    stringResource(R.string.status_peers_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                                )
                            }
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
                                            searchActive = false
                                            onResetFilters()
                                        },
                                    ) {
                                        Text(stringResource(R.string.status_peers_filter_reset))
                                    }
                                }
                            }
                        }
                    } else {
                        val lastIndex = displayedPeers.lastIndex
                        itemsIndexed(
                            items = displayedPeers,
                            key = { _, peer -> peer.key },
                            contentType = { _, _ -> "peer_row" },
                        ) { index, peer ->
                            val isFirst = index == 0
                            val isLast = index == lastIndex
                            val onPeerClick =
                                remember(peer.network, peer.peerId) {
                                    { selectedPeerKey = peer.network to peer.peerId }
                                }
                            val onPeerLongClick =
                                remember(peer.ip, copyIpToClipboard) {
                                    {
                                        peer.ip?.let(copyIpToClipboard)
                                        Unit
                                    }
                                }
                            GroupedListItemSurface(
                                isFirst = isFirst,
                                isLast = isLast,
                            ) {
                                PeerRow(
                                    peer = peer,
                                    onClick = onPeerClick,
                                    onLongClick = onPeerLongClick,
                                )
                            }
                        }
                    }
                }
            }
        }

        AppSnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        selectedPeerKey?.let { (network, peerId) ->
            val detail =
                remember(uiState.running, network, peerId) {
                    resolvePeerDetail(uiState.running, network, peerId)
                }
            if (detail != null) {
                val peerDiagnostic =
                    if (diagnosticState.targetKey == (network to peerId)) {
                        diagnosticState
                    } else {
                        PeerDiagnosticUiState()
                    }
                PeerDetailDialog(
                    network = detail.network,
                    pair = detail.pair,
                    hostnames = detail.hostnames,
                    diagnosticState = peerDiagnostic,
                    onStartDiagnostics = { onStartDiagnostics(network, peerId) },
                    onStopDiagnostics = onStopDiagnostics,
                    onCopyIp = copyIpToClipboard,
                    onDismiss = {
                        onDismissDiagnostics()
                        selectedPeerKey = null
                    },
                )
            }
        }

        if (showExitNodePicker && uiState.exitNodes.isNotEmpty()) {
            ExitNodePickerSheet(
                exitNodes = uiState.exitNodes,
                onSelect = { networkName, peerIp ->
                    showExitNodePicker = false
                    onSelectExitNode(networkName, peerIp)
                },
                onDismiss = { showExitNodePicker = false },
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
private fun NodeInfoCard(
    running: List<Pair<String, NetworkInstanceRunningInfo>>,
    onCopyIp: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "chevron",
    )
    val single = running.singleOrNull()?.second
    val hostLabel = stringResource(R.string.status_hostname)
    val copyIpLabel = stringResource(R.string.common_copy_ip)

    AppCard {
        Column(Modifier.padding(16.dp).fillMaxWidth()) {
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
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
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
                val ip = single.myNodeInfo?.virtualIpv4?.toIpString()
                if (ip != null) {
                    Row(
                        Modifier
                            .padding(top = 10.dp)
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
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    InfoRow(hostLabel, single.myNodeInfo?.hostname ?: "--", monospace = false)
                    InfoRow(
                        "Peer ID",
                        single.myNodeInfo
                            ?.peerId
                            ?.takeIf { it != 0L }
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
                Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    running.forEach { (name, info) ->
                        val ip = info.myNodeInfo?.virtualIpv4?.toIpString()
                        Row(
                            Modifier
                                .fillMaxWidth()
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
                                name,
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
                                InfoRow(hostLabel, info.myNodeInfo?.hostname ?: "--", monospace = false)
                                InfoRow(
                                    "Peer ID",
                                    info.myNodeInfo
                                        ?.peerId
                                        ?.takeIf { it != 0L }
                                        ?.toString() ?: "--",
                                )
                                NodeDetails(info)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeDetails(info: NetworkInstanceRunningInfo) {
    val natTypeLabel = stringResource(R.string.status_nat_type)
    val publicIpLabel = stringResource(R.string.status_public_ip)
    val versionLabel = stringResource(R.string.status_version)
    val listenersLabel = stringResource(R.string.status_listeners)
    val noListenersLabel = stringResource(R.string.status_no_listeners)
    info.myNodeInfo?.stunInfo?.let { stun ->
        InfoRow(natTypeLabel, stringResource(stun.udpNatType.labelRes), monospace = false)
        stun.publicIps().takeIf { it.isNotEmpty() }?.let { ips ->
            InfoRow(publicIpLabel, ips.joinToString("\n"))
        }
    }
    InfoRow(versionLabel, info.myNodeInfo?.version ?: "--")
    val listeners = remember(info) { info.myNodeInfo?.publicListeners().orEmpty() }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
        Text(
            listenersLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp),
        )
        if (listeners.isEmpty()) {
            Text(
                noListenersLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        } else {
            val labels = remember(listeners) { listenerLabels(listeners) }
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                labels.forEach { label -> ListenerChip(label) }
            }
        }
    }
}

/** 流量卡：极简无网格双线面积图 + 并列两列等宽 tnum 速率统计（无竖线分隔）。 */
@Composable
private fun TrafficCard(
    rxRateHistory: StateFlow<List<Long>>,
    txRateHistory: StateFlow<List<Long>>,
    rxTotal: Long,
    txTotal: Long,
) {
    val rxHistory by rxRateHistory.collectAsStateWithLifecycle()
    val txHistory by txRateHistory.collectAsStateWithLifecycle()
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
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PeerRow(
    peer: PeerRowUiModel,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    LocalPeerRowCompositionObserver.current?.invoke(peer.key)
    val statusColors = LocalStatusColors.current
    val isDirect = peer.isDirect
    val ip = peer.ip ?: "--"
    val proto = peer.protoLabel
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

    val badge = peer.latencyBadge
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

    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClickLabel = viewPeerLabel,
                onLongClickLabel = copyIpLabel,
                onClick = onClick,
                onLongClick = onLongClick,
            ).padding(horizontal = 16.dp, vertical = 14.dp),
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

/**
 * 对等节点详情底部弹窗（ModalBottomSheet）：
 * 纯净 surfaceContainerLowest 背景（浅色 #FFFFFF / 深色 #15171C），
 * 零水平分割线、零内嵌灰色底块，仅依靠字号字重对比、等宽 tnum 对齐与充足留白分层。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeerDetailDialog(
    network: String,
    pair: PeerRoutePair,
    hostnames: Map<Long, String>,
    diagnosticState: PeerDiagnosticUiState,
    onStartDiagnostics: () -> Unit,
    onStopDiagnostics: () -> Unit,
    onCopyIp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    DisposableEffect(network, pair.route.peerId) {
        onDispose {
            onStopDiagnostics()
        }
    }

    val statusColors = LocalStatusColors.current
    val route = pair.route
    val conn = pair.defaultConn
    val stats = conn?.stats
    val hostname = route.hostname.takeIf { it.isNotBlank() } ?: "peer-${route.peerId}"
    val ip = route.ipv4Addr?.toIpString()
    val lossPercent = (conn?.lossRate ?: 0f) * 100f

    val hostLabel = stringResource(R.string.status_hostname)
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

    val heroLatencyMs = stats?.latencyMs?.takeIf { it > 0 } ?: route.pathLatency.takeIf { it > 0 }
    val heroLatencyText = if (heroLatencyMs != null) latencyFmt.format(heroLatencyMs) else "--"
    val heroLatencyColor =
        when {
            heroLatencyMs == null -> MaterialTheme.colorScheme.onSurface
            heroLatencyMs < 80 -> statusColors.success
            heroLatencyMs < 200 -> statusColors.warning
            else -> MaterialTheme.colorScheme.error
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

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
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
                        Row(
                            Modifier
                                .padding(top = 6.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(onClickLabel = copyIpLabel) { onCopyIp(ip) }
                                .padding(vertical = 2.dp),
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

            // 实时延迟诊断（500ms 高频采样 + 折线图 + 最小/平均/最大/抖动/丢包统计）
            PeerDiagnosticsSection(
                diagnosticState = diagnosticState,
                hasDirectConn = conn != null,
                fallbackLossText = heroLossText,
                latencyFmt = latencyFmt,
                onStart = onStartDiagnostics,
                onStop = onStopDiagnostics,
            )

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
                            else -> hostnames[route.nextHopPeerId] ?: nextHopFmt.format(route.nextHopPeerId)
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
                    SheetKeyValueRow("Peer ID", route.peerId.toString())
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

/** 出口节点摘要卡：展示当前激活的出口节点主机名与 IPv4（或「无」），点击打开底部选择器。 */
@Composable
private fun ExitNodeSummaryCard(
    exitNodes: List<NetworkExitNodeUiModel>,
    onClick: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val noneLabel = stringResource(R.string.status_exit_node_none)
    val manualShortLabel = stringResource(R.string.status_exit_node_manual_routes_short)
    val pickLabel = stringResource(R.string.status_a11y_pick_exit_node)
    val single = exitNodes.singleOrNull()

    AppCard {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = pickLabel, onClick = onClick)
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
                        AppIcons.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        stringResource(R.string.status_exit_node),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    AppIcons.ExpandMore,
                    contentDescription = pickLabel,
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
                            }
                        }
                    }
                    if (single.manualRoutesActive) {
                        Spacer(Modifier.width(8.dp))
                        PillBadge(
                            text = manualShortLabel,
                            containerColor = statusColors.warningContainer,
                            labelColor = statusColors.onWarningContainer,
                        )
                    }
                }
            } else {
                Column(
                    Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    exitNodes.forEach { entry ->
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
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 出口节点选择底部弹窗（ModalBottomSheet）：按运行网络分组，优先展示通告默认路由的节点，支持一键切换或清空。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExitNodePickerSheet(
    exitNodes: List<NetworkExitNodeUiModel>,
    onSelect: (networkName: String, peerIp: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val multiNetwork = exitNodes.size > 1
    val noneLabel = stringResource(R.string.status_exit_node_none)
    val noneSubtitle = stringResource(R.string.status_exit_node_none_subtitle)
    val capableBadge = stringResource(R.string.status_exit_node_capable_badge)
    val manualNotice = stringResource(R.string.status_exit_node_manual_routes_notice)
    val emptyPeersHint = stringResource(R.string.status_exit_node_empty_peers)
    val latencyFmt = stringResource(R.string.status_peer_latency)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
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
                    modifier = Modifier.size(36.dp),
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

            exitNodes.forEachIndexed { groupIndex, group ->
                if (groupIndex > 0) {
                    Spacer(Modifier.height(20.dp))
                }
                if (multiNetwork) {
                    SheetSectionTitle(group.network)
                }

                if (group.manualRoutesActive) {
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

                val enabled = !group.manualRoutesActive
                val isNoneSelected = group.configuredExitNodes.isEmpty()

                ExitNodeOptionRow(
                    title = noneLabel,
                    subtitle = noneSubtitle,
                    selected = isNoneSelected,
                    enabled = enabled,
                    monospaceSubtitle = false,
                    onClick = { onSelect(group.network, null) },
                )

                if (group.candidates.isEmpty()) {
                    Text(
                        emptyPeersHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                    )
                } else {
                    group.candidates.forEach { candidate ->
                        val latencyText =
                            candidate.latencyBadge
                                .takeIf { !it.connecting }
                                ?.latencyMs
                                ?.let { latencyFmt.format(it) }
                        ExitNodeOptionRow(
                            title = candidate.hostname,
                            subtitle = candidate.ip,
                            selected = candidate.isSelected,
                            enabled = enabled,
                            monospaceSubtitle = true,
                            badgeText = if (candidate.isExitCapable) capableBadge else null,
                            dotColor = if (candidate.isDirect) statusColors.success else statusColors.warning,
                            trailingMeta = latencyText,
                            onClick = { onSelect(group.network, candidate.ip) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ExitNodeOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    monospaceSubtitle: Boolean,
    badgeText: String? = null,
    dotColor: Color? = null,
    trailingMeta: String? = null,
    onClick: () -> Unit,
) {
    val rowBg =
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        } else {
            Color.Transparent
        }
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = rowBg,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .alpha(if (enabled) 1f else 0.45f),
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (trailingMeta != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    trailingMeta,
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

/** 节点详情页实时延迟诊断区块：500ms 采样开关、折线图、最小/平均/最大/抖动与中转回退提示。 */
@Composable
private fun PeerDiagnosticsSection(
    diagnosticState: PeerDiagnosticUiState,
    hasDirectConn: Boolean,
    fallbackLossText: String,
    latencyFmt: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val latestMs = diagnosticState.latestLatencyMs
    val sparklineColor =
        when {
            latestMs == null -> MaterialTheme.colorScheme.primary
            latestMs < 80L -> statusColors.success
            latestMs < 200L -> statusColors.warning
            else -> MaterialTheme.colorScheme.error
        }
    val usesPathLatency = diagnosticState.usesPathLatency || !hasDirectConn
    val showRelayNote = !hasDirectConn || diagnosticState.isRelayed
    val showBody = diagnosticState.isRunning || diagnosticState.latencySamples.isNotEmpty()
    val lossText =
        diagnosticState.currentLossPercent?.let { pct ->
            if (pct > 0.05f) "%.1f%%".format(pct) else "0%"
        } ?: fallbackLossText

    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.status_diag_title),
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.2.sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (diagnosticState.isRunning) {
                    Text(
                        text = stringResource(R.string.status_diag_running, diagnosticState.remainingSeconds),
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                } else if (usesPathLatency && showBody) {
                    Text(
                        text = stringResource(R.string.status_path_latency),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            FilledTonalButton(
                onClick = if (diagnosticState.isRunning) onStop else onStart,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text =
                        if (diagnosticState.isRunning) {
                            stringResource(R.string.status_diag_stop)
                        } else {
                            stringResource(R.string.status_diag_start)
                        },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }

        if (showBody) {
            Spacer(Modifier.height(12.dp))
            if (showRelayNote) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.status_diag_relay_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            if (diagnosticState.latencySamples.isEmpty()) {
                Text(
                    text = stringResource(R.string.status_diag_waiting),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                if (usesPathLatency && diagnosticState.isRunning) {
                    Text(
                        text = stringResource(R.string.status_path_latency),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                LatencySparkline(
                    samples = diagnosticState.latencySamples,
                    lineColor = sparklineColor,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticStatColumn(
                        label = stringResource(R.string.status_diag_min),
                        value = diagnosticState.minLatencyMs?.let { latencyFmt.format(it) } ?: "--",
                        modifier = Modifier.weight(1f),
                    )
                    DiagnosticStatColumn(
                        label = stringResource(R.string.status_diag_avg),
                        value = diagnosticState.avgLatencyMs?.let { latencyFmt.format(it) } ?: "--",
                        modifier = Modifier.weight(1f),
                    )
                    DiagnosticStatColumn(
                        label = stringResource(R.string.status_diag_max),
                        value = diagnosticState.maxLatencyMs?.let { latencyFmt.format(it) } ?: "--",
                        modifier = Modifier.weight(1f),
                    )
                    DiagnosticStatColumn(
                        label = stringResource(R.string.status_diag_jitter),
                        value = diagnosticState.jitterMs?.let { latencyFmt.format(it) } ?: "--",
                        modifier = Modifier.weight(1f),
                    )
                    DiagnosticStatColumn(
                        label = stringResource(R.string.status_loss_rate),
                        value = lossText,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticStatColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            text = value,
            style =
                MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
