package com.easytier.android.core.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksSource
import com.easytier.android.data.store.SettingsSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class FakeSettingsSource(
    initial: AppSettings = AppSettings(),
    val state: MutableStateFlow<AppSettings> = MutableStateFlow(initial),
    private val onSetServiceDesiredRunning: ((Boolean) -> Unit)? = null,
) : SettingsSource {
    override val settings: Flow<AppSettings> = state

    override suspend fun setServiceDesiredRunning(running: Boolean) {
        onSetServiceDesiredRunning?.invoke(running)
        state.value = state.value.copy(serviceDesiredRunning = running)
    }
}

internal class FakeNetworksSource(
    initial: List<SavedNetwork> = emptyList(),
    val state: MutableStateFlow<List<SavedNetwork>> = MutableStateFlow(initial),
) : NetworksSource {
    override val networks: Flow<List<SavedNetwork>> = state
}

internal open class FakeConnectivityMonitor(
    initialOnline: Boolean = true,
    private val onlineState: MutableStateFlow<Boolean> = MutableStateFlow(initialOnline),
    var onStart: (() -> Unit)? = null,
    var onStop: (() -> Unit)? = null,
    var onQuerySnapshot: (() -> Unit)? = null,
) : ConnectivityMonitorPort {
    override val hasPhysicalNetwork: StateFlow<Boolean> = onlineState.asStateFlow()
    val discoveryBurstCalls = AtomicInteger(0)
    val cancelDiscoveryBurstCalls = AtomicInteger(0)
    val startCalls = AtomicInteger(0)
    val stopCalls = AtomicInteger(0)

    override fun querySnapshot(): NetworkConnectivityMonitor.ConnectivitySnapshot {
        onQuerySnapshot?.invoke()
        val online = onlineState.value
        return NetworkConnectivityMonitor.ConnectivitySnapshot(
            hasPhysicalNetwork = online,
            hasValidatedInternet = online,
        )
    }

    override fun start() {
        startCalls.incrementAndGet()
        onStart?.invoke()
    }

    override fun stop() {
        stopCalls.incrementAndGet()
        onStop?.invoke()
    }

    override fun triggerDiscoveryBurst() {
        discoveryBurstCalls.incrementAndGet()
    }

    override fun cancelDiscoveryBurst() {
        cancelDiscoveryBurstCalls.incrementAndGet()
    }
}

internal open class FakeScreenSleepMonitor(
    initialInteractive: Boolean = true,
    initialUnlocked: Boolean = initialInteractive,
    private val onStateChanged: ((ScreenSleepSnapshot) -> Unit)? = null,
    initialStarted: Boolean = false,
    private val screenInteractiveProvider: (() -> Boolean)? = null,
    var onStart: (() -> Unit)? = null,
    var onStop: (() -> Unit)? = null,
) : ScreenSleepMonitorPort {
    @Volatile
    override var isStarted: Boolean = initialStarted

    @Volatile
    private var _screenInteractive: Boolean = initialInteractive

    override var screenInteractive: Boolean
        get() = screenInteractiveProvider?.invoke() ?: _screenInteractive
        set(value) {
            _screenInteractive = value
        }

    @Volatile
    override var userUnlocked: Boolean = initialUnlocked

    @Volatile
    var isCharging: Boolean = false

    @Volatile
    var isWirelessDebugging: Boolean = false

    override fun currentSnapshot(): ScreenSleepSnapshot =
        ScreenSleepSnapshot(
            screenInteractive = screenInteractive,
            userUnlocked = userUnlocked,
            isCharging = isCharging,
            isWirelessDebugging = isWirelessDebugging,
        )

    override fun refresh(): ScreenSleepSnapshot = currentSnapshot()

    override fun start() {
        isStarted = true
        onStart?.invoke()
    }

    override fun stop() {
        isStarted = false
        onStop?.invoke()
    }

    fun emitScreenOn(keyguardLocked: Boolean) {
        _screenInteractive = true
        userUnlocked = !keyguardLocked
        onStateChanged?.invoke(currentSnapshot())
    }

    fun emitUserPresent() {
        _screenInteractive = true
        userUnlocked = true
        onStateChanged?.invoke(currentSnapshot())
    }

    fun emitScreenOff() {
        _screenInteractive = false
        userUnlocked = false
        onStateChanged?.invoke(currentSnapshot())
    }

    fun emitChargingChanged(charging: Boolean) {
        isCharging = charging
        onStateChanged?.invoke(currentSnapshot())
    }

    fun emitWirelessDebuggingChanged(enabled: Boolean) {
        isWirelessDebugging = enabled
        onStateChanged?.invoke(currentSnapshot())
    }
}

internal open class FakePlatformBridge(
    val elapsedMs: AtomicLong = AtomicLong(1_000L),
    val wallClockMs: AtomicLong = AtomicLong(1_700_000_000_000L),
    var onForegroundStart: ((String) -> Unit)? = null,
    var onForegroundUpdate: ((String, Long?, String?) -> Unit)? = null,
    var onForegroundStop: (() -> Unit)? = null,
    var onPrepareVpn: (() -> Intent?)? = null,
    var onStartVpnTun: ((TunSpec) -> Unit)? = null,
    var onStartVpnTunWithMeta: ((TunSpec, List<String>, String?) -> Unit)? = null,
    var onUpdateVpnNotification: ((String, List<String>, String?) -> Unit)? = null,
    var onUpdateVpnNotificationFull: ((String, List<String>, String?, Long?, String?) -> Unit)? = null,
    var onStopVpnTun: (() -> Unit)? = null,
    var onShowToast: ((String) -> Unit)? = null,
    var onPermissionAlert: ((String, String) -> Unit)? = null,
    var onFailureAlert: ((String, String) -> Unit)? = null,
    var stringFormatter: ((Int, Array<out Any>) -> String)? = null,
) : VpnPlatformBridge {
    val fgStartCalls = AtomicInteger(0)
    val fgUpdateCalls = AtomicInteger(0)
    val fgStopCalls = AtomicInteger(0)
    val stopForegroundCalls: AtomicInteger
        get() = fgStopCalls
    val fgStartTexts = CopyOnWriteArrayList<String>()
    val fgUpdateTexts = CopyOnWriteArrayList<String>()
    val foregroundTexts: CopyOnWriteArrayList<String>
        get() = fgStartTexts
    val vpnStartTunCalls = AtomicInteger(0)
    val tunSpecs = CopyOnWriteArrayList<TunSpec>()
    val startedTunSpecs: CopyOnWriteArrayList<TunSpec>
        get() = tunSpecs
    val vpnStopTunCalls = AtomicInteger(0)
    val stopVpnTunCalls: AtomicInteger
        get() = vpnStopTunCalls
    val toasts = CopyOnWriteArrayList<String>()
    val permissionAlerts = CopyOnWriteArrayList<Pair<String, String>>()
    val failureAlerts = CopyOnWriteArrayList<Pair<String, String>>()
    val logs = CopyOnWriteArrayList<String>()
    var simulatedFgStartDelayMs: Long = 0L

    @Volatile
    var scheduledIdleAlarmElapsedMs: Long? = null
    val idleAlarmScheduleCalls = AtomicInteger(0)
    val idleAlarmCancelCalls = AtomicInteger(0)

    @Volatile
    var scheduledBoundaryAlarmWallMs: Long? = null
    val boundaryAlarmScheduleCalls = AtomicInteger(0)
    val boundaryAlarmCancelCalls = AtomicInteger(0)

    var onScheduleIdleAlarm: ((Long) -> Unit)? = null
    var onCancelIdleAlarm: (() -> Unit)? = null
    var onScheduleBoundaryAlarm: ((Long) -> Unit)? = null
    var onCancelBoundaryAlarm: (() -> Unit)? = null

    override fun prepareVpn(): Intent? = onPrepareVpn?.invoke()

    override fun startVpnTun(spec: TunSpec) {
        vpnStartTunCalls.incrementAndGet()
        tunSpecs.add(spec)
        onStartVpnTun?.invoke(spec)
    }

    override fun startVpnTun(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        val metaHook = onStartVpnTunWithMeta
        if (metaHook != null) {
            vpnStartTunCalls.incrementAndGet()
            tunSpecs.add(spec)
            metaHook(spec, activeNetworkNames, activeExitNodeLabel)
        } else {
            startVpnTun(spec)
        }
    }

    override fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        onUpdateVpnNotification?.invoke(displayName, activeNetworkNames, activeExitNodeLabel)
    }

    override fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) {
        val fullHook = onUpdateVpnNotificationFull
        if (fullHook != null) {
            fullHook(
                displayName,
                activeNetworkNames,
                activeExitNodeLabel,
                sessionStartWallClockMs,
                trafficSummary,
            )
        } else {
            updateVpnNotification(displayName, activeNetworkNames, activeExitNodeLabel)
        }
    }

    override fun stopVpnTun() {
        vpnStopTunCalls.incrementAndGet()
        onStopVpnTun?.invoke()
    }

    override fun startForegroundService(text: String) {
        if (simulatedFgStartDelayMs > 0L) Thread.sleep(simulatedFgStartDelayMs)
        fgStartCalls.incrementAndGet()
        fgStartTexts.add(text)
        onForegroundStart?.invoke(text)
    }

    override fun updateForegroundNotification(
        text: String,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) {
        fgUpdateCalls.incrementAndGet()
        fgUpdateTexts.add(text)
        onForegroundUpdate?.invoke(text, sessionStartWallClockMs, trafficSummary)
    }

    override fun stopForegroundService() {
        fgStopCalls.incrementAndGet()
        onForegroundStop?.invoke()
    }

    override fun showToast(message: String) {
        toasts.add(message)
        onShowToast?.invoke(message)
    }

    override fun postVpnPermissionAlert(
        title: String,
        message: String,
    ) {
        permissionAlerts.add(title to message)
        onPermissionAlert?.invoke(title, message)
    }

    override fun postVpnFailureAlert(
        title: String,
        message: String,
    ) {
        failureAlerts.add(title to message)
        onFailureAlert?.invoke(title, message)
    }

    override fun getString(
        resId: Int,
        vararg formatArgs: Any,
    ): String =
        stringFormatter?.invoke(resId, formatArgs)
            ?: if (formatArgs.isEmpty()) "res:$resId" else "res:$resId:${formatArgs.joinToString(",")}"

    override fun currentElapsedRealtimeMs(): Long = elapsedMs.get()

    override fun currentTimeMillis(): Long = wallClockMs.get()

    override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) {
        onScheduleIdleAlarm?.invoke(triggerAtElapsedMs)
        scheduledIdleAlarmElapsedMs = triggerAtElapsedMs
        idleAlarmScheduleCalls.incrementAndGet()
    }

    override fun cancelIdleSleepAlarm() {
        onCancelIdleAlarm?.invoke()
        scheduledIdleAlarmElapsedMs = null
        idleAlarmCancelCalls.incrementAndGet()
    }

    override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) {
        onScheduleBoundaryAlarm?.invoke(triggerAtWallClockMs)
        scheduledBoundaryAlarmWallMs = triggerAtWallClockMs
        boundaryAlarmScheduleCalls.incrementAndGet()
    }

    override fun cancelBoundaryAlarm() {
        onCancelBoundaryAlarm?.invoke()
        scheduledBoundaryAlarmWallMs = null
        boundaryAlarmCancelCalls.incrementAndGet()
    }

    suspend fun fireIdleAlarm(controller: VpnController) {
        scheduledIdleAlarmElapsedMs = null
        controller.onSleepAlarmTriggered(SleepAlarmKind.Idle)
    }

    suspend fun fireBoundaryAlarm(controller: VpnController) {
        scheduledBoundaryAlarmWallMs = null
        controller.onSleepAlarmTriggered(SleepAlarmKind.ScheduleBoundary)
    }

    override fun logD(
        tag: String,
        msg: String,
    ) {
        logs.add(msg)
    }

    override fun logI(
        tag: String,
        msg: String,
    ) {
        logs.add(msg)
    }

    override fun logW(
        tag: String,
        msg: String,
    ) {
        logs.add(msg)
    }

    override fun logE(
        tag: String,
        msg: String,
        throwable: Throwable?,
    ) {
        logs.add(msg)
    }
}

internal open class FakeNativeEngineBridge(
    private val onRunNetworkInstance: ((String) -> Int)? = null,
    private val onRetainNetworkInstance: ((Array<String>?) -> Int)? = null,
    private val onCollectNetworkInfos: ((Int) -> String?)? = null,
    private val onGetLastError: (() -> String?)? = null,
) : NativeEngineBridge {
    val runCalls = AtomicInteger(0)
    val retainCalls = AtomicInteger(0)
    val stopAllCalls = AtomicInteger(0)

    override fun runNetworkInstance(config: String): Int {
        runCalls.incrementAndGet()
        return onRunNetworkInstance?.invoke(config) ?: 0
    }

    override fun retainNetworkInstance(instanceNames: Array<String>?): Int {
        retainCalls.incrementAndGet()
        if (instanceNames == null) {
            stopAllCalls.incrementAndGet()
        }
        return onRetainNetworkInstance?.invoke(instanceNames) ?: 0
    }

    override fun collectNetworkInfos(maxLength: Int): String? = onCollectNetworkInfos?.invoke(maxLength)

    override fun getLastError(): String? = onGetLastError?.invoke()
}

internal open class FakeMulticastLockHandle(
    private val onAcquire: (() -> Unit)? = null,
    private val onRelease: (() -> Unit)? = null,
    private val isHeldProvider: (() -> Boolean)? = null,
) : NetworkConnectivityMonitor.MulticastLockHandle {
    @Volatile
    private var held: Boolean = false

    override val isHeld: Boolean
        get() = isHeldProvider?.invoke() ?: held

    override fun acquire() {
        onAcquire?.invoke()
        held = true
    }

    override fun release() {
        onRelease?.invoke()
        held = false
    }
}

internal open class FakeConnectivitySystemBridge(
    private val hasPhysicalNetworkProvider: () -> Boolean = { true },
    private val hasValidatedInternetProvider: () -> Boolean = hasPhysicalNetworkProvider,
    private val isScreenInteractiveProvider: () -> Boolean = { true },
    private val multicastLock: NetworkConnectivityMonitor.MulticastLockHandle = FakeMulticastLockHandle(),
    private val onQuerySystemConnectivity: (() -> Unit)? = null,
    private val onRegisterNetworkCallback: ((ConnectivityManager.NetworkCallback) -> Unit)? = null,
    private val onUnregisterNetworkCallback: ((ConnectivityManager.NetworkCallback) -> Unit)? = null,
) : NetworkConnectivityMonitor.SystemBridge {
    override fun querySystemConnectivity(): NetworkConnectivityMonitor.ConnectivitySnapshot {
        onQuerySystemConnectivity?.invoke()
        return NetworkConnectivityMonitor.ConnectivitySnapshot(
            hasPhysicalNetwork = hasPhysicalNetworkProvider(),
            hasValidatedInternet = hasValidatedInternetProvider(),
        )
    }

    override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
        onRegisterNetworkCallback?.invoke(callback)
    }

    override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
        onUnregisterNetworkCallback?.invoke(callback)
    }

    override fun isScreenInteractive(): Boolean = isScreenInteractiveProvider()

    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = multicastLock
}

internal open class FakeVpnServiceActions(
    private val onStartVpn: ((Context, TunSpec) -> Unit)? = null,
    private val onStartVpnWithMeta: ((Context, TunSpec, List<String>, String?) -> Unit)? = null,
    private val onUpdateVpnNotification: ((Context, String, List<String>, String?) -> Unit)? = null,
    private val onStopTun: ((Context) -> Unit)? = null,
    private val onStartForeground: ((Context, String) -> Unit)? = null,
    private val onStopForeground: ((Context) -> Unit)? = null,
) : VpnServiceActions {
    override fun startVpn(
        context: Context,
        spec: TunSpec,
    ) {
        onStartVpn?.invoke(context, spec)
    }

    override fun startVpn(
        context: Context,
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        val metaHook = onStartVpnWithMeta
        if (metaHook != null) {
            metaHook(context, spec, activeNetworkNames, activeExitNodeLabel)
        } else {
            startVpn(context, spec)
        }
    }

    override fun updateVpnNotification(
        context: Context,
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        onUpdateVpnNotification?.invoke(context, displayName, activeNetworkNames, activeExitNodeLabel)
    }

    override fun stopTun(context: Context) {
        onStopTun?.invoke(context)
    }

    override fun startForeground(
        context: Context,
        text: String,
    ) {
        onStartForeground?.invoke(context, text)
    }

    override fun stopForeground(context: Context) {
        onStopForeground?.invoke(context)
    }
}
