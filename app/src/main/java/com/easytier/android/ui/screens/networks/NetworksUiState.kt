package com.easytier.android.ui.screens.networks

import androidx.compose.runtime.Immutable
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.vpn.TunRoutePlanner
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.ui.screens.status.ExitNodeEffectiveStatus
import java.util.Locale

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
 * 首页运行中网络的活跃出口节点横幅快照。
 * 刻意排除流量计数与延迟字段，使 2 秒前景轮询在稳态下不触发横幅重组。
 */
@Immutable
data class ActiveExitNodeBanner(
    val savedNetworkId: String?,
    val networkName: String,
    val peerHostname: String?,
    val peerIp: String,
    val status: ExitNodeEffectiveStatus,
    val showNetworkName: Boolean = false,
    val isHostingExitNode: Boolean = false,
)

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

/**
 * 投影当前运行中且启用了远端出口节点或本机作为出口节点托管的网络横幅列表：
 * - 仅包含运行中的网络；
 * - 远端出口节点跳过手动路由覆盖（manualRoutesActive）与未配置 exitNodes 的网络；
 * - 本机托管（enableExitNode == true）不受 manualRoutesActive 影响，始终投影；
 * - 不读取连接流量与延迟字段，确保前景轮询稳态下结构相等。
 */
fun projectActiveExitNodeBanners(
    networks: List<SavedNetwork>,
    states: Map<String, InstanceState>,
): List<ActiveExitNodeBanner> {
    if (networks.isEmpty() || states.isEmpty()) return emptyList()
    val runningCount = networks.count { states[it.id] is InstanceState.Running }
    val showNetworkName = runningCount > 1
    val result = ArrayList<ActiveExitNodeBanner>()
    for (network in networks) {
        val running = states[network.id] as? InstanceState.Running ?: continue
        val config = network.config
        val isHosting = config.enableExitNode == true
        val manualRoutesActive = config.enableManualRoutes == true && !config.routes.isNullOrEmpty()
        val configuredExitNodes =
            if (manualRoutesActive) {
                emptyList()
            } else {
                config.exitNodes
                    .orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }

        if (configuredExitNodes.isNotEmpty()) {
            val exitNodeIndex = TunRoutePlanner.ExitNodeIndex.from(configuredExitNodes)
            var matchedHostname: String? = null
            var matchedIp: String? = null
            var isExitCapable = false
            for (route in running.info.routes) {
                val peerIpv4Addr = route.ipv4Addr?.address?.addr ?: continue
                if ((peerIpv4Addr and 0xFFFFFFFFL) == 0L) continue
                if (!TunRoutePlanner.matchesExitNode(route, exitNodeIndex)) continue
                val peerIp = route.ipv4Addr.toIpString() ?: continue
                val routeExitCapable =
                    route.proxyCidrs.any { proxy ->
                        val parsed = TunRoutePlanner.parseTargetCidr(proxy)
                        parsed != null && TunRoutePlanner.isDefaultRouteCidr(parsed)
                    }
                if (matchedIp == null || (routeExitCapable && !isExitCapable)) {
                    matchedHostname = route.hostname.takeIf { it.isNotBlank() } ?: "peer-${route.peerId}"
                    matchedIp = peerIp
                    isExitCapable = routeExitCapable
                    if (isExitCapable) break
                }
            }
            val status =
                when {
                    matchedIp == null -> ExitNodeEffectiveStatus.OFFLINE
                    isExitCapable -> ExitNodeEffectiveStatus.ACTIVE
                    else -> ExitNodeEffectiveStatus.WAITING_ADVERTISE
                }
            result.add(
                ActiveExitNodeBanner(
                    savedNetworkId = network.id,
                    networkName = config.networkName,
                    peerHostname = matchedHostname,
                    peerIp = matchedIp ?: configuredExitNodes.first(),
                    status = status,
                    showNetworkName = showNetworkName,
                    isHostingExitNode = false,
                ),
            )
        }

        if (isHosting) {
            result.add(
                ActiveExitNodeBanner(
                    savedNetworkId = network.id,
                    networkName = config.networkName,
                    peerHostname = null,
                    peerIp = "",
                    status = ExitNodeEffectiveStatus.NONE,
                    showNetworkName = showNetworkName,
                    isHostingExitNode = true,
                ),
            )
        }
    }
    return result
}

/**
 * 大小写不敏感匹配网络名称、主机名、静态/运行中虚拟 IPv4、公共服务器地址或对等节点 URL。
 */
fun SavedNetwork.matchesSearchQuery(
    query: String,
    rowStatus: NetworkRowStatus? = null,
): Boolean {
    val normalized = query.trim()
    if (normalized.isEmpty()) return true
    if (config.networkName.contains(normalized, ignoreCase = true)) return true
    if (config.hostname?.contains(normalized, ignoreCase = true) == true) return true
    if (config.virtualIpv4?.contains(normalized, ignoreCase = true) == true) return true
    if ((rowStatus as? NetworkRowStatus.Running)?.virtualIp?.contains(normalized, ignoreCase = true) == true) {
        return true
    }
    if (config.publicServerUrl?.contains(normalized, ignoreCase = true) == true) return true
    if (config.peerUrls.any { it.contains(normalized, ignoreCase = true) }) return true
    return false
}

private fun activeFirstSortTier(
    network: SavedNetwork,
    status: NetworkRowStatus?,
): Int =
    when {
        status is NetworkRowStatus.Running -> 0
        status === NetworkRowStatus.Starting || status === NetworkRowStatus.Connecting -> 1
        network.enabled -> 2
        else -> 3
    }

/**
 * 构建确定性排序比较器：置顶网络在所有模式下始终排在未置顶网络之前；
 * 组内按 [sortMode] 排序，主排序键相同时回退到 `createdAt` 升序、再回退到 `id` 升序。
 */
fun networkSortComparator(
    sortMode: NetworkSortMode,
    rowStatuses: Map<String, NetworkRowStatus>,
): Comparator<SavedNetwork> {
    val pinComparator = compareByDescending<SavedNetwork> { it.isPinned }
    val modeComparator =
        when (sortMode) {
            NetworkSortMode.Created -> {
                compareBy<SavedNetwork>({ it.createdAt }, { it.id })
            }

            NetworkSortMode.Name -> {
                compareBy<SavedNetwork>(
                    {
                        it.config.networkName
                            .trim()
                            .lowercase(Locale.ROOT)
                    },
                    { it.createdAt },
                    { it.id },
                )
            }

            NetworkSortMode.ActiveFirst -> {
                compareBy<SavedNetwork>(
                    { activeFirstSortTier(it, rowStatuses[it.id]) },
                    { it.createdAt },
                    { it.id },
                )
            }

            NetworkSortMode.RecentlyUsed -> {
                compareByDescending<SavedNetwork> { it.lastUsedAt }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            }

            NetworkSortMode.Custom -> {
                compareBy<SavedNetwork>(
                    { it.sortOrder },
                    { it.createdAt },
                    { it.id },
                )
            }
        }
    return pinComparator.then(modeComparator)
}

/**
 * 判断 [fromIndex] 与 [toIndex] 处的网络是否允许在自定义排序中交换位置：
 * 仅允许在同一置顶分组内（同为置顶或同为未置顶）移动，避免拖动静默改变置顶状态。
 */
fun canSwapNetworkOrder(
    networks: List<SavedNetwork>,
    fromIndex: Int,
    toIndex: Int,
): Boolean =
    fromIndex in networks.indices &&
        toIndex in networks.indices &&
        fromIndex != toIndex &&
        networks[fromIndex].isPinned == networks[toIndex].isPinned

/**
 * 在同一置顶分组内将指定 [networkId] 上移（`direction = -1`）或下移（`direction = 1`）一位；
 * 若已处于分组边界则返回 `null`。
 */
fun moveNetworkInGroup(
    networks: List<SavedNetwork>,
    networkId: String,
    direction: Int,
): List<SavedNetwork>? {
    if (direction != -1 && direction != 1) return null
    val fromIndex = networks.indexOfFirst { it.id == networkId }
    if (fromIndex == -1) return null
    val toIndex = fromIndex + direction
    if (!canSwapNetworkOrder(networks, fromIndex, toIndex)) return null
    val updated = networks.toMutableList()
    val item = updated[fromIndex]
    updated[fromIndex] = updated[toIndex]
    updated[toIndex] = item
    return updated
}

/**
 * 为重排后的列表分配连续的 `sortOrder`（0, 1, 2, ...），仅返回 `sortOrder` 实际发生变化的条目以便原子批量保存。
 */
fun buildReorderedNetworks(orderedNetworks: List<SavedNetwork>): List<SavedNetwork> =
    orderedNetworks.mapIndexedNotNull { index, network ->
        if (network.sortOrder == index) null else network.copy(sortOrder = index)
    }

/**
 * 组合搜索过滤与持久化排序，供 ViewModel 在 `Dispatchers.Default` 上计算展示列表。
 */
fun filterAndSortNetworks(
    networks: List<SavedNetwork>,
    query: String,
    sortMode: NetworkSortMode,
    rowStatuses: Map<String, NetworkRowStatus>,
): List<SavedNetwork> {
    val trimmed = query.trim()
    val filtered =
        if (trimmed.isEmpty()) {
            networks
        } else {
            networks.filter { network -> network.matchesSearchQuery(trimmed, rowStatuses[network.id]) }
        }
    if (filtered.size <= 1) return filtered
    return filtered.sortedWith(networkSortComparator(sortMode, rowStatuses))
}

/**
 * 仅保留当前可见列表 [displayedNetworks] 中仍存在的选中项，避免隐藏或过滤掉的网络滞留在多选集合中。
 */
fun pruneSelectedIds(
    selectedIds: Set<String>,
    displayedNetworks: List<SavedNetwork>,
): Set<String> {
    if (selectedIds.isEmpty()) return emptySet()
    if (displayedNetworks.isEmpty()) return emptySet()
    val visibleIds = displayedNetworks.mapTo(HashSet(displayedNetworks.size)) { it.id }
    val pruned = selectedIds.filterTo(LinkedHashSet()) { it in visibleIds }
    return if (pruned.size == selectedIds.size) selectedIds else pruned
}

/**
 * 按当前可见列表 [displayedNetworks] 的顺序提取已选网络，确保批量复制/导出/删除仅作用于可见项。
 */
fun selectedDisplayedNetworks(
    displayedNetworks: List<SavedNetwork>,
    selectedIds: Set<String>,
): List<SavedNetwork> {
    if (selectedIds.isEmpty() || displayedNetworks.isEmpty()) return emptyList()
    return displayedNetworks.filter { it.id in selectedIds }
}

/**
 * 判断当前可见列表 [displayedNetworks] 是否已全部选中。
 */
fun isAllDisplayedSelected(
    displayedNetworks: List<SavedNetwork>,
    selectedIds: Set<String>,
): Boolean = displayedNetworks.isNotEmpty() && displayedNetworks.all { it.id in selectedIds }
