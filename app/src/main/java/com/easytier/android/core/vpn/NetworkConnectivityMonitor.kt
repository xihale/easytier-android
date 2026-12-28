package com.easytier.android.core.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * 物理底层网络感知与低功耗 Wi-Fi 组播锁调度器。
 *
 * 解决长时间后台运行的两大痛点：
 * 1. **链路切换感知**：通过 [ConnectivityManager.registerDefaultNetworkCallback] 仅监听当前默认网络，
 *    过滤掉缺少 `NET_CAPABILITY_NOT_VPN` 或带有 `TRANSPORT_VPN` 的回调，并对 [LinkProperties] 仅比对
 *    路由显著指纹（接口名、IPv4 地址、全局单播 IPv6 `/64` 前缀、默认路由网关），忽略后台蜂窝波动与
 *    临时 IPv6 隐私地址轮换，仅在真实物理切网或子网变化时唤醒引擎快速收敛窗口刷新 NAT/路由/DHCP。
 * 2. **省电组播脉冲窗口**：过去常驻持有 [WifiManager.MulticastLock] 会迫使 Wi-Fi 芯片禁用
 *    802.11 DTIM 硬件组播过滤，息屏后被局域网 ARP/mDNS/广播风暴频繁唤醒 AP。
 *    现改为仅在存在物理 Wi-Fi 且处于「启动 / 切网 / 回到前台」脉冲窗口（15s）内持锁，
 *    完成局域网 UDP 发现与 UPnP 映射后自动释放，恢复芯片级深度休眠。
 */
internal interface ConnectivityMonitorPort {
    val hasPhysicalNetwork: StateFlow<Boolean>
    val isMonitoring: Boolean get() = false

    fun querySnapshot(): NetworkConnectivityMonitor.ConnectivitySnapshot

    fun start()

    fun stop()

    fun triggerDiscoveryBurst()

    fun cancelDiscoveryBurst()

    fun putActiveNetworkForTest(
        key: Any,
        isWifi: Boolean,
        isValidated: Boolean = true,
    ) = Unit
}

internal class NetworkConnectivityMonitor internal constructor(
    private val scope: CoroutineScope,
    private val onPhysicalNetworkChanged: () -> Unit,
    private val bridge: SystemBridge,
) : ConnectivityMonitorPort {
    constructor(
        context: Context,
        scope: CoroutineScope,
        onPhysicalNetworkChanged: () -> Unit,
    ) : this(
        scope = scope,
        onPhysicalNetworkChanged = onPhysicalNetworkChanged,
        bridge = AndroidSystemBridge(context.applicationContext),
    )

    internal interface MulticastLockHandle {
        val isHeld: Boolean

        fun acquire()

        fun release()
    }

    internal interface SystemBridge {
        fun querySystemConnectivity(): ConnectivitySnapshot

        fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback)

        fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback)

        fun registerPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback): Boolean = false

        fun unregisterPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback) = Unit

        fun isScreenInteractive(): Boolean

        fun createMulticastLock(): MulticastLockHandle?
    }

    internal class AndroidSystemBridge(
        appContext: Context,
    ) : SystemBridge {
        private val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        private val wifiManager =
            appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        private val powerManager =
            appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

        override fun querySystemConnectivity(): ConnectivitySnapshot {
            val cm =
                connectivityManager ?: return ConnectivitySnapshot(
                    hasPhysicalNetwork = true,
                    hasValidatedInternet = true,
                )
            return runCatching {
                val active =
                    cm.activeNetwork ?: return ConnectivitySnapshot(
                        hasPhysicalNetwork = false,
                        hasValidatedInternet = false,
                    )
                val caps =
                    cm.getNetworkCapabilities(active) ?: return ConnectivitySnapshot(
                        hasPhysicalNetwork = false,
                        hasValidatedInternet = false,
                    )
                if (isPhysicalDefaultCapabilities(caps)) {
                    val isPhysical = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val hasValidated =
                        isPhysical &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    return@runCatching ConnectivitySnapshot(
                        hasPhysicalNetwork = isPhysical,
                        hasValidatedInternet = hasValidated,
                    )
                }
                // 默认网络被其他 VPN（如 FlClash）代理时，activeNetwork 指向 VPN TUN，
                // 需回退检查 allNetworks 中是否存在底层物理 INTERNET 网络，避免误报无网络。
                var hasPhysical = false
                var hasValidated = false
                @Suppress("DEPRECATION")
                for (network in cm.allNetworks) {
                    if (network == active) continue
                    val netCaps = cm.getNetworkCapabilities(network) ?: continue
                    if (!isPhysicalDefaultCapabilities(netCaps)) continue
                    if (!netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                    hasPhysical = true
                    if (netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        hasValidated = true
                        break
                    }
                }
                ConnectivitySnapshot(
                    hasPhysicalNetwork = hasPhysical,
                    hasValidatedInternet = hasValidated,
                )
            }.getOrElse {
                ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = true)
            }
        }

        override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            val cm = connectivityManager ?: return
            runCatching { cm.registerDefaultNetworkCallback(callback) }
                .onFailure { Log.w(TAG, "注册默认网络监听失败: ${it.message}") }
        }

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            runIgnoringExceptions { connectivityManager?.unregisterNetworkCallback(callback) }
        }

        override fun registerPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback): Boolean {
            val cm = connectivityManager ?: return false
            val request =
                NetworkRequest
                    .Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
            return runCatching {
                cm.registerNetworkCallback(request, callback)
                true
            }.onFailure { Log.w(TAG, "注册底层物理网络回退监听失败: ${it.message}") }
                .getOrDefault(false)
        }

        override fun unregisterPhysicalFallbackCallback(callback: ConnectivityManager.NetworkCallback) {
            runIgnoringExceptions { connectivityManager?.unregisterNetworkCallback(callback) }
        }

        override fun isScreenInteractive(): Boolean = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)

        override fun createMulticastLock(): MulticastLockHandle? {
            val wifi = wifiManager ?: return null
            return runCatching {
                val lock =
                    wifi.createMulticastLock("easytier_discovery").apply {
                        setReferenceCounted(false)
                    }
                object : MulticastLockHandle {
                    override val isHeld: Boolean get() = lock.isHeld

                    override fun acquire() = lock.acquire()

                    override fun release() = lock.release()
                }
            }.onFailure { Log.w(TAG, "创建 multicast lock 失败: ${it.message}") }.getOrNull()
        }
    }

    internal data class ConnectivitySnapshot(
        val hasPhysicalNetwork: Boolean,
        val hasValidatedInternet: Boolean,
    )

    internal data class RouteFingerprint(
        val interfaceName: String,
        val ipv4Addresses: Set<String>,
        val ipv6GlobalPrefixes: Set<Long>,
        val defaultGateways: Set<String>,
    )

    private data class ActiveDefaultNetwork(
        val key: Any,
        val isWifi: Boolean = false,
        val isValidated: Boolean = false,
        val routeFingerprint: RouteFingerprint? = null,
    )

    private var activeDefaultNetwork: ActiveDefaultNetwork? = null
    private var hasObservedDefaultNetworkState = false
    private var vpnFallbackActive = false
    private var physicalFallbackRegistered = false
    private var hasObservedPhysicalFallbackCallback = false
    private var vpnFallbackGeneration = 0L
    private var vpnFallbackSeedJob: Job? = null
    private val physicalFallbackNetworks = mutableMapOf<Any, Boolean>()
    private var vpnFallbackSnapshot: ConnectivitySnapshot? = null
    private val _hasPhysicalNetwork = MutableStateFlow(true)
    override val hasPhysicalNetwork: StateFlow<Boolean> = _hasPhysicalNetwork.asStateFlow()

    @Volatile
    private var monitoring = false

    override val isMonitoring: Boolean
        get() = monitoring

    private var debounceJob: Job? = null
    private var multicastBurstJob: Job? = null
    private var multicastBurstActive = false
    private var multicastBurstGeneration = 0L
    private var multicastLock: MulticastLockHandle? = null
    internal val lockGuard = Any()
    private val multicastIpcGuard = Any()

    init {
        scope.launch {
            if (!monitoring) {
                val hasPhysical = querySystemConnectivity().hasPhysicalNetwork
                if (!monitoring) {
                    _hasPhysicalNetwork.value = hasPhysical
                }
            }
        }
    }

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // 等待 onCapabilitiesChanged 确认该默认网络具备 NOT_VPN 且非 TRANSPORT_VPN 后再激活，
                // 避免 VPN 默认网络在能力未知阶段误触发物理网络状态或组播锁。
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                val isPhysical = isPhysicalDefaultCapabilities(networkCapabilities)
                val isWifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val isValidated =
                    isPhysical &&
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                handleCapabilitiesChanged(
                    key = network,
                    isWifi = isWifi,
                    isValidated = isValidated,
                    isPhysical = isPhysical,
                )
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                val fingerprint = computeRouteFingerprint(linkProperties)
                var notifyWithWifi: Boolean? = null

                synchronized(lockGuard) {
                    if (!monitoring) return
                    val prev = activeDefaultNetwork ?: return
                    if (prev.key != network) return
                    val prevFingerprint = prev.routeFingerprint
                    if (prevFingerprint == null) {
                        activeDefaultNetwork = prev.copy(routeFingerprint = fingerprint)
                    } else if (prevFingerprint != fingerprint) {
                        activeDefaultNetwork = prev.copy(routeFingerprint = fingerprint)
                        notifyWithWifi = prev.isWifi
                    }
                }

                notifyWithWifi?.let { isWifi ->
                    scheduleNotify(triggerMulticastBurst = isWifi)
                }
            }

            override fun onLost(network: Network) {
                onNetworkLost(network)
            }
        }

    private val physicalFallbackCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                val isPhysicalInternet =
                    isPhysicalDefaultCapabilities(networkCapabilities) &&
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val isValidated =
                    isPhysicalInternet &&
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                handlePhysicalFallbackCapabilitiesChanged(
                    key = network,
                    isPhysicalInternet = isPhysicalInternet,
                    isValidated = isValidated,
                )
            }

            override fun onLost(network: Network) {
                handlePhysicalFallbackLost(network)
            }
        }

    internal fun handlePhysicalFallbackCapabilitiesChanged(
        key: Any,
        isPhysicalInternet: Boolean,
        isValidated: Boolean,
    ) {
        val hasPhysicalNow =
            synchronized(lockGuard) {
                if (!monitoring || !vpnFallbackActive) return
                hasObservedPhysicalFallbackCallback = true
                if (isPhysicalInternet) {
                    physicalFallbackNetworks[key] = isValidated
                } else {
                    physicalFallbackNetworks.remove(key)
                }
                val snapshot = buildPhysicalFallbackSnapshotLocked()
                vpnFallbackSnapshot = snapshot
                snapshot.hasPhysicalNetwork
            }
        _hasPhysicalNetwork.value = hasPhysicalNow
    }

    internal fun handlePhysicalFallbackLost(key: Any) {
        val hasPhysicalNow =
            synchronized(lockGuard) {
                if (!monitoring || !vpnFallbackActive) return
                hasObservedPhysicalFallbackCallback = true
                physicalFallbackNetworks.remove(key)
                val snapshot = buildPhysicalFallbackSnapshotLocked()
                vpnFallbackSnapshot = snapshot
                snapshot.hasPhysicalNetwork
            }
        _hasPhysicalNetwork.value = hasPhysicalNow
    }

    internal fun onNetworkLost(network: Any) {
        val wasActiveDefault =
            synchronized(lockGuard) {
                if (!monitoring) return
                val prev = activeDefaultNetwork
                if (prev?.key == network) {
                    activeDefaultNetwork = null
                    hasObservedDefaultNetworkState = true
                    debounceJob?.cancel()
                    debounceJob = null
                    true
                } else {
                    false
                }
            }
        if (!wasActiveDefault) return
        _hasPhysicalNetwork.value = false
        cancelDiscoveryBurst()
    }

    internal fun handleCapabilitiesChanged(
        key: Any,
        isWifi: Boolean,
        isValidated: Boolean,
        isPhysical: Boolean = true,
    ) {
        var shouldNotify = false
        var triggerMulticastBurst = false
        var shouldReleaseMulticast = false
        var fallbackGenerationToEnter: Long? = null
        var shouldUnregisterPhysicalFallback = false
        var hasPhysicalNow: Boolean? = null

        synchronized(lockGuard) {
            if (!monitoring) return
            val prev = activeDefaultNetwork
            if (!isPhysical) {
                if (prev == null) {
                    // 默认网络为 VPN 时，底层物理网络可能仍然在线（如 FlClash 等并行 VPN 场景），
                    // 保持未观测到物理默认网络状态，并按需注册底层物理网络回退监听与一次性异步种子查询。
                    hasObservedDefaultNetworkState = false
                    if (!vpnFallbackActive) {
                        fallbackGenerationToEnter = beginVpnFallbackLocked()
                    }
                } else if (prev.key == key) {
                    activeDefaultNetwork = null
                    hasObservedDefaultNetworkState = false
                    debounceJob?.cancel()
                    debounceJob = null
                    shouldReleaseMulticast = true
                    if (!vpnFallbackActive) {
                        fallbackGenerationToEnter = beginVpnFallbackLocked()
                    }
                }
            } else {
                hasObservedDefaultNetworkState = true
                shouldUnregisterPhysicalFallback = clearVpnFallbackLocked()
                if (prev == null || prev.key != key) {
                    activeDefaultNetwork =
                        ActiveDefaultNetwork(
                            key = key,
                            isWifi = isWifi,
                            isValidated = isValidated,
                            routeFingerprint = null,
                        )
                    hasPhysicalNow = true
                    shouldNotify = true
                    triggerMulticastBurst = isWifi
                    shouldReleaseMulticast = !isWifi
                } else if (prev.isWifi != isWifi || prev.isValidated != isValidated) {
                    activeDefaultNetwork =
                        prev.copy(
                            isWifi = isWifi,
                            isValidated = isValidated,
                        )
                    hasPhysicalNow = true
                    val wifiChanged = prev.isWifi != isWifi
                    val becameValidated = !prev.isValidated && isValidated
                    shouldNotify = wifiChanged || becameValidated
                    if (prev.isValidated && !isValidated && !wifiChanged) {
                        debounceJob?.cancel()
                        debounceJob = null
                    }
                    triggerMulticastBurst = isWifi && (wifiChanged || becameValidated)
                    shouldReleaseMulticast = wifiChanged && !isWifi
                }
            }
        }

        hasPhysicalNow?.let { _hasPhysicalNetwork.value = it }
        if (shouldUnregisterPhysicalFallback) {
            bridge.unregisterPhysicalFallbackCallback(physicalFallbackCallback)
        }
        fallbackGenerationToEnter?.let { generation ->
            enterVpnFallback(generation)
        }
        if (shouldReleaseMulticast) {
            cancelDiscoveryBurst()
        }
        if (shouldNotify) {
            scheduleNotify(triggerMulticastBurst = triggerMulticastBurst)
        }
    }

    override fun putActiveNetworkForTest(
        key: Any,
        isWifi: Boolean,
        isValidated: Boolean,
    ) {
        val shouldUnregisterPhysicalFallback =
            synchronized(lockGuard) {
                activeDefaultNetwork =
                    ActiveDefaultNetwork(
                        key = key,
                        isWifi = isWifi,
                        isValidated = isValidated,
                        routeFingerprint = null,
                    )
                hasObservedDefaultNetworkState = true
                clearVpnFallbackLocked()
            }
        if (shouldUnregisterPhysicalFallback) {
            bridge.unregisterPhysicalFallbackCallback(physicalFallbackCallback)
        }
        syncPhysicalNetworkFlag()
    }

    /** 查询当前物理网络与互联网连通性快照（即使未开启监听也可调用）。 */
    override fun querySnapshot(): ConnectivitySnapshot {
        val tracked =
            synchronized(lockGuard) {
                if (!monitoring) {
                    null
                } else if (vpnFallbackActive) {
                    if (hasObservedPhysicalFallbackCallback) {
                        buildPhysicalFallbackSnapshotLocked()
                    } else {
                        vpnFallbackSnapshot
                    }
                } else if (!hasObservedDefaultNetworkState) {
                    null
                } else {
                    val active = activeDefaultNetwork
                    if (active != null) {
                        ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = active.isValidated,
                        )
                    } else {
                        ConnectivitySnapshot(
                            hasPhysicalNetwork = false,
                            hasValidatedInternet = false,
                        )
                    }
                }
            }
        if (tracked != null) return tracked
        val snapshot = querySystemConnectivity()
        var hasPhysicalNow: Boolean? = null
        synchronized(lockGuard) {
            if (monitoring &&
                vpnFallbackActive &&
                activeDefaultNetwork == null &&
                !hasObservedPhysicalFallbackCallback &&
                vpnFallbackSnapshot == null
            ) {
                vpnFallbackSnapshot = snapshot
                hasPhysicalNow = snapshot.hasPhysicalNetwork
            }
        }
        hasPhysicalNow?.let { _hasPhysicalNetwork.value = it }
        return snapshot
    }

    /** 开启物理网络监听并触发首轮局域网发现窗口（幂等）。 */
    override fun start() {
        val shouldRegister =
            synchronized(lockGuard) {
                if (monitoring) {
                    false
                } else {
                    monitoring = true
                    activeDefaultNetwork = null
                    hasObservedDefaultNetworkState = false
                    clearVpnFallbackLocked()
                    true
                }
            }
        if (shouldRegister) {
            bridge.registerNetworkCallback(networkCallback)
            if (!monitoring) {
                bridge.unregisterNetworkCallback(networkCallback)
                return
            }
        }
        triggerDiscoveryBurst()
    }

    /** 停止物理网络监听并立即释放全部锁与定时协程。 */
    override fun stop() {
        var shouldUnregisterPhysicalFallback = false
        var hasObservedLiveState = false
        val wasMonitoring =
            synchronized(lockGuard) {
                if (!monitoring) {
                    false
                } else {
                    hasObservedLiveState =
                        hasObservedDefaultNetworkState ||
                        (vpnFallbackActive && (hasObservedPhysicalFallbackCallback || vpnFallbackSnapshot != null))
                    monitoring = false
                    multicastBurstActive = false
                    multicastBurstGeneration++
                    debounceJob?.cancel()
                    debounceJob = null
                    multicastBurstJob?.cancel()
                    multicastBurstJob = null
                    activeDefaultNetwork = null
                    hasObservedDefaultNetworkState = false
                    shouldUnregisterPhysicalFallback = clearVpnFallbackLocked()
                    true
                }
            }
        if (!wasMonitoring) return
        bridge.unregisterNetworkCallback(networkCallback)
        if (shouldUnregisterPhysicalFallback) {
            bridge.unregisterPhysicalFallbackCallback(physicalFallbackCallback)
        }
        if (!hasObservedLiveState) {
            val hasPhysical = querySystemConnectivity().hasPhysicalNetwork
            if (!monitoring) {
                _hasPhysicalNetwork.value = hasPhysical
            }
        }
        syncMulticastLockState()
    }

    /**
     * 按需申请一段短暂的 Wi-Fi 组播窗口（用于局域网对等节点 UDP 广播发现与 UPnP SSDP）。
     * 窗口到期后自动释放，避免常驻破坏 Wi-Fi 省电休眠。
     */
    override fun triggerDiscoveryBurst() {
        val canBurst =
            synchronized(lockGuard) {
                monitoring && hasActiveWifiLocked()
            }
        if (!canBurst) return
        val interactive = isScreenInteractive()
        if (!interactive) {
            Log.d(TAG, "屏幕已关闭，跳过 Wi-Fi 组播发现脉冲窗口")
            return
        }
        val shouldSync =
            synchronized(lockGuard) {
                if (!monitoring || !hasActiveWifiLocked()) {
                    false
                } else {
                    val generation = ++multicastBurstGeneration
                    multicastBurstActive = true
                    multicastBurstJob?.cancel()
                    multicastBurstJob =
                        scope.launch {
                            delay(DISCOVERY_BURST_MS)
                            expireDiscoveryBurst(generation)
                        }
                    true
                }
            }
        if (shouldSync) {
            syncMulticastLockState(screenInteractive = interactive)
        }
    }

    /** 息屏时立即结束尚未到期的 Wi-Fi 组播发现脉冲，尽快恢复 802.11 硬件省电过滤。 */
    override fun cancelDiscoveryBurst() {
        synchronized(lockGuard) {
            multicastBurstActive = false
            multicastBurstGeneration++
            multicastBurstJob?.cancel()
            multicastBurstJob = null
        }
        scope.launch {
            syncMulticastLockState()
        }
    }

    internal fun expireDiscoveryBurst(generation: Long) {
        val shouldSync =
            synchronized(lockGuard) {
                if (multicastBurstGeneration != generation) {
                    false
                } else {
                    multicastBurstActive = false
                    multicastBurstJob = null
                    true
                }
            }
        if (shouldSync) {
            syncMulticastLockState()
        }
    }

    private fun scheduleNotify(triggerMulticastBurst: Boolean) {
        if (!monitoring) return
        if (triggerMulticastBurst) {
            triggerDiscoveryBurst()
        }
        synchronized(lockGuard) {
            if (!monitoring || activeDefaultNetwork == null) return
            debounceJob?.cancel()
            debounceJob =
                scope.launch {
                    // 合并同一物理切网过程中 IPv4 / IPv6 双栈连续触发的多次回调
                    delay(HANDOFF_DEBOUNCE_MS)
                    val shouldInvoke = synchronized(lockGuard) { monitoring && activeDefaultNetwork != null }
                    if (shouldInvoke) {
                        onPhysicalNetworkChanged()
                    }
                }
        }
    }

    private fun beginVpnFallbackLocked(): Long {
        vpnFallbackActive = true
        vpnFallbackGeneration++
        hasObservedPhysicalFallbackCallback = false
        physicalFallbackNetworks.clear()
        vpnFallbackSnapshot = null
        vpnFallbackSeedJob?.cancel()
        vpnFallbackSeedJob = null
        return vpnFallbackGeneration
    }

    private fun clearVpnFallbackLocked(): Boolean {
        vpnFallbackActive = false
        vpnFallbackGeneration++
        hasObservedPhysicalFallbackCallback = false
        physicalFallbackNetworks.clear()
        vpnFallbackSnapshot = null
        vpnFallbackSeedJob?.cancel()
        vpnFallbackSeedJob = null
        val wasRegistered = physicalFallbackRegistered
        physicalFallbackRegistered = false
        return wasRegistered
    }

    private fun buildPhysicalFallbackSnapshotLocked(): ConnectivitySnapshot =
        ConnectivitySnapshot(
            hasPhysicalNetwork = physicalFallbackNetworks.isNotEmpty(),
            hasValidatedInternet = physicalFallbackNetworks.values.any { it },
        )

    private fun enterVpnFallback(generation: Long) {
        val registered = bridge.registerPhysicalFallbackCallback(physicalFallbackCallback)
        val shouldUnregisterNow =
            synchronized(lockGuard) {
                if (monitoring && vpnFallbackActive && vpnFallbackGeneration == generation) {
                    physicalFallbackRegistered = registered
                    if (!hasObservedPhysicalFallbackCallback && vpnFallbackSnapshot == null) {
                        vpnFallbackSeedJob?.cancel()
                        vpnFallbackSeedJob =
                            scope.launch {
                                seedVpnFallbackState(generation)
                            }
                    }
                    false
                } else {
                    registered && (!monitoring || !vpnFallbackActive)
                }
            }
        if (shouldUnregisterNow) {
            bridge.unregisterPhysicalFallbackCallback(physicalFallbackCallback)
        }
    }

    private fun seedVpnFallbackState(generation: Long) {
        val shouldQuery =
            synchronized(lockGuard) {
                monitoring &&
                    vpnFallbackActive &&
                    vpnFallbackGeneration == generation &&
                    activeDefaultNetwork == null &&
                    !hasObservedPhysicalFallbackCallback &&
                    vpnFallbackSnapshot == null
            }
        if (!shouldQuery) return
        val snapshot = querySystemConnectivity()
        var hasPhysicalNow: Boolean? = null
        synchronized(lockGuard) {
            if (monitoring &&
                vpnFallbackActive &&
                vpnFallbackGeneration == generation &&
                activeDefaultNetwork == null &&
                !hasObservedPhysicalFallbackCallback
            ) {
                vpnFallbackSnapshot = snapshot
                hasPhysicalNow = snapshot.hasPhysicalNetwork
            }
        }
        hasPhysicalNow?.let { _hasPhysicalNetwork.value = it }
    }

    private fun syncPhysicalNetworkFlag() {
        val hasPhysical = synchronized(lockGuard) { activeDefaultNetwork != null }
        _hasPhysicalNetwork.value = hasPhysical
    }

    private fun querySystemConnectivity(): ConnectivitySnapshot = bridge.querySystemConnectivity()

    private fun hasActiveWifiLocked(): Boolean = activeDefaultNetwork?.isWifi == true

    private fun isScreenInteractive(): Boolean = bridge.isScreenInteractive()

    private fun isBurstEligible(): Boolean =
        synchronized(lockGuard) {
            monitoring && multicastBurstActive && hasActiveWifiLocked()
        }

    private fun syncMulticastLockState(screenInteractive: Boolean? = null) {
        val resolvedInteractive =
            screenInteractive ?: if (isBurstEligible()) isScreenInteractive() else null
        synchronized(multicastIpcGuard) {
            val burstEligible = isBurstEligible()
            if (burstEligible && resolvedInteractive != false) {
                if (resolvedInteractive == null) return
                val lock =
                    multicastLock
                        ?: bridge.createMulticastLock()?.also { multicastLock = it }
                        ?: return
                runCatching {
                    if (!lock.isHeld) {
                        lock.acquire()
                        Log.d(TAG, "已开启 Wi-Fi 组播发现脉冲窗口 (${DISCOVERY_BURST_MS / 1000}s)")
                    }
                }.onFailure { Log.w(TAG, "获取 multicast lock 失败: ${it.message}") }
                if (!isBurstEligible()) {
                    releaseMulticastLockLocked(lock)
                }
            } else {
                val lock = multicastLock ?: return
                releaseMulticastLockLocked(lock)
            }
        }
    }

    private fun releaseMulticastLockLocked(lock: MulticastLockHandle) {
        runCatching {
            if (lock.isHeld) {
                lock.release()
                Log.d(TAG, "Wi-Fi 组播发现窗口结束，已释放锁进入省电模式")
            }
        }.onFailure { Log.w(TAG, "释放 multicast lock 失败: ${it.message}") }
    }

    companion object {
        private const val TAG = "NetConnMonitor"
        internal const val HANDOFF_DEBOUNCE_MS = 350L
        private const val DISCOVERY_BURST_MS = 15_000L

        internal fun isPhysicalDefaultCapabilities(caps: NetworkCapabilities): Boolean =
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

        internal fun computeRouteFingerprint(linkProperties: LinkProperties): RouteFingerprint {
            val interfaceName = linkProperties.interfaceName.orEmpty()
            val ipv4Addresses = mutableSetOf<String>()
            val ipv6GlobalPrefixes = mutableSetOf<Long>()

            for (linkAddress in linkProperties.linkAddresses) {
                when (val address = linkAddress.address) {
                    is Inet4Address -> {
                        val host = address.hostAddress
                        if (!host.isNullOrEmpty()) {
                            ipv4Addresses.add("$host/${linkAddress.prefixLength}")
                        }
                    }

                    is Inet6Address -> {
                        if (isGlobalUnicastIpv6(address)) {
                            ipv6GlobalPrefixes.add(ipv6Prefix64(address))
                        }
                    }
                }
            }

            val defaultGateways = mutableSetOf<String>()
            for (route in linkProperties.routes) {
                if (!route.isDefaultRoute) continue
                val gateway = route.gateway ?: continue
                if (gateway.isAnyLocalAddress) continue
                defaultGateways.add(bytesToHex(gateway.address))
            }

            return RouteFingerprint(
                interfaceName = interfaceName,
                ipv4Addresses = ipv4Addresses,
                ipv6GlobalPrefixes = ipv6GlobalPrefixes,
                defaultGateways = defaultGateways,
            )
        }

        private fun isGlobalUnicastIpv6(address: Inet6Address): Boolean {
            if (address.isLinkLocalAddress ||
                address.isLoopbackAddress ||
                address.isMulticastAddress ||
                address.isAnyLocalAddress ||
                address.isSiteLocalAddress
            ) {
                return false
            }
            val bytes = address.address
            return bytes.size == 16 && (bytes[0].toInt() and 0xE0) == 0x20
        }

        private fun ipv6Prefix64(address: Inet6Address): Long {
            val bytes = address.address
            var prefix = 0L
            for (i in 0 until 8) {
                prefix = (prefix shl 8) or (bytes[i].toLong() and 0xFFL)
            }
            return prefix
        }

        private fun bytesToHex(bytes: ByteArray): String {
            val hexChars = "0123456789abcdef"
            val result = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val value = bytes[i].toInt() and 0xFF
                result[i * 2] = hexChars[value ushr 4]
                result[i * 2 + 1] = hexChars[value and 0x0F]
            }
            return String(result)
        }
    }
}
