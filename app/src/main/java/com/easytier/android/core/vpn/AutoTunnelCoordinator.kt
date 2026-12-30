package com.easytier.android.core.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.TimeZone

/** 自动隧道协调器与外部（VpnController / 通知）交互的端口抽象，便于纯 JVM 单元测试。 */
internal interface AutoTunnelActions {
    fun isVpnPermissionNeeded(): Boolean

    suspend fun startVpn(targetNetworkId: String? = null): Boolean

    suspend fun stopVpn()

    fun notifyBlockedOnce(reason: AutoTunnelBlockReason)
}

/**
 * 自动隧道状态协调器：
 * - 通过单协程事件队列串行处理配置、网络快照、VPN 运行态与定时器回调，避免跨线程数据竞争；
 * - 维护稳定网络快照、Wi-Fi 断开延迟防抖（默认 5 秒）、强制门户防抖（默认 1.5 秒）；
 * - 锁定用户在当前网络下的手动启停覆盖，切网后自动解除；
 * - 协调空闲休眠态（[isSleeping]），避免休眠暂停被误判为需要重连；
 * - 当缺少 VPN 授权或存在其他活跃 VPN 时跳过启动，且每次网络切换仅发出一次阻止通知；
 * - 追踪进行中的启动协程与当前切换期的预期启动状态，防止并发重复拉起 VPN。
 */
internal class AutoTunnelCoordinator(
    private val scope: CoroutineScope,
    private val actions: AutoTunnelActions,
    private val captivePortalDebounceMs: Long = DEFAULT_CAPTIVE_PORTAL_DEBOUNCE_MS,
    private val nowWallClockMs: () -> Long = { System.currentTimeMillis() },
    private val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() },
) {
    private sealed interface CoordinatorEvent {
        data class UpdateConfig(
            val config: AutoTunnelConfig,
        ) : CoordinatorEvent

        data class UpdateNetworkState(
            val state: AutoTunnelNetworkState,
        ) : CoordinatorEvent

        data class UpdateVpnState(
            val running: Boolean,
            val sleeping: Boolean,
        ) : CoordinatorEvent

        data class UpdateScreenSleepState(
            val snapshot: ScreenSleepSnapshot,
        ) : CoordinatorEvent

        data class CaptivePortalDebounceElapsed(
            val generation: Long,
        ) : CoordinatorEvent

        data class StopDelayElapsed(
            val generation: Long,
        ) : CoordinatorEvent

        data class ScheduleBoundaryElapsed(
            val generation: Long,
        ) : CoordinatorEvent

        data class StartVpnCompleted(
            val generation: Long,
            val started: Boolean,
            val targetNetworkId: String?,
        ) : CoordinatorEvent
    }

    private val eventLock = Any()
    private val eventQueue = ArrayDeque<CoordinatorEvent>()
    private var drainJob: Job? = null
    private var closed: Boolean = false

    private var config: AutoTunnelConfig = AutoTunnelConfig()
    private var rawNetwork: AutoTunnelNetworkState = AutoTunnelNetworkState()
    private var stableNetwork: AutoTunnelNetworkState = AutoTunnelNetworkState()
    private var vpnRunning: Boolean = false
    private var isSleeping: Boolean = false
    private var wasOnWifi: Boolean = false
    private var screenSleepState: ScreenSleepSnapshot = DEFAULT_SCREEN_SLEEP_SNAPSHOT

    private var lastFingerprint: NetworkFingerprint? = null
    private var manualOverrideFingerprint: NetworkFingerprint? = null
    private var expectedVpnRunningFromAuto: Boolean? = null
    private var expectedStartFingerprint: NetworkFingerprint? = null
    private var activeTargetNetworkId: String? = null
    private var expectedStartTargetNetworkId: String? = null
    private var inFlightStartTargetNetworkId: String? = null
    private var lastNotifiedBlockForTransition: Pair<NetworkFingerprint, AutoTunnelBlockReason>? = null

    private var pendingStopJob: Job? = null
    private var pendingStopGen: Long = 0L
    private var captivePortalDebounceJob: Job? = null
    private var captivePortalDebounceGen: Long = 0L
    private var scheduleBoundaryJob: Job? = null
    private var scheduleBoundaryGen: Long = 0L
    private var startVpnJob: Job? = null
    private var startVpnGen: Long = 0L
    private var stopVpnJob: Job? = null

    @Volatile
    var isManualOverrideActive: Boolean = false
        private set

    fun updateConfig(newConfig: AutoTunnelConfig) {
        enqueue(CoordinatorEvent.UpdateConfig(newConfig))
    }

    fun updateNetworkState(newState: AutoTunnelNetworkState) {
        enqueue(CoordinatorEvent.UpdateNetworkState(newState))
    }

    fun updateVpnState(
        running: Boolean,
        sleeping: Boolean,
    ) {
        enqueue(CoordinatorEvent.UpdateVpnState(running = running, sleeping = sleeping))
    }

    fun updateScreenSleepState(snapshot: ScreenSleepSnapshot) {
        enqueue(CoordinatorEvent.UpdateScreenSleepState(snapshot))
    }

    fun close() {
        val jobsToCancel =
            synchronized(eventLock) {
                closed = true
                eventQueue.clear()
                val jobs =
                    listOfNotNull(
                        drainJob,
                        pendingStopJob,
                        captivePortalDebounceJob,
                        scheduleBoundaryJob,
                        startVpnJob,
                        stopVpnJob,
                    )
                drainJob = null
                pendingStopGen++
                pendingStopJob = null
                captivePortalDebounceGen++
                captivePortalDebounceJob = null
                scheduleBoundaryGen++
                scheduleBoundaryJob = null
                startVpnGen++
                startVpnJob = null
                stopVpnJob = null
                jobs
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun enqueue(event: CoordinatorEvent) {
        synchronized(eventLock) {
            if (closed) return
            eventQueue.addLast(event)
            if (drainJob == null) {
                drainJob = scope.launch { drainEvents() }
            }
        }
    }

    private suspend fun drainEvents() {
        val selfJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val event =
                    synchronized(eventLock) {
                        if (closed || eventQueue.isEmpty()) {
                            if (drainJob === selfJob) {
                                drainJob = null
                            }
                            return
                        }
                        eventQueue.removeFirst()
                    }
                processEvent(event)
                syncManualOverrideState()
            }
        } finally {
            synchronized(eventLock) {
                if (drainJob === selfJob) {
                    drainJob = null
                }
            }
        }
    }

    private fun processEvent(event: CoordinatorEvent) {
        when (event) {
            is CoordinatorEvent.UpdateConfig -> {
                processUpdateConfig(event.config)
            }

            is CoordinatorEvent.UpdateNetworkState -> {
                processUpdateNetworkState(event.state)
            }

            is CoordinatorEvent.UpdateVpnState -> {
                processUpdateVpnState(event.running, event.sleeping)
            }

            is CoordinatorEvent.UpdateScreenSleepState -> {
                screenSleepState = event.snapshot
                reconcile()
            }

            is CoordinatorEvent.CaptivePortalDebounceElapsed -> {
                if (event.generation != captivePortalDebounceGen) return
                captivePortalDebounceJob = null
                if (rawNetwork.isCaptivePortal) {
                    stableNetwork = rawNetwork
                    reconcile()
                }
            }

            is CoordinatorEvent.StopDelayElapsed -> {
                if (event.generation != pendingStopGen) return
                pendingStopJob = null
                val rechecked =
                    evaluateAutoTunnelDecision(
                        config = config,
                        network = stableNetwork,
                        vpnRunning = vpnRunning,
                        isSleeping = isSleeping,
                        manualOverrideActive = computeManualOverrideActive(),
                        wasOnWifi = wasOnWifi,
                        screenSleep = screenSleepState,
                        minuteOfDay = currentMinuteOfDay(nowWallClockMs(), timeZoneProvider()),
                        activeTargetNetworkId = activeTargetNetworkId,
                    )
                if (rechecked is AutoTunnelDecision.StopVpn && vpnRunning) {
                    expectedVpnRunningFromAuto = false
                    expectedStartFingerprint = null
                    expectedStartTargetNetworkId = null
                    launchStopVpn()
                }
            }

            is CoordinatorEvent.ScheduleBoundaryElapsed -> {
                if (event.generation != scheduleBoundaryGen) return
                scheduleBoundaryJob = null
                reconcile()
            }

            is CoordinatorEvent.StartVpnCompleted -> {
                if (event.generation != startVpnGen) return
                startVpnJob = null
                inFlightStartTargetNetworkId = null
                if (!event.started) {
                    if (expectedVpnRunningFromAuto == true) {
                        expectedVpnRunningFromAuto = null
                        expectedStartFingerprint = null
                        expectedStartTargetNetworkId = null
                    }
                } else {
                    activeTargetNetworkId = event.targetNetworkId
                    lastNotifiedBlockForTransition = null
                    if (vpnRunning && expectedVpnRunningFromAuto == true) {
                        expectedVpnRunningFromAuto = null
                        expectedStartFingerprint = null
                        expectedStartTargetNetworkId = null
                    }
                    reconcile()
                }
            }
        }
    }

    private fun processUpdateConfig(newConfig: AutoTunnelConfig) {
        val prevEnabled = config.enabled
        config = newConfig
        if (!newConfig.enabled) {
            cancelTimersAndStart()
            manualOverrideFingerprint = null
            expectedVpnRunningFromAuto = null
            expectedStartFingerprint = null
            activeTargetNetworkId = null
            expectedStartTargetNetworkId = null
            inFlightStartTargetNetworkId = null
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

    private fun processUpdateNetworkState(newState: AutoTunnelNetworkState) {
        val debounceActive = captivePortalDebounceJob?.isActive == true
        if (lastFingerprint != null && newState == rawNetwork && !debounceActive) {
            return
        }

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
            if (captivePortalDebounceJob?.isActive != true) {
                captivePortalDebounceGen++
                val gen = captivePortalDebounceGen
                captivePortalDebounceJob =
                    scope.launch {
                        delay(captivePortalDebounceMs)
                        enqueue(CoordinatorEvent.CaptivePortalDebounceElapsed(gen))
                    }
            }
            reconcile()
            return
        }

        cancelCaptivePortalDebounce()
        stableNetwork = newState
        reconcile()
    }

    private fun processUpdateVpnState(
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
                expectedStartFingerprint = null
                expectedStartTargetNetworkId = null
            } else if (startVpnJob?.isActive == true && expected == true && !running) {
                // 目标网络切换期间短暂出现 running=false，不应误判为用户手动覆盖
            } else if (config.enabled && !sleeping && !prevSleeping && lastFingerprint != null) {
                // 非自动隧道发起且非休眠状态变更 -> 视为用户手动覆盖当前网络
                manualOverrideFingerprint = stableNetwork.fingerprint
                if (!running) {
                    activeTargetNetworkId = null
                }
                cancelPendingStop()
                return
            }
        }

        if (!running && startVpnJob?.isActive != true) {
            activeTargetNetworkId = null
        }

        if (running) {
            lastNotifiedBlockForTransition = null
        }
        reconcile()
    }

    private fun computeManualOverrideActive(): Boolean =
        manualOverrideFingerprint != null && manualOverrideFingerprint == stableNetwork.fingerprint

    private fun syncManualOverrideState() {
        isManualOverrideActive = computeManualOverrideActive()
    }

    private fun cancelPendingStop() {
        pendingStopGen++
        pendingStopJob?.cancel()
        pendingStopJob = null
    }

    private fun cancelCaptivePortalDebounce() {
        captivePortalDebounceGen++
        captivePortalDebounceJob?.cancel()
        captivePortalDebounceJob = null
    }

    private fun cancelScheduleBoundaryTimer() {
        scheduleBoundaryGen++
        scheduleBoundaryJob?.cancel()
        scheduleBoundaryJob = null
    }

    private fun cancelTimersAndStart() {
        synchronized(eventLock) {
            cancelTimersLocked()
        }
    }

    private fun cancelTimersLocked() {
        pendingStopGen++
        pendingStopJob?.cancel()
        pendingStopJob = null
        captivePortalDebounceGen++
        captivePortalDebounceJob?.cancel()
        captivePortalDebounceJob = null
        scheduleBoundaryGen++
        scheduleBoundaryJob?.cancel()
        scheduleBoundaryJob = null
        startVpnGen++
        startVpnJob?.cancel()
        startVpnJob = null
    }

    private fun reconcile() {
        if (!config.enabled) return

        val currentFingerprint = stableNetwork.fingerprint
        val manualOverrideActive = computeManualOverrideActive()
        val nowMs = nowWallClockMs()
        val zone = timeZoneProvider()
        val minuteOfDay = currentMinuteOfDay(nowMs, zone)

        if (stableNetwork.otherVpnActive && !vpnRunning && !isSleeping && !manualOverrideActive) {
            cancelPendingStop()
            cancelScheduleBoundaryTimer()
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
                manualOverrideActive = manualOverrideActive,
                wasOnWifi = wasOnWifi,
                screenSleep = screenSleepState,
                minuteOfDay = minuteOfDay,
                activeTargetNetworkId = activeTargetNetworkId,
            )

        when (decision) {
            is AutoTunnelDecision.StartVpn -> {
                cancelPendingStop()
                cancelScheduleBoundaryTimer()
                val desiredTarget = decision.targetNetworkId
                if (startVpnJob?.isActive == true && inFlightStartTargetNetworkId == desiredTarget) {
                    return
                }
                if (
                    expectedVpnRunningFromAuto == true &&
                    expectedStartTargetNetworkId == desiredTarget
                ) {
                    return
                }
                if (startVpnJob?.isActive == true) {
                    startVpnGen++
                    startVpnJob?.cancel()
                    startVpnJob = null
                    inFlightStartTargetNetworkId = null
                }
                if (actions.isVpnPermissionNeeded()) {
                    notifyBlockedOnceForTransition(currentFingerprint, AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED)
                    return
                }
                expectedVpnRunningFromAuto = true
                expectedStartFingerprint = currentFingerprint
                expectedStartTargetNetworkId = desiredTarget
                inFlightStartTargetNetworkId = desiredTarget
                startVpnGen++
                val gen = startVpnGen
                startVpnJob =
                    scope.launch {
                        val started =
                            try {
                                actions.startVpn(desiredTarget)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                false
                            }
                        enqueue(
                            CoordinatorEvent.StartVpnCompleted(
                                generation = gen,
                                started = started,
                                targetNetworkId = desiredTarget,
                            ),
                        )
                    }
            }

            is AutoTunnelDecision.StopVpn -> {
                cancelScheduleBoundaryTimer()
                scheduleStop(decision.delaySeconds)
            }

            is AutoTunnelDecision.Skip -> {
                // 若当前网络既不需要停止也不需要启动，取消任何挂起的延迟停止
                if (decision.reason != "manual_override") {
                    cancelPendingStop()
                }
                if (decision.reason == AUTO_TUNNEL_SKIP_SCREEN_OFF_DEFERRED && config.sleepScheduleEnabled) {
                    scheduleBoundaryTimer(nowMs = nowMs, zone = zone)
                } else {
                    cancelScheduleBoundaryTimer()
                }
            }
        }
    }

    private fun scheduleBoundaryTimer(
        nowMs: Long,
        zone: TimeZone,
    ) {
        cancelScheduleBoundaryTimer()
        val delayMs =
            millisUntilNextScheduleBoundary(
                nowMillis = nowMs,
                startMinutes = config.sleepScheduleStartMinutes,
                endMinutes = config.sleepScheduleEndMinutes,
                zone = zone,
            ) ?: return
        val gen = scheduleBoundaryGen
        scheduleBoundaryJob =
            scope.launch {
                delay(delayMs)
                enqueue(CoordinatorEvent.ScheduleBoundaryElapsed(gen))
            }
    }

    private fun scheduleStop(delaySeconds: Int) {
        if (pendingStopJob?.isActive == true) return
        val delayMs = delaySeconds.coerceAtLeast(0) * 1_000L
        pendingStopGen++
        val gen = pendingStopGen
        pendingStopJob =
            scope.launch {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                enqueue(CoordinatorEvent.StopDelayElapsed(gen))
            }
    }

    private fun launchStopVpn() {
        if (stopVpnJob?.isActive == true) return
        stopVpnJob =
            scope.launch {
                actions.stopVpn()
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
                val hasMappedTarget =
                    ssid != null && !config.wifiSsidNetworkMappings[ssid].isNullOrBlank()
                ssid != null &&
                    (
                        hasMappedTarget ||
                            (
                                !isTrustedWifiSsid(ssid, config.trustedWifiSsids, config.useWildcards) &&
                                    config.connectOnUntrustedWifi
                            )
                    )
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
