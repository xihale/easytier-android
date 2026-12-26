package com.easytier.android.ui.screens.networks

import androidx.compose.runtime.Immutable
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork

/**
 * 首页网络列表加载状态：在 DataStore 首次发射前保持 [Loading]，避免冷启动闪现空态。
 */
@Immutable
sealed interface NetworksListState {
    data object Loading : NetworksListState

    data class Loaded(
        val networks: List<SavedNetwork>,
    ) : NetworksListState
}

/**
 * 首页服务 Hero 卡片的聚合快照。
 * 在后台线程（Dispatchers.Default）投影，避免主线程组合期间遍历全量 peer/conn。
 */
@Immutable
data class NetworksHeroSummary(
    val activeCount: Int = 0,
    val enabledCount: Int = 0,
    val totalCount: Int = 0,
    val runningCount: Int = 0,
    val singleRunningIp: String? = null,
    val nodeCount: Int = 0,
    val rxTotal: Long = 0L,
    val txTotal: Long = 0L,
    val requiresNetwork: Boolean = false,
)

/**
 * 单行网络展示所需的精简状态。
 * 刻意剥离字节计数与延迟等高频易变字段，使 2 秒前景轮询在稳态下不触发行级重组。
 */
@Immutable
sealed interface NetworkRowStatus {
    data object Stopped : NetworkRowStatus

    data object Starting : NetworkRowStatus

    data object Connecting : NetworkRowStatus

    data class Running(
        val virtualIp: String?,
    ) : NetworkRowStatus

    data class Error(
        val message: String,
    ) : NetworkRowStatus
}

/**
 * 单次遍历计算 Hero 汇总指标，保留本机节点 `seen.size + 1` 去重口径。
 */
fun computeNetworksHeroSummary(
    networks: List<SavedNetwork>,
    states: Map<String, InstanceState>,
): NetworksHeroSummary {
    val activeCount =
        states.values.count {
            it is InstanceState.Running || it is InstanceState.Starting
        }
    var enabledCount = 0
    var runningCount = 0
    var singleRunningIp: String? = null
    var rxTotal = 0L
    var txTotal = 0L
    var requiresNetwork = false
    var seenPeerIds: HashSet<Long>? = null

    for (network in networks) {
        if (network.enabled) {
            enabledCount++
            if (network.config.networkingMethod != NetworkingMethod.Standalone) {
                requiresNetwork = true
            }
        }
        val running = states[network.id] as? InstanceState.Running ?: continue
        val info = running.info
        runningCount++
        singleRunningIp =
            if (runningCount == 1) {
                info.myNodeInfo?.virtualIpv4?.toIpString()
            } else {
                null
            }
        val peers = info.peers
        if (peers.isNotEmpty()) {
            val seen = seenPeerIds ?: HashSet<Long>().also { seenPeerIds = it }
            for (peer in peers) {
                seen.add(peer.peerId)
                for (conn in peer.conns) {
                    val stats = conn.stats ?: continue
                    rxTotal += stats.rxBytesLong
                    txTotal += stats.txBytesLong
                }
            }
        }
    }

    val nodeCount =
        if (runningCount == 0) {
            0
        } else {
            (seenPeerIds?.size ?: 0) + 1 // 含本机节点，对齐官方客户端口径
        }

    return NetworksHeroSummary(
        activeCount = activeCount,
        enabledCount = enabledCount,
        totalCount = networks.size,
        runningCount = runningCount,
        singleRunningIp = singleRunningIp,
        nodeCount = nodeCount,
        rxTotal = rxTotal,
        txTotal = txTotal,
        requiresNetwork = requiresNetwork,
    )
}

/**
 * 将引擎实例状态投影为行级精简状态。
 * Standalone 模式无远端节点属正常，不进入 Connecting 状态。
 */
fun projectNetworkRowStatus(
    state: InstanceState?,
    networkingMethod: NetworkingMethod,
): NetworkRowStatus =
    when (state) {
        null, InstanceState.Stopped -> {
            NetworkRowStatus.Stopped
        }

        InstanceState.Starting -> {
            NetworkRowStatus.Starting
        }

        is InstanceState.Error -> {
            NetworkRowStatus.Error(state.message)
        }

        is InstanceState.Running -> {
            val info = state.info
            val isConnecting =
                networkingMethod != NetworkingMethod.Standalone &&
                    info.peers.isEmpty() &&
                    info.routes.isEmpty() &&
                    info.myNodeInfo?.virtualIpv4 == null
            if (isConnecting) {
                NetworkRowStatus.Connecting
            } else {
                NetworkRowStatus.Running(
                    virtualIp = info.myNodeInfo?.virtualIpv4?.toIpString(),
                )
            }
        }
    }

/** 按 `network.id` 投影所有已保存网络的行级状态，避免同名或不同组网方式相互覆盖。 */
fun projectNetworkRowStatuses(
    networks: List<SavedNetwork>,
    states: Map<String, InstanceState>,
): Map<String, NetworkRowStatus> {
    if (networks.isEmpty()) return emptyMap()
    val result = HashMap<String, NetworkRowStatus>(networks.size)
    for (network in networks) {
        result[network.id] =
            projectNetworkRowStatus(
                state = states[network.id],
                networkingMethod = network.config.networkingMethod,
            )
    }
    return result
}
