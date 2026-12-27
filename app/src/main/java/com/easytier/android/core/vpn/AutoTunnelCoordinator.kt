package com.easytier.android.core.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 自动隧道协调器与外部（VpnController / 通知）交互的端口抽象，便于纯 JVM 单元测试。 */
internal interface AutoTunnelActions {
    fun isVpnPermissionNeeded(): Boolean

    suspend fun startVpn(): Boolean

    suspend fun stopVpn()

    fun notifyBlockedOnce(reason: AutoTunnelBlockReason)
}

/**
 * 自动隧道状态协调器：
 * - 维护稳定网络快照、Wi-Fi 断开延迟防抖（默认 5 秒）、强制门户防抖（默认 1.5 秒）；
 * - 锁定用户在当前网络下的手动启停覆盖，切网后自动解除；
 * - 协调空闲休眠态（[isSleeping]），避免休眠暂停被误判为需要重连；
 * - 当缺少 VPN 授权或存在其他活跃 VPN 时跳过启动，且每次网络切换仅发出一次阻止通知。
 */
internal class AutoTunnelCoordinator(
    private val scope: CoroutineScope,
    private val actions: AutoTunnelActions,
    private val captivePortalDebounceMs: Long = DEFAULT_CAPTIVE_PORTAL_DEBOUNCE_MS,
) {
    private var config: AutoTunnelConfig = AutoTunnelConfig()
    private var rawNetwork: AutoTunnelNetworkState = AutoTunnelNetworkState()
    private var stableNetwork: AutoTunnelNetworkState = AutoTunnelNetworkState()
    private var vpnRunning: Boolean = false
    private var isSleeping: Boolean = false
    private var wasOnWifi: Boolean = false

    private var lastFingerprint: NetworkFingerprint? = null
    private var manualOverrideFingerprint: NetworkFingerprint? = null
    private var expectedVpnRunningFromAuto: Boolean? = null
    private var lastNotifiedBlockForTransition: Pair<NetworkFingerprint, AutoTunnelBlockReason>? = null

    private var pendingStopJob: Job? = null
    private var captivePortalDebounceJob: Job? = null

    val isManualOverrideActive: Boolean
        get() = manualOverrideFingerprint != null && manualOverrideFingerprint == stableNetwork.fingerprint

    fun updateConfig(newConfig: AutoTunnelConfig) {
        val prevEnabled = config.enabled
        config = newConfig
        if (!newConfig.enabled) {
            cancelTimers()
            manualOverrideFingerprint = null
            expectedVpnRunningFromAuto = null
            lastNotifiedBlockForTransition = null
            return
        }
        if (!prevEnabled) {
            // 重新开启自动隧道时清除旧的手动覆盖与通知记录
            manualOverrideFingerprint = null
            lastNotifiedBlockForTransition = null
        }
        reconcile()
    }

    fun updateNetworkState(newState: AutoTunnelNetworkState) {
        val prevTransport = rawNetwork.transport
        if (prevTransport == NetworkTransport.WIFI && newState.transport != NetworkTransport.WIFI) {
            wasOnWifi = true
        } else if (newState.transport == NetworkTransport.WIFI) {
            wasOnWifi = false
        }

        rawNetwork = newState

        val nextFingerprint = newState.fingerprint
        if (lastFingerprint != null && lastFingerprint != nextFingerprint) {
            // 网络切换：解除手动覆盖与单次阻止通知标记
            manualOverrideFingerprint = null
            lastNotifiedBlockForTransition = null
        }
        lastFingerprint = nextFingerprint

        // 强制门户防抖：首次检测到 captive portal 时延迟确认，避免短暂探测导致隧道抖动
        if (newState.isCaptivePortal && !stableNetwork.isCaptivePortal && captivePortalDebounceMs > 0L) {
            stableNetwork = newState.copy(isCaptivePortal = false)
            captivePortalDebounceJob?.cancel()
            captivePortalDebounceJob =
                scope.launch {
                    delay(captivePortalDebounceMs)
                    if (rawNetwork.isCaptivePortal) {
                        stableNetwork = rawNetwork
                        reconcile()
                    }
                }
            reconcile()
            return
        }

        captivePortalDebounceJob?.cancel()
        captivePortalDebounceJob = null
        stableNetwork = newState
        reconcile()
    }

    fun updateVpnState(
        running: Boolean,
        sleeping: Boolean,
    ) {
        val prevRunning = vpnRunning
        val prevSleeping = isSleeping
        vpnRunning = running
        isSleeping = sleeping

        if (prevRunning != running) {
            val expected = expectedVpnRunningFromAuto
            if (expected != null && expected == running) {
                expectedVpnRunningFromAuto = null
            } else if (config.enabled && !sleeping && !prevSleeping && lastFingerprint != null) {
                // 非自动隧道发起且非休眠状态变更 -> 视为用户手动覆盖当前网络
                manualOverrideFingerprint = stableNetwork.fingerprint
                pendingStopJob?.cancel()
                pendingStopJob = null
                return
            }
        }

        if (running) {
            lastNotifiedBlockForTransition = null
        }
        reconcile()
    }

    fun clearManualOverride() {
        manualOverrideFingerprint = null
        reconcile()
    }

    fun cancelTimers() {
        pendingStopJob?.cancel()
        pendingStopJob = null
        captivePortalDebounceJob?.cancel()
        captivePortalDebounceJob = null
    }

    private fun reconcile() {
        if (!config.enabled) return

        val currentFingerprint = stableNetwork.fingerprint

        if (stableNetwork.otherVpnActive && !vpnRunning && !isSleeping && !isManualOverrideActive) {
            pendingStopJob?.cancel()
            pendingStopJob = null
            if (shouldAttemptStartOnTransport(config, stableNetwork)) {
                notifyBlockedOnceForTransition(currentFingerprint, AutoTunnelBlockReason.OTHER_VPN_ACTIVE)
            }
            return
        }

        val decision =
            evaluateAutoTunnelDecision(
                config = config,
                network = stableNetwork,
                vpnRunning = vpnRunning,
                isSleeping = isSleeping,
                manualOverrideActive = isManualOverrideActive,
                wasOnWifi = wasOnWifi,
            )

        when (decision) {
            AutoTunnelDecision.StartVpn -> {
                pendingStopJob?.cancel()
                pendingStopJob = null
                if (actions.isVpnPermissionNeeded()) {
                    notifyBlockedOnceForTransition(currentFingerprint, AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED)
                    return
                }
                expectedVpnRunningFromAuto = true
                scope.launch {
                    val started = actions.startVpn()
                    if (!started) {
                        if (expectedVpnRunningFromAuto == true) {
                            expectedVpnRunningFromAuto = null
                        }
                    } else {
                        lastNotifiedBlockForTransition = null
                    }
                }
            }

            is AutoTunnelDecision.StopVpn -> {
                scheduleStop(decision.delaySeconds)
            }

            is AutoTunnelDecision.Skip -> {
                // 若当前网络既不需要停止也不需要启动，取消任何挂起的延迟停止
                if (decision.reason != "manual_override") {
                    pendingStopJob?.cancel()
                    pendingStopJob = null
                }
            }
        }
    }

    private fun scheduleStop(delaySeconds: Int) {
        if (pendingStopJob?.isActive == true) return
        val delayMs = delaySeconds.coerceAtLeast(0) * 1_000L
        pendingStopJob =
            scope.launch {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                // 延迟到期后二次确认仍然需要停止
                val rechecked =
                    evaluateAutoTunnelDecision(
                        config = config,
                        network = stableNetwork,
                        vpnRunning = vpnRunning,
                        isSleeping = isSleeping,
                        manualOverrideActive = isManualOverrideActive,
                        wasOnWifi = wasOnWifi,
                    )
                if (rechecked is AutoTunnelDecision.StopVpn && vpnRunning) {
                    expectedVpnRunningFromAuto = false
                    actions.stopVpn()
                }
                pendingStopJob = null
            }
    }

    private fun notifyBlockedOnceForTransition(
        fingerprint: NetworkFingerprint,
        reason: AutoTunnelBlockReason,
    ) {
        val key = fingerprint to reason
        if (lastNotifiedBlockForTransition == key) return
        lastNotifiedBlockForTransition = key
        actions.notifyBlockedOnce(reason)
    }

    private fun shouldAttemptStartOnTransport(
        config: AutoTunnelConfig,
        network: AutoTunnelNetworkState,
    ): Boolean =
        when (network.transport) {
            NetworkTransport.WIFI -> {
                val ssid = if (network.locationPermissionGranted) network.normalizedSsid else null
                ssid != null && ssid !in config.trustedWifiSsids && config.connectOnUntrustedWifi
            }

            NetworkTransport.CELLULAR -> {
                config.connectOnMobileData
            }

            NetworkTransport.ETHERNET -> {
                config.connectOnEthernet
            }

            NetworkTransport.NONE, NetworkTransport.OTHER -> {
                false
            }
        }

    companion object {
        const val DEFAULT_CAPTIVE_PORTAL_DEBOUNCE_MS = 1_500L
    }
}
