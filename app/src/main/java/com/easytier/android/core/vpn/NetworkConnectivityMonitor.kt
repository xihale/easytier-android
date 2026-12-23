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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 物理底层网络感知与低功耗 Wi-Fi 组播锁调度器。
 *
 * 解决长时间后台运行的两大痛点：
 * 1. **链路切换感知**：通过带 `NET_CAPABILITY_NOT_VPN` 过滤的 [ConnectivityManager.NetworkCallback]
 *    精确监听物理网络（Wi-Fi ↔ 蜂窝切换、重连、IP 变更），忽略自身 TUN 重建噪声，
 *    第一时间唤醒引擎快速收敛窗口刷新 NAT/路由/DHCP。
 * 2. **省电组播脉冲窗口**：过去常驻持有 [WifiManager.MulticastLock] 会迫使 Wi-Fi 芯片禁用
 *    802.11 DTIM 硬件组播过滤，息屏后被局域网 ARP/mDNS/广播风暴频繁唤醒 AP。
 *    现改为仅在存在物理 Wi-Fi 且处于「启动 / 切网 / 回到前台」脉冲窗口（45s）内持锁，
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

        fun isScreenInteractive(): Boolean

        fun createMulticastLock(): MulticastLockHandle?
    }

    private class AndroidSystemBridge(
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
                val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val hasValidated =
                    hasInternet &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ConnectivitySnapshot(
                    hasPhysicalNetwork = hasInternet,
                    hasValidatedInternet = hasValidated,
                )
            }.getOrElse {
                ConnectivitySnapshot(hasPhysicalNetwork = true, hasValidatedInternet = true)
            }
        }

        override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            val cm = connectivityManager ?: return
            val request =
                NetworkRequest
                    .Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
            runCatching { cm.registerNetworkCallback(request, callback) }
                .onFailure { Log.w(TAG, "注册物理网络监听失败: ${it.message}") }
        }

        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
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

    private data class PhysicalNetState(
        val isWifi: Boolean = false,
        val isValidated: Boolean = false,
        val linkHash: Int = 0,
    )

    private val activeNetworks = ConcurrentHashMap<Any, PhysicalNetState>()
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
                val prev = activeNetworks[network]
                activeNetworks[network] =
                    PhysicalNetState(
                        isWifi = prev?.isWifi ?: false,
                        isValidated = prev?.isValidated ?: false,
                        linkHash = prev?.linkHash ?: 0,
                    )
                syncPhysicalNetworkFlag()
                scheduleNotify(triggerMulticastBurst = prev?.isWifi ?: false)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                val isWifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val prev = activeNetworks[network]
                if (prev == null || prev.isWifi != isWifi || prev.isValidated != isValidated) {
                    activeNetworks[network] =
                        PhysicalNetState(
                            isWifi = isWifi,
                            isValidated = isValidated,
                            linkHash = prev?.linkHash ?: 0,
                        )
                    syncPhysicalNetworkFlag()
                    if (prev == null || prev.isWifi != isWifi) {
                        scheduleNotify(triggerMulticastBurst = isWifi)
                    }
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                val addresses = linkProperties.linkAddresses
                var addrSum = 0
                var addrXor = 0
                for (i in 0 until addresses.size) {
                    val h = addresses[i].address.hashCode()
                    addrSum += h
                    addrXor = addrXor xor h
                }
                val addrHash = addrSum * 31 + addrXor
                val prev = activeNetworks[network]
                if (prev == null || prev.linkHash != addrHash) {
                    val isWifi = prev?.isWifi ?: false
                    val isValidated = prev?.isValidated ?: false
                    activeNetworks[network] =
                        PhysicalNetState(
                            isWifi = isWifi,
                            isValidated = isValidated,
                            linkHash = addrHash,
                        )
                    if (prev != null) {
                        scheduleNotify(triggerMulticastBurst = isWifi)
                    }
                }
            }

            override fun onLost(network: Network) {
                onNetworkLost(network)
            }
        }

    internal fun onNetworkLost(network: Any) {
        activeNetworks.remove(network)
        syncPhysicalNetworkFlag()
        if (!hasActiveWifi()) {
            cancelDiscoveryBurst()
        }
        scheduleNotify(triggerMulticastBurst = false)
    }

    override fun putActiveNetworkForTest(
        key: Any,
        isWifi: Boolean,
        isValidated: Boolean,
    ) {
        activeNetworks[key] = PhysicalNetState(isWifi = isWifi, isValidated = isValidated)
        syncPhysicalNetworkFlag()
    }

    /** 查询当前物理网络与互联网连通性快照（即使未开启监听也可调用）。 */
    override fun querySnapshot(): ConnectivitySnapshot {
        if (monitoring && activeNetworks.isNotEmpty()) {
            val values = activeNetworks.values
            return ConnectivitySnapshot(
                hasPhysicalNetwork = values.isNotEmpty(),
                hasValidatedInternet = values.any { it.isValidated },
            )
        }
        return querySystemConnectivity()
    }

    /** 开启物理网络监听并触发首轮局域网发现窗口（幂等）。 */
    override fun start() {
        val shouldRegister =
            synchronized(lockGuard) {
                if (monitoring) {
                    false
                } else {
                    monitoring = true
                    activeNetworks.clear()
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
        val wasMonitoring =
            synchronized(lockGuard) {
                if (!monitoring) {
                    false
                } else {
                    monitoring = false
                    multicastBurstActive = false
                    multicastBurstGeneration++
                    debounceJob?.cancel()
                    debounceJob = null
                    multicastBurstJob?.cancel()
                    multicastBurstJob = null
                    activeNetworks.clear()
                    true
                }
            }
        if (!wasMonitoring) return
        bridge.unregisterNetworkCallback(networkCallback)
        val hasPhysical = querySystemConnectivity().hasPhysicalNetwork
        if (!monitoring) {
            _hasPhysicalNetwork.value = hasPhysical
        }
        syncMulticastLockState()
    }

    /**
     * 按需申请一段短暂的 Wi-Fi 组播窗口（用于局域网对等节点 UDP 广播发现与 UPnP SSDP）。
     * 窗口到期后自动释放，避免常驻破坏 Wi-Fi 省电休眠。
     */
    override fun triggerDiscoveryBurst() {
        if (!monitoring) return
        if (!isScreenInteractive()) {
            Log.d(TAG, "屏幕已关闭，跳过 Wi-Fi 组播发现脉冲窗口")
            return
        }
        val shouldSync =
            synchronized(lockGuard) {
                if (!monitoring || !hasActiveWifi()) {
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
            syncMulticastLockState()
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
        syncMulticastLockState()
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
            debounceJob?.cancel()
            debounceJob =
                scope.launch {
                    // 合并同一物理切网过程中 IPv4 / IPv6 双栈连续触发的多次回调
                    delay(HANDOFF_DEBOUNCE_MS)
                    if (monitoring) {
                        onPhysicalNetworkChanged()
                    }
                }
        }
    }

    private fun syncPhysicalNetworkFlag() {
        _hasPhysicalNetwork.value = activeNetworks.isNotEmpty()
    }

    private fun querySystemConnectivity(): ConnectivitySnapshot = bridge.querySystemConnectivity()

    private fun hasActiveWifi(): Boolean = activeNetworks.values.any { it.isWifi }

    private fun isScreenInteractive(): Boolean = bridge.isScreenInteractive()

    private fun shouldHoldMulticastLock(): Boolean {
        val burstEligible =
            synchronized(lockGuard) {
                monitoring && multicastBurstActive && hasActiveWifi()
            }
        return burstEligible && isScreenInteractive()
    }

    private fun syncMulticastLockState() {
        synchronized(multicastIpcGuard) {
            if (shouldHoldMulticastLock()) {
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
                if (!shouldHoldMulticastLock()) {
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
        private const val HANDOFF_DEBOUNCE_MS = 350L
        private const val DISCOVERY_BURST_MS = 15_000L
    }
}
