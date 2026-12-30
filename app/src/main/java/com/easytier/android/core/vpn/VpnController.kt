package com.easytier.android.core.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.easytier.android.R
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.isLocalAddress
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.NetworksSource
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.data.store.SettingsSource
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 服务（引擎 + TUN）显式生命周期状态，作为控制器与各 UI 页面的单一事实来源。
 */
enum class ServiceLifecycleState {
    /** 服务已停止，无活跃引擎实例或保活恢复任务。 */
    Stopped,

    /** 服务正在启动或等待首个实例进入运行态。 */
    Starting,

    /** 至少一个受管实例已进入运行态。 */
    Running,

    /** 服务处于开启/持久恢复态，但所需物理底层网络不可用。 */
    Offline,
}

/**
 * 通知栏「重新连接」的执行结果，用于让前台服务在每条退出路径上都能恢复准确的通知状态。
 */
sealed interface ReconnectOutcome {
    /** 至少一个运行中网络实例已重启并刷新通知。 */
    data object Reconnected : ReconnectOutcome

    /** 已有重连批处理正在进行中，本次请求已忽略。 */
    data object AlreadyInFlight : ReconnectOutcome

    /** 服务未运行或当前处于休眠态（或在重连过程中切换了生命周期纪元）。 */
    data object SkippedInactiveOrSleeping : ReconnectOutcome

    /** 服务处于活跃态，但当前没有运行中的网络实例可供重连。 */
    data object NoRunningNetworks : ReconnectOutcome

    /** 尝试重启运行中网络实例，但没有任何实例成功重启。 */
    data object Failed : ReconnectOutcome
}

/**
 * 快捷设置磁贴所需的运行时上下文快照：封装服务生命周期状态、休眠状态、已排序的活跃网络显示名，
 * 以及当前生效的出口节点标签（若存在）。
 */
data class TileRuntimeContext(
    val lifecycleState: ServiceLifecycleState = ServiceLifecycleState.Stopped,
    val isSleeping: Boolean = false,
    val activeNetworkNames: List<String> = emptyList(),
    val activeExitNodeLabel: String? = null,
) {
    val isServiceActive: Boolean
        get() = lifecycleState != ServiceLifecycleState.Stopped
}

internal interface VpnServiceActions {
    fun startVpn(
        context: Context,
        spec: TunSpec,
    )

    fun startVpn(
        context: Context,
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String? = null,
    ) = startVpn(context, spec)

    fun startVpn(
        context: Context,
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = startVpn(context, spec, activeNetworkNames, activeExitNodeLabel)

    fun updateVpnNotification(
        context: Context,
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String? = null,
    ) = Unit

    fun updateVpnNotification(
        context: Context,
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = updateVpnNotification(context, displayName, activeNetworkNames, activeExitNodeLabel)

    fun stopTun(context: Context)

    fun startForeground(
        context: Context,
        text: String,
    )

    fun startForeground(
        context: Context,
        text: String,
        sessionStartWallClockMs: Long?,
    ) = startForeground(context, text)

    fun updateForegroundNotification(
        context: Context,
        text: String,
        sessionStartWallClockMs: Long? = null,
        trafficSummary: String? = null,
    ) = startForeground(context, text, sessionStartWallClockMs)

    fun stopForeground(context: Context)
}

private object DefaultVpnServiceActions : VpnServiceActions {
    override fun startVpn(
        context: Context,
        spec: TunSpec,
    ) = EasyTierVpnService.start(context, spec)

    override fun startVpn(
        context: Context,
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) = EasyTierVpnService.start(context, spec, activeNetworkNames, activeExitNodeLabel)

    override fun startVpn(
        context: Context,
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = EasyTierVpnService.start(
        context = context,
        spec = spec,
        activeNetworkNames = activeNetworkNames,
        exitNodeLabel = activeExitNodeLabel,
        sessionStartWallClockMs = sessionStartWallClockMs,
        trafficSummary = trafficSummary,
    )

    override fun updateVpnNotification(
        context: Context,
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) = EasyTierVpnService.updateNotification(context, displayName, activeNetworkNames, activeExitNodeLabel)

    override fun updateVpnNotification(
        context: Context,
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = EasyTierVpnService.updateNotification(
        context = context,
        displayName = displayName,
        activeNetworkNames = activeNetworkNames,
        exitNodeLabel = activeExitNodeLabel,
        sessionStartWallClockMs = sessionStartWallClockMs,
        trafficSummary = trafficSummary,
    )

    override fun stopTun(context: Context) = EasyTierVpnService.stopTun(context)

    override fun startForeground(
        context: Context,
        text: String,
    ) = EasyTierForegroundService.start(context, text)

    override fun startForeground(
        context: Context,
        text: String,
        sessionStartWallClockMs: Long?,
    ) = EasyTierForegroundService.start(context, text, sessionStartWallClockMs = sessionStartWallClockMs)

    override fun updateForegroundNotification(
        context: Context,
        text: String,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = EasyTierForegroundService.updateNotification(
        context = context,
        text = text,
        sessionStartWallClockMs = sessionStartWallClockMs,
        trafficSummary = trafficSummary,
    )

    override fun stopForeground(context: Context) = EasyTierForegroundService.stop(context)
}

/**
 * 休眠闹钟调度抽象：分别管理空闲休眠倒计时（ELAPSED_REALTIME_WAKEUP）与
 * 生效时段边界（RTC_WAKEUP）闹钟，供 [VpnController] 在 Doze 期间可靠唤醒并可在 JVM 单元测试中替换。
 */
internal interface SleepAlarmScheduler {
    fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long)

    fun cancelIdleSleepAlarm()

    fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long)

    fun cancelBoundaryAlarm()
}

/** 应用更新替换（MY_PACKAGE_REPLACED）后服务恢复结果。 */
enum class PackageReplaceRecoveryOutcome {
    /** 服务已在运行，幂等跳过。 */
    AlreadyRunning,

    /** 更新前未处于期望运行状态，有意跳过。 */
    SkippedNotDesired,

    /** 未勾选任何启用网络，有意跳过。 */
    SkippedNoEnabledNetworks,

    /** 需要 VPN 权限但当前未授权，已发送可操作授权提醒通知。 */
    PermissionRequired,

    /** 服务已恢复进入运行/待恢复态。 */
    Recovered,

    /** 恢复启动失败，已通过告警通知提示用户。 */
    Failed,
}

/**
 * 控制器侧平台副作用抽象（VPN 服务、前台保活服务、Toast、告警通知、字符串、时钟、休眠闹钟与日志）。
 * 生产环境默认使用 [AndroidVpnPlatformBridge]，JVM 单元测试可注入计数桩而无需 Android 框架或原生库。
 */
internal interface VpnPlatformBridge : SleepAlarmScheduler {
    fun prepareVpn(): Intent?

    fun startVpnTun(spec: TunSpec)

    fun startVpnTun(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String? = null,
    ) = startVpnTun(spec)

    fun startVpnTun(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = startVpnTun(spec, activeNetworkNames, activeExitNodeLabel)

    fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String? = null,
    ) = Unit

    fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) = updateVpnNotification(displayName, activeNetworkNames, activeExitNodeLabel)

    fun stopVpnTun()

    fun startForegroundService(text: String)

    fun startForegroundService(
        text: String,
        sessionStartWallClockMs: Long?,
    ) = startForegroundService(text)

    fun updateForegroundNotification(
        text: String,
        sessionStartWallClockMs: Long? = null,
        trafficSummary: String? = null,
    ) = startForegroundService(text, sessionStartWallClockMs)

    fun stopForegroundService()

    fun showToast(message: String)

    fun postVpnPermissionAlert(
        title: String,
        message: String,
    ) = Unit

    fun postVpnFailureAlert(
        title: String,
        message: String,
    ) = Unit

    fun getString(
        resId: Int,
        vararg formatArgs: Any,
    ): String

    fun currentElapsedRealtimeMs(): Long

    fun currentTimeMillis(): Long

    fun logD(
        tag: String,
        msg: String,
    )

    fun logI(
        tag: String,
        msg: String,
    )

    fun logW(
        tag: String,
        msg: String,
    )

    fun logE(
        tag: String,
        msg: String,
        throwable: Throwable? = null,
    )
}

internal class AndroidVpnPlatformBridge(
    private val context: Context,
    private val diagnosticLogStore: DiagnosticLogStore? = null,
    private val sleepAlarmScheduler: SleepAlarmScheduler = AndroidSleepAlarmScheduler(context),
) : VpnPlatformBridge,
    SleepAlarmScheduler by sleepAlarmScheduler {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    override fun prepareVpn(): Intent? = VpnService.prepare(context)

    override fun startVpnTun(spec: TunSpec) {
        EasyTierVpnService.start(context, spec)
    }

    override fun startVpnTun(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        EasyTierVpnService.start(context, spec, activeNetworkNames, activeExitNodeLabel)
    }

    override fun startVpnTun(
        spec: TunSpec,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) {
        EasyTierVpnService.start(
            context = context,
            spec = spec,
            activeNetworkNames = activeNetworkNames,
            exitNodeLabel = activeExitNodeLabel,
            sessionStartWallClockMs = sessionStartWallClockMs,
            trafficSummary = trafficSummary,
        )
    }

    override fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
    ) {
        EasyTierVpnService.updateNotification(context, displayName, activeNetworkNames, activeExitNodeLabel)
    }

    override fun updateVpnNotification(
        displayName: String,
        activeNetworkNames: List<String>,
        activeExitNodeLabel: String?,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) {
        EasyTierVpnService.updateNotification(
            context = context,
            displayName = displayName,
            activeNetworkNames = activeNetworkNames,
            exitNodeLabel = activeExitNodeLabel,
            sessionStartWallClockMs = sessionStartWallClockMs,
            trafficSummary = trafficSummary,
        )
    }

    override fun stopVpnTun() {
        EasyTierVpnService.stopTun(context)
    }

    override fun startForegroundService(text: String) {
        EasyTierForegroundService.start(context, text)
    }

    override fun startForegroundService(
        text: String,
        sessionStartWallClockMs: Long?,
    ) {
        EasyTierForegroundService.start(context, text, sessionStartWallClockMs = sessionStartWallClockMs)
    }

    override fun updateForegroundNotification(
        text: String,
        sessionStartWallClockMs: Long?,
        trafficSummary: String?,
    ) {
        EasyTierForegroundService.updateNotification(
            context = context,
            text = text,
            sessionStartWallClockMs = sessionStartWallClockMs,
            trafficSummary = trafficSummary,
        )
    }

    override fun stopForegroundService() {
        EasyTierForegroundService.stop(context)
    }

    override fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun postVpnPermissionAlert(
        title: String,
        message: String,
    ) {
        VpnAlertNotifications.postPermissionAlert(
            context = context,
            title = title,
            message = message,
            nowElapsedMs = currentElapsedRealtimeMs(),
            onLogWarn = { msg -> logW("VpnAlertNotifications", msg) },
        )
    }

    override fun postVpnFailureAlert(
        title: String,
        message: String,
    ) {
        VpnAlertNotifications.postFailureAlert(
            context = context,
            title = title,
            message = message,
            onLogWarn = { msg -> logW("VpnAlertNotifications", msg) },
        )
    }

    override fun getString(
        resId: Int,
        vararg formatArgs: Any,
    ): String =
        if (formatArgs.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *formatArgs)
        }

    override fun currentElapsedRealtimeMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)

    override fun currentTimeMillis(): Long = System.currentTimeMillis()

    override fun logD(
        tag: String,
        msg: String,
    ) {
        Log.d(tag, msg)
        diagnosticLogStore?.d(tag, msg)
    }

    override fun logI(
        tag: String,
        msg: String,
    ) {
        Log.i(tag, msg)
        diagnosticLogStore?.i(tag, msg)
    }

    override fun logW(
        tag: String,
        msg: String,
    ) {
        Log.w(tag, msg)
        diagnosticLogStore?.w(tag, msg)
    }

    override fun logE(
        tag: String,
        msg: String,
        throwable: Throwable?,
    ) {
        if (throwable != null) Log.e(tag, msg, throwable) else Log.e(tag, msg)
        diagnosticLogStore?.e(tag, msg, throwable)
    }
}

/**
 * 网络 / 服务编排器。
 *
 * 服务与网络解耦：
 * - 网络 = 勾选的配置条目（enabled），只是标记，不代表引擎在跑。
 * - 服务 = 引擎 + 系统 VPN（TUN）。开启服务 = 启动引擎并拉起全部勾选的网络；
 *   没有勾选的网络时报错并不启动。关闭服务 = 停掉引擎与 TUN。
 * - 勾选/取消勾选时同步引擎：服务运行中勾选则启动该实例，取消则停止该实例。
 */
@OptIn(FlowPreview::class)
class VpnController internal constructor(
    private val engine: EasyTierEngine,
    private val settingsSource: SettingsSource,
    private val networksSource: NetworksSource,
    private val platform: VpnPlatformBridge,
    connectivityMonitorFactory: (CoroutineScope, () -> Unit) -> ConnectivityMonitorPort,
    screenSleepMonitorFactory: ((ScreenSleepSnapshot) -> Unit) -> ScreenSleepMonitorPort,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val globalNetReloadDebounceMs: Long = GLOBAL_NET_RELOAD_DEBOUNCE_MS,
    private val connectWatchdogTimeoutMs: Long = CONNECT_WATCHDOG_TIMEOUT_MS,
    private val selfPackageName: String? = null,
    private val startEngineInstance: suspend (SavedNetwork, String, Boolean, Boolean) -> Result<Unit> =
        { net, toml, resetIdleClock, enableFastBootstrap ->
            engine.start(
                network = net,
                toml = toml,
                resetIdleClock = resetIdleClock,
                enableFastBootstrap = enableFastBootstrap,
            )
        },
    private val startEngineBatch: suspend (List<Pair<SavedNetwork, String>>) -> Map<String, Result<Unit>> = { entries ->
        engine.startBatch(entries)
    },
    private val stopEngineInstance: suspend (String) -> Unit = { name -> engine.stop(name) },
    private val stopManyEngineInstances: suspend (Collection<String>) -> Unit = { names ->
        engine.stopMany(names)
    },
    private val stopAllEngineInstances: suspend (() -> Boolean) -> Unit = { shouldProceed ->
        engine.stopAll(shouldProceed = shouldProceed)
    },
    private val failEngineInstance: suspend (String, String, () -> Boolean) -> Unit =
        { networkId, message, shouldProceed ->
            engine.failInstance(networkId, message, shouldProceed = shouldProceed)
        },
    private val restartEngineInstance: suspend (SavedNetwork, String) -> Result<Unit> = { net, toml ->
        engine.restart(net, toml)
    },
) {
    constructor(
        context: Context,
        engine: EasyTierEngine,
        settingsRepository: SettingsRepository,
        networksRepository: NetworksRepository,
        diagnosticLogStore: DiagnosticLogStore? = null,
    ) : this(
        engine = engine,
        settingsSource = settingsRepository,
        networksSource = networksRepository,
        platform = AndroidVpnPlatformBridge(context, diagnosticLogStore),
        connectivityMonitorFactory = { scope, onChanged ->
            NetworkConnectivityMonitor(context, scope, onChanged)
        },
        screenSleepMonitorFactory = { onStateChanged ->
            ScreenSleepMonitor(context, onStateChanged)
        },
        selfPackageName = context.packageName,
    )

    internal constructor(
        context: Context,
        engine: EasyTierEngine,
        settingsFlow: Flow<AppSettings>,
        networksFlow: Flow<List<SavedNetwork>>,
        setServiceDesiredRunning: suspend (Boolean) -> Unit,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        connectivityBridge: NetworkConnectivityMonitor.SystemBridge? = null,
        sleepMonitorFactory: ((Context, (ScreenSleepSnapshot) -> Unit) -> ScreenSleepController) =
            { ctx, onChanged -> ScreenSleepMonitor(ctx, onChanged) },
        serviceActions: VpnServiceActions = DefaultVpnServiceActions,
        startEngineInstance: (suspend (SavedNetwork, String) -> Result<Unit>)? = null,
        stopEngineInstance: suspend (String) -> Unit = { name -> engine.stop(name) },
        stopAllEngineInstances: suspend () -> Unit = { engine.stopAll() },
        stringProvider: (Int) -> String = { resId -> context.getString(resId) },
        restartEngineInstance: suspend (SavedNetwork, String) -> Result<Unit> = { net, toml ->
            engine.restart(net, toml)
        },
    ) : this(
        engine = engine,
        settingsSource =
            object : SettingsSource {
                override val settings: Flow<AppSettings> = settingsFlow

                override suspend fun setServiceDesiredRunning(running: Boolean) {
                    setServiceDesiredRunning(running)
                }
            },
        networksSource =
            object : NetworksSource {
                override val networks: Flow<List<SavedNetwork>> = networksFlow
            },
        platform =
            object : VpnPlatformBridge {
                private val delegate = AndroidVpnPlatformBridge(context)

                override fun prepareVpn(): Intent? = delegate.prepareVpn()

                override fun startVpnTun(spec: TunSpec) = serviceActions.startVpn(context, spec)

                override fun startVpnTun(
                    spec: TunSpec,
                    activeNetworkNames: List<String>,
                    activeExitNodeLabel: String?,
                ) = serviceActions.startVpn(context, spec, activeNetworkNames, activeExitNodeLabel)

                override fun startVpnTun(
                    spec: TunSpec,
                    activeNetworkNames: List<String>,
                    activeExitNodeLabel: String?,
                    sessionStartWallClockMs: Long?,
                    trafficSummary: String?,
                ) = serviceActions.startVpn(
                    context,
                    spec,
                    activeNetworkNames,
                    activeExitNodeLabel,
                    sessionStartWallClockMs,
                    trafficSummary,
                )

                override fun updateVpnNotification(
                    displayName: String,
                    activeNetworkNames: List<String>,
                    activeExitNodeLabel: String?,
                ) = serviceActions.updateVpnNotification(context, displayName, activeNetworkNames, activeExitNodeLabel)

                override fun updateVpnNotification(
                    displayName: String,
                    activeNetworkNames: List<String>,
                    activeExitNodeLabel: String?,
                    sessionStartWallClockMs: Long?,
                    trafficSummary: String?,
                ) = serviceActions.updateVpnNotification(
                    context,
                    displayName,
                    activeNetworkNames,
                    activeExitNodeLabel,
                    sessionStartWallClockMs,
                    trafficSummary,
                )

                override fun stopVpnTun() = serviceActions.stopTun(context)

                override fun startForegroundService(text: String) = serviceActions.startForeground(context, text)

                override fun startForegroundService(
                    text: String,
                    sessionStartWallClockMs: Long?,
                ) = serviceActions.startForeground(context, text, sessionStartWallClockMs)

                override fun updateForegroundNotification(
                    text: String,
                    sessionStartWallClockMs: Long?,
                    trafficSummary: String?,
                ) = serviceActions.updateForegroundNotification(
                    context = context,
                    text = text,
                    sessionStartWallClockMs = sessionStartWallClockMs,
                    trafficSummary = trafficSummary,
                )

                override fun stopForegroundService() = serviceActions.stopForeground(context)

                override fun showToast(message: String) = delegate.showToast(message)

                override fun postVpnPermissionAlert(
                    title: String,
                    message: String,
                ) = delegate.postVpnPermissionAlert(title, message)

                override fun postVpnFailureAlert(
                    title: String,
                    message: String,
                ) = delegate.postVpnFailureAlert(title, message)

                override fun getString(
                    resId: Int,
                    vararg formatArgs: Any,
                ): String {
                    val template = stringProvider(resId)
                    return if (formatArgs.isEmpty()) template else String.format(template, *formatArgs)
                }

                override fun currentElapsedRealtimeMs(): Long = delegate.currentElapsedRealtimeMs()

                override fun currentTimeMillis(): Long = delegate.currentTimeMillis()

                override fun scheduleIdleSleepAlarm(triggerAtElapsedMs: Long) = delegate.scheduleIdleSleepAlarm(triggerAtElapsedMs)

                override fun cancelIdleSleepAlarm() = delegate.cancelIdleSleepAlarm()

                override fun scheduleBoundaryAlarm(triggerAtWallClockMs: Long) = delegate.scheduleBoundaryAlarm(triggerAtWallClockMs)

                override fun cancelBoundaryAlarm() = delegate.cancelBoundaryAlarm()

                override fun logD(
                    tag: String,
                    msg: String,
                ) = delegate.logD(tag, msg)

                override fun logI(
                    tag: String,
                    msg: String,
                ) = delegate.logI(tag, msg)

                override fun logW(
                    tag: String,
                    msg: String,
                ) = delegate.logW(tag, msg)

                override fun logE(
                    tag: String,
                    msg: String,
                    throwable: Throwable?,
                ) = delegate.logE(tag, msg, throwable)
            },
        connectivityMonitorFactory = { scope, onChanged ->
            if (connectivityBridge != null) {
                NetworkConnectivityMonitor(
                    scope = scope,
                    onPhysicalNetworkChanged = onChanged,
                    bridge = connectivityBridge,
                )
            } else {
                NetworkConnectivityMonitor(
                    context = context,
                    scope = scope,
                    onPhysicalNetworkChanged = onChanged,
                )
            }
        },
        screenSleepMonitorFactory = { onStateChanged ->
            sleepMonitorFactory(context, onStateChanged)
        },
        dispatcher = ioDispatcher,
        selfPackageName = context.packageName,
        startEngineInstance = { net, toml, resetIdleClock, enableFastBootstrap ->
            if (startEngineInstance != null) {
                startEngineInstance(net, toml)
            } else {
                engine.start(
                    network = net,
                    toml = toml,
                    resetIdleClock = resetIdleClock,
                    enableFastBootstrap = enableFastBootstrap,
                )
            }
        },
        startEngineBatch = { entries ->
            if (startEngineInstance != null) {
                entries.associate { (net, toml) ->
                    net.id to startEngineInstance(net, toml)
                }
            } else {
                engine.startBatch(entries)
            }
        },
        stopEngineInstance = stopEngineInstance,
        stopManyEngineInstances = { names ->
            names.forEach { stopEngineInstance(it) }
        },
        stopAllEngineInstances = { shouldProceed ->
            if (shouldProceed()) {
                stopAllEngineInstances()
            }
        },
        restartEngineInstance = restartEngineInstance,
    )

    private val exceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            platform.logE(TAG, "VpnController 后台协程异常", throwable)
        }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + exceptionHandler)

    /** 单调递增的生命周期纪元：防止快速开关时旧停止协程撕毁新启动，或延迟休眠清理误杀后续唤醒实例。 */
    private val lifecycleEpoch = AtomicLong(0L)

    private val _lifecycleState = MutableStateFlow(ServiceLifecycleState.Stopped)

    /** 服务显式生命周期状态（Stopped / Starting / Running / Offline），控制器与 UI 的单一事实来源。 */
    val lifecycleState: StateFlow<ServiceLifecycleState> = _lifecycleState.asStateFlow()

    private val _serviceRunning = MutableStateFlow(false)

    /** 派生布尔状态（非 [ServiceLifecycleState.Stopped] 即为 true），兼容开机恢复、休眠监听与快捷磁贴等调用方。 */
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _tileRuntimeContext = MutableStateFlow(TileRuntimeContext())

    /** 快捷设置磁贴消费的运行时状态快照（生命周期、已排序活跃网络名与出口节点标签）。 */
    val tileRuntimeContext: StateFlow<TileRuntimeContext> = _tileRuntimeContext.asStateFlow()

    internal val remoteExitNodeScanCount = AtomicInteger(0)
    internal val tileRuntimeContextPublishCount = AtomicInteger(0)

    private fun isServiceActive(): Boolean = _lifecycleState.value != ServiceLifecycleState.Stopped

    private fun publishTileRuntimeContext(states: Map<String, InstanceState> = engine.states.value) {
        publishTileRuntimeContext(
            states = states,
            hasResolvedExitNodeLabel = false,
            resolvedExitNodeLabel = null,
        )
    }

    private fun publishTileRuntimeContext(
        states: Map<String, InstanceState>,
        resolvedExitNodeLabel: String?,
    ) {
        publishTileRuntimeContext(
            states = states,
            hasResolvedExitNodeLabel = true,
            resolvedExitNodeLabel = resolvedExitNodeLabel,
        )
    }

    private fun publishTileRuntimeContext(
        states: Map<String, InstanceState>,
        hasResolvedExitNodeLabel: Boolean,
        resolvedExitNodeLabel: String?,
    ) {
        tileRuntimeContextPublishCount.incrementAndGet()
        val state = _lifecycleState.value
        if (state == ServiceLifecycleState.Stopped) {
            _tileRuntimeContext.value = TileRuntimeContext()
            return
        }
        val sleeping = _isSleeping.value
        val activeNames = activeVpnNetworkNamesLocked()
        val exitNodeLabel =
            if (vpnEnabled && activeTunOwner != null && !sleeping) {
                if (hasResolvedExitNodeLabel) {
                    resolvedExitNodeLabel
                } else {
                    resolveActiveExitNodeLabel(states)
                }
            } else {
                null
            }
        _tileRuntimeContext.value =
            TileRuntimeContext(
                lifecycleState = state,
                isSleeping = sleeping,
                activeNetworkNames = activeNames,
                activeExitNodeLabel = exitNodeLabel,
            )
    }

    private fun setLifecycleState(
        state: ServiceLifecycleState,
        states: Map<String, InstanceState> = engine.states.value,
        hasResolvedExitNodeLabel: Boolean = false,
        resolvedExitNodeLabel: String? = null,
    ) {
        if (state == ServiceLifecycleState.Running) {
            ensureSessionStartWallClockMsLocked()
        }
        _lifecycleState.value = state
        _serviceRunning.value = state != ServiceLifecycleState.Stopped
        publishTileRuntimeContext(
            states = states,
            hasResolvedExitNodeLabel = hasResolvedExitNodeLabel,
            resolvedExitNodeLabel = resolvedExitNodeLabel,
        )
    }

    /**
     * 根据当前控制器与引擎状态收敛 [lifecycleState]（调用方需持有 [startMutex]）。
     * 处于 [ServiceLifecycleState.Stopped] 或休眠态时不由此方法改写状态。
     */
    private fun reconcileLifecycleStateLocked(
        states: Map<String, InstanceState> = engine.states.value,
        tileContextUpToDate: Boolean = false,
        hasResolvedExitNodeLabel: Boolean = false,
        resolvedExitNodeLabel: String? = null,
    ) {
        if (_lifecycleState.value == ServiceLifecycleState.Stopped || _isSleeping.value) return

        val hasRunningInstance =
            runningConfigs.keys.any { name ->
                states[name] is InstanceState.Running
            }
        val offlineWaiting = offlineWaitJob?.isActive == true
        val physicalOnline = connectivityMonitor.hasPhysicalNetwork.value
        val requiresPhysical = requiresPhysicalNetworkConfigs(runningConfigs.values)

        val next =
            when {
                !physicalOnline && (offlineWaiting || requiresPhysical || recoveryJobs.isNotEmpty()) -> {
                    ServiceLifecycleState.Offline
                }

                hasRunningInstance -> {
                    ServiceLifecycleState.Running
                }

                else -> {
                    ServiceLifecycleState.Starting
                }
            }
        if (next == _lifecycleState.value && tileContextUpToDate && _tileRuntimeContext.value.lifecycleState == next) {
            return
        }
        setLifecycleState(
            state = next,
            states = states,
            hasResolvedExitNodeLabel = hasResolvedExitNodeLabel,
            resolvedExitNodeLabel = resolvedExitNodeLabel,
        )
    }

    private val _isSleeping = MutableStateFlow(false)

    /** 是否处于无流量空闲休眠状态（核心已暂停，亮屏或走出时段后自动恢复）。 */
    val isSleeping: StateFlow<Boolean> = _isSleeping.asStateFlow()

    internal val sleepAlarmLock = Any()
    private val sleepAlarmIpcMutex = Mutex()
    private val sleepEvalMutex = Mutex()
    private val screenSleepEvents = Channel<ScreenSleepSnapshot>(Channel.UNLIMITED)

    private class SleepAlarmSlotState {
        var generation: Long = 0L
        var platformSyncedGeneration: Long = 0L
        var platformArmed: Boolean = false

        @Volatile
        var deadlineMs: Long = 0L

        fun clearLocked(extraDirty: Boolean = false): Boolean {
            val hadPendingOrArmed =
                deadlineMs != 0L ||
                    extraDirty ||
                    platformArmed ||
                    platformSyncedGeneration != generation
            deadlineMs = 0L
            if (hadPendingOrArmed) {
                generation++
            }
            return hadPendingOrArmed
        }
    }

    private val idleSleepAlarmState = SleepAlarmSlotState()
    private val boundarySleepAlarmState = SleepAlarmSlotState()

    private data class PendingAlarmCancels(
        val cancelIdle: Boolean,
        val cancelBoundary: Boolean,
    )

    private data class ServiceTeardownPlan(
        val epoch: Long,
        val pendingAlarmCancels: PendingAlarmCancels,
        val clearDesiredRunning: Boolean,
        val stopEngine: Boolean,
    )

    private data class AlarmSyncSnapshot(
        val generation: Long,
        val deadlineMs: Long,
        val platformArmed: Boolean,
    )

    @Volatile
    private var sleepScheduleKey: Pair<Int, Int>? = null

    private val _serviceErrors = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** 服务或实例启动/运行异常事件流，供 UI 提示而非静默吞错。 */
    val serviceErrors: SharedFlow<String> = _serviceErrors.asSharedFlow()

    @Volatile
    private var notifyBackgroundErrors = true

    @Volatile
    private var notifyBackgroundErrorAlert = false

    private val serviceErrorSeq = AtomicLong(0L)

    /** 已启动实例的原始条目（networkId -> SavedNetwork，用于全局 SOCKS5 / DNS 变更时平滑热重载）。 */
    private val runningNetworks = ConcurrentHashMap<String, SavedNetwork>()

    /** 已启动实例的运行时配置（networkId -> config），用于判断编辑后是否需要重启、以及端口占用避让。 */
    private val runningConfigs = ConcurrentHashMap<String, NetworkConfig>()

    /** 运行时实例的用户可读显示名（networkId -> networkName），确保日志与通知不暴露原始 UUID。 */
    private val displayNames = ConcurrentHashMap<String, String>()

    private fun displayNameFor(networkId: String): String =
        displayNames[networkId]?.takeIf { it.isNotBlank() }
            ?: runningNetworks[networkId]?.config?.networkName?.takeIf { it.isNotBlank() }
            ?: runningConfigs[networkId]?.networkName?.takeIf { it.isNotBlank() }
            ?: networkId

    private fun runningDisplayNames(): List<String> = runningConfigs.keys.map(::displayNameFor)

    /** 已下发给系统 VPN 的 TUN 规格快照：用于无锁幂等比对，仅在 IP/路由/MTU 变化时热更新。 */
    private val establishedTunSpecs = ConcurrentHashMap<String, TunSpec>()

    /** 当前持有系统唯一活动 TUN 接口的实例名（多网络并发时用于停止后接管）。 */
    @Volatile
    private var activeTunOwner: String? = null

    /** 最近一次同步到 VPN 前台通知的生效出口节点标签，用于在拓扑变化时按需刷新通知。 */
    @Volatile
    private var lastNotifiedExitNodeLabel: String? = null

    @Volatile
    private var lastNotifiedNoTunText: String? = null

    /** 当前活跃会话（VPN 或仅引擎模式）的开始墙钟时间戳，用于通知栏计时器。 */
    @Volatile
    private var sessionStartWallClockMs: Long? = null

    /** 最近一次同步到通知栏的节流流量摘要。 */
    @Volatile
    private var lastNotifiedTrafficSummary: String? = null

    /** 避免通知栏快速连点「重新连接」导致并发重连。 */
    private val reconnectInFlight = AtomicBoolean(false)

    internal fun currentSessionStartWallClockMs(): Long? = sessionStartWallClockMs

    private fun ensureSessionStartWallClockMsLocked(): Long =
        sessionStartWallClockMs ?: platform.currentTimeMillis().also { sessionStartWallClockMs = it }

    /** 进行中的批量网络同步计数：避免 [syncNetworksBatch] 期间拓扑回调抢先触发多余的无 TUN 前台通知刷新。 */
    private val activeBatchSyncCount = AtomicInteger(0)

    /** 上次规划 TUN 的拓扑输入快照：避免 2s 流量计数刷新时反复执行 [TunRoutePlanner.plan]。 */
    private val lastTunPlanInputs = ConcurrentHashMap<String, TunPlanInputSnapshot>()

    /** 首轮连接超时看门狗：避免断网或服务器不可达时长期假阳性停留在「运行中」。 */
    private val connectWatchdogJobs = ConcurrentHashMap<String, Job>()

    /** 实例异常/断网自动恢复协程与退避计数。 */
    private val recoveryJobs = ConcurrentHashMap<String, Job>()
    private val recoveryAttempts = ConcurrentHashMap<String, Int>()
    private var offlineWaitJob: Job? = null

    /** 是否处于持久自动恢复模式（开机自启 / Always-on / 建连成功后的运行态）。 */
    @Volatile
    private var autoRecoverMode = false

    /** 保持唤醒状态与休眠前网络快照。 */
    private val sleepingNetworks = ConcurrentHashMap<String, SavedNetwork>()

    @Volatile
    private var keepAwakeHoldActive = false

    @Volatile
    private var keepAwakeReleasedAtMs = 0L

    private data class ScreenSleepOptions(
        val idleSleepMinutes: Int = 10,
        val scheduleEnabled: Boolean = false,
        val scheduleStartMinutes: Int = 23 * 60,
        val scheduleEndMinutes: Int = 7 * 60,
        val keepAwakeWhileCharging: Boolean = true,
        val keepAwakeOnWirelessDebugging: Boolean = false,
    )

    @Volatile
    private var sleepOptions = ScreenSleepOptions()

    /** 亮屏、充电、无线调试与时间状态监听（用于按设置自动暂停/恢复核心以降低待机耗电）。 */
    private val screenSleepMonitor: ScreenSleepMonitorPort =
        screenSleepMonitorFactory { state ->
            screenSleepEvents.trySend(state)
        }

    /** 串行化启动与 TUN 建立：避免并发读到彼此注册前的旧快照。 */
    private val startMutex = Mutex()

    /** 单调递增的单网络操作序号（仅在 [startMutex] 内更新），防止旧的慢速启动覆盖更新的停止或配置变更。 */
    private var networkOpSequence = 0L
    private val networkOpGenerations = ConcurrentHashMap<String, Long>()
    private val inFlightStartGenerations = HashMap<String, Long>()
    private val inFlightPlannedConfigs = HashMap<String, NetworkConfig>()

    private fun nextNetworkOpGenerationLocked(networkId: String): Long {
        val next = ++networkOpSequence
        networkOpGenerations[networkId] = next
        return next
    }

    private fun occupiedConfigsForPortAvoidanceLocked(): Map<String, NetworkConfig> {
        if (inFlightPlannedConfigs.isEmpty()) return runningConfigs
        return LinkedHashMap<String, NetworkConfig>(runningConfigs.size + inFlightPlannedConfigs.size).apply {
            putAll(runningConfigs)
            putAll(inFlightPlannedConfigs)
        }
    }

    /** 设置页「启动 VPN」开关缓存：关闭时不建立/保持 TUN，仅跑引擎。 */
    @Volatile
    private var vpnEnabled = true

    /** 物理网络切换感知与低功耗 Wi-Fi 组播脉冲调度。 */
    internal val connectivityMonitor: ConnectivityMonitorPort =
        connectivityMonitorFactory(
            scope,
            { engine.onPhysicalNetworkChanged() },
        )

    /** 当前物理底层网络是否可用（用于 UI 离线状态提示，避免假阳性显示正常）。 */
    val isNetworkAvailable: StateFlow<Boolean> = connectivityMonitor.hasPhysicalNetwork

    private var offlineAlertJob: Job? = null

    private data class GlobalNetOptions(
        val enableSocks5: Boolean,
        val socks5Port: Int,
        val dnsServers: List<String>,
        val customHosts: List<String>,
    )

    internal data class SplitTunnelOptions(
        val mode: SplitTunnelMode = SplitTunnelMode.Off,
        val apps: Set<String> = emptySet(),
    )

    @Volatile
    private var splitTunnelOptions = SplitTunnelOptions()

    @Volatile
    private var allowLanAccess = false

    /** 是否需要用户授权 VPN（返回非 null 的 Intent 需交给 Activity 发起）。 */
    fun needsPermission(): Intent? = platform.prepareVpn()

    /** 应用回到前台时：若处于自动休眠则立即恢复；若服务在跑则触发一次轻量 Wi-Fi 局域网组播发现脉冲。 */
    fun onAppForeground() {
        if (!_serviceRunning.value) return
        if (_isSleeping.value) {
            scope.launch {
                cancelIdleSleepAlarm()
                exitSleep()
            }
        } else {
            scope.launch {
                if (_serviceRunning.value && !_isSleeping.value) {
                    connectivityMonitor.triggerDiscoveryBurst()
                }
            }
        }
    }

    init {
        scope.launch {
            for (state in screenSleepEvents) {
                engine.setScreenInteractive(state.screenInteractive)
                if (!state.screenInteractive) {
                    connectivityMonitor.cancelDiscoveryBurst()
                }
                if (state.isUserEngaged && _isSleeping.value) {
                    cancelIdleSleepAlarm()
                    scope.launch { exitSleep() }
                } else {
                    evaluateScreenSleepState()
                }
            }
        }
        scope.launch {
            var prevVpnEnabled: Boolean? = null
            var prevSleepOptions: ScreenSleepOptions? = null
            var prevGlobalNetOptions: GlobalNetOptions? = null
            var prevSplitTunnelOptions: SplitTunnelOptions? = null
            var prevAllowLanAccess: Boolean? = null
            var globalNetReloadJob: Job? = null
            val socks5ChangeSeq = AtomicLong(0L)
            val completedSocks5Seq = AtomicLong(0L)
            var tunPolicyReloadJob: Job? = null
            settingsSource.settings.collect { settings ->
                // VPN 开关变化实时生效：关闭即拆 TUN；开启且服务运行中则补建
                val enabled = settings.enableVpn
                if (enabled != prevVpnEnabled) {
                    prevVpnEnabled = enabled
                    vpnEnabled = enabled
                    startMutex.withLock {
                        if (_isSleeping.value) return@withLock
                        if (!enabled) {
                            establishedTunSpecs.clear()
                            activeTunOwner = null
                            lastNotifiedExitNodeLabel = null
                            platform.stopVpnTun()
                            if (_serviceRunning.value) {
                                val text = currentNoTunNotificationText()
                                lastNotifiedNoTunText = text
                                val startMs = if (runningConfigs.isNotEmpty()) ensureSessionStartWallClockMsLocked() else null
                                platform.startForegroundService(text, startMs)
                            }
                            publishTileRuntimeContext()
                        } else if (_serviceRunning.value) {
                            lastNotifiedNoTunText = null
                            engine.states.value.forEach { (name, state) ->
                                (state as? InstanceState.Running)?.info?.let { reconcileTunLocked(name, it) }
                            }
                            if (establishedTunSpecs.isEmpty() && runningConfigs.isNotEmpty()) {
                                platform.startForegroundService(
                                    platform.getString(R.string.vpn_state_starting),
                                )
                            } else if (establishedTunSpecs.isNotEmpty()) {
                                platform.stopForegroundService()
                            }
                        }
                    }
                }
                // 分应用代理或局域网直连设置变更时防抖热重建 TUN（不重启 Rust 核心实例）
                val splitTunnel =
                    SplitTunnelOptions(
                        mode = settings.splitTunnelMode,
                        apps = settings.splitTunnelApps,
                    )
                val lanAccess = settings.allowLanAccess
                if (prevSplitTunnelOptions == null || prevAllowLanAccess == null) {
                    prevSplitTunnelOptions = splitTunnel
                    prevAllowLanAccess = lanAccess
                    val changedFromDefault = splitTunnelOptions != splitTunnel || allowLanAccess != lanAccess
                    splitTunnelOptions = splitTunnel
                    allowLanAccess = lanAccess
                    if (changedFromDefault) {
                        invalidateInheritingTunPlanInputs()
                        if (_serviceRunning.value && !_isSleeping.value && vpnEnabled && establishedTunSpecs.isNotEmpty()) {
                            startMutex.withLock {
                                if (_serviceRunning.value && !_isSleeping.value && vpnEnabled) {
                                    engine.states.value.forEach { (name, state) ->
                                        if (runningNetworks[name]?.splitTunnelOverride == null) {
                                            (state as? InstanceState.Running)?.info?.let { reconcileTunLocked(name, it) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (splitTunnel != prevSplitTunnelOptions || lanAccess != prevAllowLanAccess) {
                    val lanChanged = lanAccess != prevAllowLanAccess
                    prevSplitTunnelOptions = splitTunnel
                    prevAllowLanAccess = lanAccess
                    splitTunnelOptions = splitTunnel
                    allowLanAccess = lanAccess
                    if (lanChanged) {
                        lastTunPlanInputs.clear()
                    } else {
                        invalidateInheritingTunPlanInputs()
                    }
                    tunPolicyReloadJob?.cancel()
                    tunPolicyReloadJob =
                        scope.launch {
                            delay(globalNetReloadDebounceMs)
                            if (!_serviceRunning.value || _isSleeping.value || !vpnEnabled) return@launch
                            startMutex.withLock {
                                if (!_serviceRunning.value || _isSleeping.value || !vpnEnabled) return@withLock
                                engine.states.value.forEach { (name, state) ->
                                    if (lanChanged || runningNetworks[name]?.splitTunnelOverride == null) {
                                        (state as? InstanceState.Running)?.info?.let { reconcileTunLocked(name, it) }
                                    }
                                }
                            }
                        }
                }
                // 休眠选项变更时立即重新评估（关闭开关、走出定时窗口或插电时若正在休眠则立刻唤醒）
                val opts =
                    ScreenSleepOptions(
                        idleSleepMinutes = settings.idleSleepMinutes,
                        scheduleEnabled = settings.sleepScheduleEnabled,
                        scheduleStartMinutes = settings.sleepScheduleStartMinutes,
                        scheduleEndMinutes = settings.sleepScheduleEndMinutes,
                        keepAwakeWhileCharging = settings.keepAwakeWhileCharging,
                        keepAwakeOnWirelessDebugging = settings.keepAwakeOnWirelessDebugging,
                    )
                if (opts != prevSleepOptions) {
                    prevSleepOptions = opts
                    sleepOptions = opts
                    evaluateScreenSleepState()
                }
                // 全局 SOCKS5 / DNS 上游在服务运行中修改时防抖同步到运行实例，避免手工重启
                val globalNet =
                    GlobalNetOptions(
                        enableSocks5 = settings.enableSocks5,
                        socks5Port = settings.socks5Port,
                        dnsServers = settings.dnsServers,
                        customHosts = settings.customHosts,
                    )
                val prevGlobal = prevGlobalNetOptions
                if (prevGlobal == null) {
                    prevGlobalNetOptions = globalNet
                } else if (globalNet != prevGlobal) {
                    val socks5Changed =
                        globalNet.enableSocks5 != prevGlobal.enableSocks5 ||
                            globalNet.socks5Port != prevGlobal.socks5Port
                    if (socks5Changed) {
                        socks5ChangeSeq.incrementAndGet()
                    }
                    prevGlobalNetOptions = globalNet
                    globalNetReloadJob?.cancel()
                    globalNetReloadJob =
                        scope.launch {
                            delay(globalNetReloadDebounceMs)
                            val targetSocks5Seq = socks5ChangeSeq.get()
                            val reloadAll = targetSocks5Seq > completedSocks5Seq.get()
                            if (!_serviceRunning.value || _isSleeping.value) {
                                completedSocks5Seq.updateAndGet { maxOf(it, targetSocks5Seq) }
                                return@launch
                            }
                            val reloadPlan =
                                startMutex.withLock {
                                    if (!isServiceActive() || _isSleeping.value || runningNetworks.isEmpty()) {
                                        completedSocks5Seq.updateAndGet { maxOf(it, targetSocks5Seq) }
                                        return@withLock null
                                    }
                                    val targets =
                                        if (reloadAll) {
                                            runningNetworks.values.toList()
                                        } else {
                                            runningNetworks.values.filter { it.config.enableMagicDns }
                                        }
                                    if (targets.isEmpty()) {
                                        return@withLock null
                                    }
                                    lifecycleEpoch.get() to targets
                                } ?: return@launch
                            val latestSettings = settingsSource.settings.first()
                            val (reloadEpoch, snapshot) = reloadPlan
                            activeBatchSyncCount.incrementAndGet()
                            var batchGuardReleased = false
                            try {
                                val startedCount =
                                    syncNetworksBatch(
                                        targetNetworks = snapshot,
                                        stopDeselected = false,
                                        settings = latestSettings,
                                        expectedEpoch = reloadEpoch,
                                    )
                                completedSocks5Seq.updateAndGet { maxOf(it, targetSocks5Seq) }
                                val fgUpdate =
                                    startMutex.withLock {
                                        batchGuardReleased = true
                                        activeBatchSyncCount.decrementAndGet()
                                        if (!vpnEnabled &&
                                            isServiceActive() &&
                                            lifecycleEpoch.get() == reloadEpoch &&
                                            startedCount > 0
                                        ) {
                                            val text = currentNoTunNotificationText().also { lastNotifiedNoTunText = it }
                                            text to ensureSessionStartWallClockMsLocked()
                                        } else {
                                            null
                                        }
                                    }
                                fgUpdate?.let { (fgText, startMs) ->
                                    if (isServiceActive() && lifecycleEpoch.get() == reloadEpoch) {
                                        platform.startForegroundService(fgText, startMs)
                                    }
                                }
                            } finally {
                                if (!batchGuardReleased) {
                                    activeBatchSyncCount.decrementAndGet()
                                }
                            }
                        }
                }
            }
        }
        scope.launch {
            // 运行中网络重命名时同步展示名，保持实例 ID 与名称映射一致；分应用覆写与其余配置改动统一等待显式「保存并应用」或重启生效
            networksSource.networks.collect { networks ->
                if (!_serviceRunning.value || _isSleeping.value) return@collect
                var renamed = false
                for (net in networks) {
                    val id = net.id
                    if (runningNetworks[id] == null) continue
                    val nameChanged = displayNames[id] != net.config.networkName
                    if (nameChanged && net.config.networkName.isNotBlank()) {
                        displayNames[id] = net.config.networkName
                        engine.updateDisplayName(id, net.config.networkName)
                        renamed = true
                    }
                }
                if (renamed) {
                    publishTileRuntimeContext()
                }
            }
        }
        scope.launch {
            // 有效业务流量活动变化时，若启用了空闲休眠且当前未处于已解锁交互态则重置/重算倒计时；已解锁亮屏时跳过避免无效 IPC
            engine.lastActiveTrafficAtMs.collect {
                if (_serviceRunning.value &&
                    !_isSleeping.value &&
                    sleepOptions.idleSleepMinutes > 0 &&
                    !screenSleepMonitor.isUserEngaged
                ) {
                    evaluateScreenSleepState()
                }
            }
        }
        scope.launch {
            // 亮屏期间按 5s 节流刷新通知栏 RX/TX 流量摘要；息屏或休眠时不触发通知 IPC。
            // 仅在 startMutex 内读取内存快照（沿用缓存的出口节点标签，不重算出口节点也不推送磁贴），
            // 释放锁后再派发原地通知刷新，避免持锁阻塞控制器操作。
            engine.notificationTrafficSummary.collect { summary ->
                if (!isServiceActive() || _isSleeping.value || !screenSleepMonitor.screenInteractive) return@collect
                if (summary == null || summary == lastNotifiedTrafficSummary) return@collect
                val trafficUpdate =
                    startMutex.withLock {
                        if (!isServiceActive() || _isSleeping.value || !screenSleepMonitor.screenInteractive) {
                            return@withLock null
                        }
                        if (activeBatchSyncCount.get() > 0) return@withLock null
                        lastNotifiedTrafficSummary = summary
                        if (vpnEnabled) {
                            captureVpnTrafficNotificationSnapshotLocked(summary)
                        } else if (runningConfigs.isNotEmpty() && lastNotifiedNoTunText != null) {
                            val text = currentNoTunNotificationText(trafficSummary = summary)
                            if (text != lastNotifiedNoTunText) {
                                lastNotifiedNoTunText = text
                                TrafficNotificationUpdate.NoTun(
                                    text = text,
                                    sessionStartWallClockMs = ensureSessionStartWallClockMsLocked(),
                                )
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    }
                when (trafficUpdate) {
                    is TrafficNotificationUpdate.Vpn -> {
                        if (isServiceActive() && !_isSleeping.value) {
                            runCatching {
                                platform.updateVpnNotification(
                                    displayName = trafficUpdate.displayName,
                                    activeNetworkNames = trafficUpdate.activeNetworkNames,
                                    activeExitNodeLabel = trafficUpdate.exitNodeLabel,
                                    sessionStartWallClockMs = trafficUpdate.sessionStartWallClockMs,
                                    trafficSummary = trafficUpdate.trafficSummary,
                                )
                            }.onFailure { err ->
                                platform.logW(TAG, "刷新 VPN 流量通知失败: ${err.message}")
                            }
                        }
                    }

                    is TrafficNotificationUpdate.NoTun -> {
                        if (isServiceActive() && !_isSleeping.value) {
                            runCatching {
                                platform.updateForegroundNotification(
                                    text = trafficUpdate.text,
                                    sessionStartWallClockMs = trafficUpdate.sessionStartWallClockMs,
                                )
                            }.onFailure { err ->
                                platform.logW(TAG, "刷新前台保活流量通知失败: ${err.message}")
                            }
                        }
                    }

                    null -> {}
                }
            }
        }
        scope.launch {
            // 物理网络在服务运行期间彻底断开超过防抖窗口时提示用户
            var wasOnline = true
            connectivityMonitor.hasPhysicalNetwork.collect { online ->
                if (!_serviceRunning.value) {
                    wasOnline = online
                    offlineAlertJob?.cancel()
                    offlineAlertJob = null
                    return@collect
                }
                if (!online && wasOnline && requiresPhysicalNetworkConfigs(runningConfigs.values)) {
                    offlineAlertJob?.cancel()
                    offlineAlertJob =
                        scope.launch {
                            delay(OFFLINE_ALERT_DEBOUNCE_MS)
                            if (_serviceRunning.value &&
                                !connectivityMonitor.hasPhysicalNetwork.value &&
                                requiresPhysicalNetworkConfigs(runningConfigs.values)
                            ) {
                                emitServiceError(
                                    message = platform.getString(R.string.error_network_lost),
                                    postBackgroundAlert = false,
                                )
                            }
                        }
                } else if (online) {
                    offlineAlertJob?.cancel()
                    offlineAlertJob = null
                }
                wasOnline = online
                startMutex.withLock {
                    reconcileLifecycleStateLocked()
                }
            }
        }
        scope.launch {
            // 同步实例运行错误/退出状态 + 已连上节点时提前撤除超时看门狗 + 建立/热更新 TUN。
            // 仅订阅拓扑/生命周期流，并先走无锁快路径，避免流量计数刷新无意义唤醒或争抢 startMutex。
            engine.topologyStates.collect { states ->
                if (!isServiceActive()) return@collect

                var hasFailedRunning = false
                for ((name, state) in states) {
                    if (!runningConfigs.containsKey(name)) continue
                    when (state) {
                        is InstanceState.Error -> {
                            hasFailedRunning = true
                        }

                        is InstanceState.Running -> {
                            if (hasConnectedPeers(state.info)) {
                                connectWatchdogJobs.remove(name)?.cancel()
                                recoveryAttempts.remove(name)
                                autoRecoverMode = true
                            }
                        }

                        else -> {}
                    }
                }

                val updates = if (vpnEnabled) collectPendingTunUpdates(states) else null
                val needsLifecycleReconcile =
                    when (_lifecycleState.value) {
                        ServiceLifecycleState.Starting -> runningConfigs.keys.any { states[it] is InstanceState.Running }
                        ServiceLifecycleState.Running -> runningConfigs.keys.none { states[it] is InstanceState.Running }
                        else -> false
                    }
                val preLockExitNodeLabel =
                    if (vpnEnabled && activeTunOwner != null) {
                        resolveActiveExitNodeLabel(states)
                    } else {
                        null
                    }
                val exitNodeLabelChanged =
                    vpnEnabled &&
                        activeTunOwner != null &&
                        preLockExitNodeLabel != lastNotifiedExitNodeLabel
                val noTunNotificationChanged =
                    !vpnEnabled &&
                        !_isSleeping.value &&
                        isServiceActive() &&
                        activeBatchSyncCount.get() == 0 &&
                        lastNotifiedNoTunText != null &&
                        currentNoTunNotificationText(states) != lastNotifiedNoTunText
                if (!hasFailedRunning && updates == null && !needsLifecycleReconcile && !exitNodeLabelChanged &&
                    !noTunNotificationChanged
                ) {
                    return@collect
                }

                val teardownPlan =
                    startMutex.withLock {
                        if (!isServiceActive()) return@withLock null
                        var hasResolvedExitNodeLabel = false
                        var resolvedExitNodeLabel: String? = null
                        var tileContextPublished = false
                        if (hasFailedRunning) {
                            for ((id, state) in states) {
                                val err = state as? InstanceState.Error ?: continue
                                if (!runningConfigs.containsKey(id)) continue
                                val lastNetwork = runningNetworks[id]
                                val displayName = lastNetwork?.config?.networkName?.takeIf { it.isNotBlank() } ?: displayNameFor(id)
                                clearInstanceLocked(id, keepRecoveryState = autoRecoverMode)
                                tileContextPublished = true
                                if (autoRecoverMode && lastNetwork != null) {
                                    platform.logW(TAG, "实例 $displayName 运行异常 (${err.message})，调度自动恢复")
                                    scheduleInstanceRecoveryLocked(lastNetwork)
                                } else {
                                    emitServiceError(
                                        platform.getString(R.string.error_instance_runtime_failed, displayName, err.message),
                                    )
                                }
                            }
                            if (runningConfigs.isEmpty() && !autoRecoverMode) {
                                return@withLock prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                            }
                            refreshVpnNotificationLocked(states)
                            tileContextPublished = true
                        }
                        if (vpnEnabled && updates != null) {
                            updates.forEach { update ->
                                val currentConfig = runningConfigs[update.name] ?: return@forEach
                                if (currentConfig == update.config) {
                                    if (!hasResolvedExitNodeLabel) {
                                        resolvedExitNodeLabel = resolveActiveExitNodeLabel(states)
                                        hasResolvedExitNodeLabel = true
                                    }
                                    if (applyTunSpecLocked(
                                            name = update.name,
                                            planned = update.spec,
                                            states = states,
                                            hasResolvedExitNodeLabel = true,
                                            resolvedExitNodeLabel = resolvedExitNodeLabel,
                                        )
                                    ) {
                                        tileContextPublished = true
                                    }
                                } else {
                                    hasResolvedExitNodeLabel = false
                                    if (reconcileTunLocked(update.name, update.info, states)) {
                                        tileContextPublished = true
                                    }
                                }
                            }
                        }
                        if (vpnEnabled && activeTunOwner != null) {
                            val currentExitNodeLabel =
                                if (hasResolvedExitNodeLabel) {
                                    resolvedExitNodeLabel
                                } else {
                                    resolveActiveExitNodeLabel(states).also {
                                        resolvedExitNodeLabel = it
                                        hasResolvedExitNodeLabel = true
                                    }
                                }
                            if (currentExitNodeLabel != lastNotifiedExitNodeLabel) {
                                refreshVpnNotificationLocked(states, currentExitNodeLabel)
                                tileContextPublished = true
                            }
                        } else if (
                            !vpnEnabled &&
                            !_isSleeping.value &&
                            runningConfigs.isNotEmpty() &&
                            activeBatchSyncCount.get() == 0 &&
                            lastNotifiedNoTunText != null
                        ) {
                            val nextNoTunText = currentNoTunNotificationText(states)
                            if (nextNoTunText != lastNotifiedNoTunText) {
                                lastNotifiedNoTunText = nextNoTunText
                                platform.startForegroundService(nextNoTunText, ensureSessionStartWallClockMsLocked())
                            }
                        }
                        reconcileLifecycleStateLocked(
                            states = states,
                            tileContextUpToDate = tileContextPublished,
                            hasResolvedExitNodeLabel = hasResolvedExitNodeLabel,
                            resolvedExitNodeLabel = resolvedExitNodeLabel,
                        )
                        null
                    }
                teardownPlan?.let { executeServiceTeardownUnlocked(it) }
            }
        }
    }

    internal class TunPlanInputSnapshot(
        val config: NetworkConfig,
        val virtualIpv4: Ipv4Inet?,
        val routes: List<Route>,
        val planned: TunSpec?,
        val splitTunnel: SplitTunnelOptions = SplitTunnelOptions(),
        val allowLanAccess: Boolean = false,
        val remoteExitNodeLabel: String? = null,
    ) {
        private data class RoutePlanKey(
            val ipv4Addr: Ipv4Inet?,
            val proxyCidrs: List<String>,
            val hostname: String,
        )

        fun matches(
            config: NetworkConfig,
            info: NetworkInstanceRunningInfo,
            splitTunnel: SplitTunnelOptions = SplitTunnelOptions(),
            allowLanAccess: Boolean = false,
        ): Boolean {
            if (this.splitTunnel != splitTunnel) return false
            if (this.allowLanAccess != allowLanAccess) return false
            if (this.config != config) return false
            if (this.virtualIpv4 != info.myNodeInfo?.virtualIpv4) return false
            if (config.enableManualRoutes == true && !config.routes.isNullOrEmpty()) return true
            return matchesRoutes(info.routes)
        }

        fun matchesExitNodeInputs(
            config: NetworkConfig,
            info: NetworkInstanceRunningInfo,
        ): Boolean {
            if (this.config != config) return false
            if (config.enableManualRoutes == true && !config.routes.isNullOrEmpty()) return true
            return matchesRoutes(info.routes)
        }

        private fun matchesRoutes(nextRoutes: List<Route>): Boolean {
            if (this.routes.size != nextRoutes.size) return false
            var mismatchIndex = -1
            for (i in nextRoutes.indices) {
                val a = this.routes[i]
                val b = nextRoutes[i]
                if (a.ipv4Addr != b.ipv4Addr || a.proxyCidrs != b.proxyCidrs || a.hostname != b.hostname) {
                    mismatchIndex = i
                    break
                }
            }
            if (mismatchIndex == -1) return true
            if (this.routes.size <= 1) return false

            // 与 EasyTierEngine.hasSameRouteTopology 对齐：多路由顺序漂移时回退无序多重集比对，常规有序零分配。
            val remaining = this.routes.size - mismatchIndex
            val counts = HashMap<RoutePlanKey, Int>(remaining * 2)
            for (i in mismatchIndex until this.routes.size) {
                val r = this.routes[i]
                val key = RoutePlanKey(r.ipv4Addr, r.proxyCidrs, r.hostname)
                counts[key] = (counts[key] ?: 0) + 1
            }
            for (i in mismatchIndex until nextRoutes.size) {
                val r = nextRoutes[i]
                val key = RoutePlanKey(r.ipv4Addr, r.proxyCidrs, r.hostname)
                val count = counts[key] ?: return false
                if (count == 1) counts.remove(key) else counts[key] = count - 1
            }
            return counts.isEmpty()
        }
    }

    private class PendingTunUpdate(
        val name: String,
        val config: NetworkConfig,
        val info: NetworkInstanceRunningInfo,
        val spec: TunSpec,
    )

    internal fun resolveSplitTunnelOptions(
        network: SavedNetwork?,
        globalOptions: SplitTunnelOptions = splitTunnelOptions,
    ): SplitTunnelOptions {
        val override = network?.splitTunnelOverride ?: return globalOptions
        return SplitTunnelOptions(
            mode = override.mode,
            apps = override.apps,
        )
    }

    private fun invalidateInheritingTunPlanInputs() {
        val keys = lastTunPlanInputs.keys.toList()
        for (name in keys) {
            if (runningNetworks[name]?.splitTunnelOverride == null) {
                lastTunPlanInputs.remove(name)
            }
        }
    }

    private fun planAndCacheTunSpec(
        name: String,
        config: NetworkConfig,
        info: NetworkInstanceRunningInfo,
        splitTunnel: SplitTunnelOptions,
        allowLanAccess: Boolean,
        cacheNullPlan: Boolean,
    ): TunSpec? {
        val planned =
            TunRoutePlanner.plan(
                instanceName = name,
                config = config,
                info = info,
                splitTunnelMode = splitTunnel.mode,
                splitTunnelApps = splitTunnel.apps,
                selfPackageName = selfPackageName,
                allowLanAccess = allowLanAccess,
                displayName = displayNameFor(name),
            )
        if (planned != null || cacheNullPlan) {
            lastTunPlanInputs[name] =
                TunPlanInputSnapshot(
                    config = config,
                    virtualIpv4 = info.myNodeInfo?.virtualIpv4,
                    routes = info.routes,
                    planned = planned,
                    splitTunnel = splitTunnel,
                    allowLanAccess = allowLanAccess,
                    remoteExitNodeLabel = resolveRemoteExitNodeLabel(config, info.routes),
                )
        }
        return planned
    }

    /** 无锁快路径：收集需要新建或更新的 [TunSpec]；拓扑输入未变或无变更时返回 null，避免额外分配与重算。 */
    private fun collectPendingTunUpdates(states: Map<String, InstanceState>): List<PendingTunUpdate>? {
        var pending: MutableList<PendingTunUpdate>? = null
        val globalSplitTunnel = splitTunnelOptions
        val currentAllowLanAccess = allowLanAccess
        for ((name, state) in states) {
            val info = (state as? InstanceState.Running)?.info ?: continue
            val config = runningConfigs[name] ?: continue
            val currentSplitTunnel = resolveSplitTunnelOptions(runningNetworks[name], globalSplitTunnel)
            val cached = lastTunPlanInputs[name]
            val planned =
                if (cached != null && cached.matches(config, info, currentSplitTunnel, currentAllowLanAccess)) {
                    cached.planned
                } else {
                    planAndCacheTunSpec(
                        name = name,
                        config = config,
                        info = info,
                        splitTunnel = currentSplitTunnel,
                        allowLanAccess = currentAllowLanAccess,
                        cacheNullPlan = true,
                    )
                }
            if (planned != null && establishedTunSpecs[name] != planned) {
                if (pending == null) pending = ArrayList(states.size)
                pending.add(PendingTunUpdate(name, config, info, planned))
            }
        }
        return pending
    }

    /** 为运行中且已拿到虚拟 IP 的实例建立或热更新 TUN（幂等）。调用方需持有 [startMutex]。 */
    private fun reconcileTunLocked(
        name: String,
        info: NetworkInstanceRunningInfo,
        states: Map<String, InstanceState> = engine.states.value,
    ): Boolean {
        if (!vpnEnabled) return false
        val config = runningConfigs[name] ?: return false
        val currentSplitTunnel = resolveSplitTunnelOptions(runningNetworks[name], splitTunnelOptions)
        val currentAllowLanAccess = allowLanAccess
        val planned =
            planAndCacheTunSpec(
                name = name,
                config = config,
                info = info,
                splitTunnel = currentSplitTunnel,
                allowLanAccess = currentAllowLanAccess,
                cacheNullPlan = false,
            ) ?: return false
        return applyTunSpecLocked(name, planned, states)
    }

    private fun activeVpnNetworkNamesLocked(): List<String> = runningDisplayNames().sorted()

    internal fun resolveHostingExitNodeDisplayNames(states: Map<String, InstanceState> = engine.states.value): List<String> =
        runningConfigs
            .asSequence()
            .filter { (name, config) ->
                config.enableExitNode == true && states[name] is InstanceState.Running
            }.map { (name, _) -> displayNameFor(name) }
            .distinct()
            .sorted()
            .toList()

    private fun resolveRemoteExitNodeLabel(
        config: NetworkConfig,
        routes: List<Route>,
    ): String? {
        if (config.noTun == true) return null
        if (config.enableManualRoutes == true && !config.routes.isNullOrEmpty()) return null
        val configuredExitNodes = config.exitNodes.orEmpty()
        if (configuredExitNodes.isEmpty()) return null
        remoteExitNodeScanCount.incrementAndGet()
        val exitNodeIndex = TunRoutePlanner.ExitNodeIndex.from(configuredExitNodes)
        if (exitNodeIndex.isEmpty()) return null
        for (route in routes) {
            if (!TunRoutePlanner.matchesExitNode(route, exitNodeIndex)) continue
            val peerIpv4Addr = route.ipv4Addr?.address?.addr ?: continue
            if ((peerIpv4Addr and 0xFFFFFFFFL) == 0L) continue
            val isExitCapable =
                route.proxyCidrs.any { proxy ->
                    val parsed = TunRoutePlanner.parseTargetCidr(proxy)
                    parsed != null && TunRoutePlanner.isDefaultRouteCidr(parsed)
                }
            if (!isExitCapable) continue
            val label =
                route.hostname.trim().takeIf { it.isNotEmpty() }
                    ?: route.ipv4Addr
                        .toIpString()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    ?: continue
            return label
        }
        return null
    }

    internal fun resolveActiveExitNodeLabel(states: Map<String, InstanceState> = engine.states.value): String? {
        var remoteLabels: MutableList<String>? = null
        for ((name, config) in runningConfigs) {
            if (config.noTun == true) continue
            if (config.enableManualRoutes == true && !config.routes.isNullOrEmpty()) continue
            val configuredExitNodes = config.exitNodes.orEmpty()
            if (configuredExitNodes.isEmpty()) continue
            val info = (states[name] as? InstanceState.Running)?.info ?: continue
            val cached = lastTunPlanInputs[name]
            val label =
                if (cached != null && cached.matchesExitNodeInputs(config, info)) {
                    cached.remoteExitNodeLabel
                } else {
                    resolveRemoteExitNodeLabel(config, info.routes)
                }
            if (label != null) {
                (remoteLabels ?: ArrayList<String>(2).also { remoteLabels = it }).add(label)
            }
        }
        val hostingNames = resolveHostingExitNodeDisplayNames(states)
        if (remoteLabels == null && hostingNames.isEmpty()) return null
        val parts = ArrayList<String>(3)
        remoteLabels
            ?.asSequence()
            ?.distinct()
            ?.sorted()
            ?.forEach { parts.add(it) }
        if (hostingNames.isNotEmpty()) {
            parts.add(
                platform.getString(
                    R.string.vpn_state_exit_node_hosting_label,
                    hostingNames.joinToString(", "),
                ),
            )
        }
        return parts.joinToString(", ").takeIf { it.isNotEmpty() }
    }

    private sealed interface TrafficNotificationUpdate {
        data class Vpn(
            val displayName: String,
            val activeNetworkNames: List<String>,
            val exitNodeLabel: String?,
            val sessionStartWallClockMs: Long,
            val trafficSummary: String,
        ) : TrafficNotificationUpdate

        data class NoTun(
            val text: String,
            val sessionStartWallClockMs: Long,
        ) : TrafficNotificationUpdate
    }

    private fun captureVpnTrafficNotificationSnapshotLocked(summary: String): TrafficNotificationUpdate.Vpn? {
        val owner = activeTunOwner ?: return null
        val ownerSpec = establishedTunSpecs[owner] ?: return null
        val activeNames = activeVpnNetworkNamesLocked()
        if (activeNames.isEmpty()) return null
        return TrafficNotificationUpdate.Vpn(
            displayName = ownerSpec.displayName,
            activeNetworkNames = activeNames,
            exitNodeLabel = lastNotifiedExitNodeLabel,
            sessionStartWallClockMs = ensureSessionStartWallClockMsLocked(),
            trafficSummary = summary,
        )
    }

    private fun refreshVpnNotificationLocked(states: Map<String, InstanceState> = engine.states.value) {
        refreshVpnNotificationLocked(
            states = states,
            hasResolvedExitNodeLabel = false,
            resolvedExitNodeLabel = null,
        )
    }

    private fun refreshVpnNotificationLocked(
        states: Map<String, InstanceState>,
        resolvedExitNodeLabel: String?,
    ) {
        refreshVpnNotificationLocked(
            states = states,
            hasResolvedExitNodeLabel = true,
            resolvedExitNodeLabel = resolvedExitNodeLabel,
        )
    }

    private fun refreshVpnNotificationLocked(
        states: Map<String, InstanceState>,
        hasResolvedExitNodeLabel: Boolean,
        resolvedExitNodeLabel: String?,
    ) {
        if (!vpnEnabled || _isSleeping.value || !isServiceActive()) return
        val owner = activeTunOwner ?: return
        val ownerSpec = establishedTunSpecs[owner] ?: return
        val activeNames = activeVpnNetworkNamesLocked()
        if (activeNames.isEmpty()) return
        val exitNodeLabel =
            if (hasResolvedExitNodeLabel) {
                resolvedExitNodeLabel
            } else {
                resolveActiveExitNodeLabel(states)
            }
        runCatching {
            val startMs = ensureSessionStartWallClockMsLocked()
            platform.updateVpnNotification(
                displayName = ownerSpec.displayName,
                activeNetworkNames = activeNames,
                activeExitNodeLabel = exitNodeLabel,
                sessionStartWallClockMs = startMs,
                trafficSummary = lastNotifiedTrafficSummary,
            )
            lastNotifiedExitNodeLabel = exitNodeLabel
        }.onFailure { err ->
            platform.logW(TAG, "刷新 VPN 通知失败: ${err.message}")
        }
        publishTileRuntimeContext(states, exitNodeLabel)
    }

    /**
     * 在 VPN 通知被临时状态（如「正在重连」）覆盖后，若控制器仍持有活跃 TUN 通知上下文，
     * 则通过 [refreshVpnNotificationLocked] 原地恢复当前运行通知并返回 true。
     */
    internal suspend fun restoreActiveVpnNotification(): Boolean =
        startMutex.withLock {
            if (!vpnEnabled || _isSleeping.value || !isServiceActive()) return@withLock false
            val owner = activeTunOwner ?: return@withLock false
            if (!establishedTunSpecs.containsKey(owner) || activeVpnNetworkNamesLocked().isEmpty()) {
                return@withLock false
            }
            refreshVpnNotificationLocked()
            true
        }

    private fun applyTunSpecLocked(
        name: String,
        planned: TunSpec,
        states: Map<String, InstanceState> = engine.states.value,
        hasResolvedExitNodeLabel: Boolean = false,
        resolvedExitNodeLabel: String? = null,
    ): Boolean {
        if (establishedTunSpecs[name] == planned) return false
        establishedTunSpecs[name] = planned
        val activeNames = activeVpnNetworkNamesLocked().ifEmpty { listOf(displayNameFor(name)) }
        val exitNodeLabel =
            if (hasResolvedExitNodeLabel) {
                resolvedExitNodeLabel
            } else {
                resolveActiveExitNodeLabel(states)
            }
        runCatching {
            val startMs = ensureSessionStartWallClockMsLocked()
            platform.startVpnTun(
                spec = planned,
                activeNetworkNames = activeNames,
                activeExitNodeLabel = exitNodeLabel,
                sessionStartWallClockMs = startMs,
                trafficSummary = lastNotifiedTrafficSummary,
            )
            activeTunOwner = name
            lastNotifiedExitNodeLabel = exitNodeLabel
            platform.stopForegroundService()
        }.onFailure { err ->
            establishedTunSpecs.remove(name)
            if (activeTunOwner == name) {
                activeTunOwner = null
                lastNotifiedExitNodeLabel = null
            }
            platform.logE(TAG, "VPN 服务启动失败", err)
            emitServiceError(
                platform.getString(
                    R.string.error_vpn_start_failed,
                    err.message ?: platform.getString(R.string.vpn_alert_unknown),
                ),
            )
        }
        publishTileRuntimeContext(states, if (activeTunOwner != null) exitNodeLabel else null)
        return true
    }

    /**
     * 仅更新运行中网络的 Android TUN 子网路由策略（acceptPeerSubnets / excludedPeerSubnets），
     * 通过 [reconcileTunLocked] 热更新 TUN，不重启 Rust 核心实例。
     */
    fun updateSubnetRouting(network: SavedNetwork) {
        scope.launch {
            startMutex.withLock {
                val id = network.id
                val currentConfig = runningConfigs[id] ?: return@withLock
                val updatedConfig =
                    currentConfig.copy(
                        acceptPeerSubnets = network.config.acceptPeerSubnets,
                        excludedPeerSubnets = network.config.excludedPeerSubnets,
                    )
                runningNetworks[id] = network
                displayNames[id] = network.config.networkName
                engine.updateDisplayName(id, network.config.networkName)
                if (updatedConfig == currentConfig) {
                    publishTileRuntimeContext()
                    return@withLock
                }
                runningConfigs[id] = updatedConfig
                lastTunPlanInputs.remove(id)
                (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                    reconcileTunLocked(id, info)
                }
                publishTileRuntimeContext()
            }
        }
    }

    /** 判断配置变更是否仅涉及 Android TUN 路由规划字段（无需重启 Rust 核心实例）。 */
    private fun isTunOnlyConfigChange(
        prev: NetworkConfig,
        next: NetworkConfig,
    ): Boolean =
        prev != next &&
            prev.copy(
                acceptPeerSubnets = next.acceptPeerSubnets,
                excludedPeerSubnets = next.excludedPeerSubnets,
            ) == next

    /**
     * 启动单个网络实例（引擎内），不改变服务开关。
     * 应用层设置（全局 SOCKS5 / DNS）在此统一注入生成的 TOML。
     */
    fun startNetwork(network: SavedNetwork) {
        val startEpoch = lifecycleEpoch.get()
        scope.launch {
            startNetworkInternal(network, startEpoch)
        }
    }

    /**
     * 在控制器自有 [scope] 上启动或重载单个网络实例并等待结果。
     * 即使调用方（例如 ViewModel）协程被取消，控制器内的重载流程仍会继续完成。
     */
    suspend fun startNetworkAndAwait(network: SavedNetwork): Result<Unit> {
        val startEpoch = lifecycleEpoch.get()
        val deferred =
            scope.async {
                startNetworkInternal(network, startEpoch)
            }
        return deferred.await()
    }

    private suspend fun startNetworkInternal(
        network: SavedNetwork,
        startEpoch: Long,
    ): Result<Unit> {
        if (lifecycleEpoch.get() != startEpoch) {
            return Result.failure(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
        }
        if (requiresPhysicalNetworkConfigs(listOf(network.config)) &&
            !connectivityMonitor.querySnapshot().hasPhysicalNetwork
        ) {
            if (lifecycleEpoch.get() != startEpoch) {
                return Result.failure(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
            }
            val msg = platform.getString(R.string.error_no_network)
            val opGen =
                startMutex.withLock {
                    if (lifecycleEpoch.get() != startEpoch) {
                        return@withLock null
                    }
                    displayNames[network.id] = network.config.networkName
                    engine.updateDisplayName(network.id, network.config.networkName)
                    val gen = nextNetworkOpGenerationLocked(network.id)
                    emitServiceError(msg)
                    gen
                } ?: return Result.failure(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
            val shouldProceed = {
                lifecycleEpoch.get() == startEpoch && networkOpGenerations[network.id] == opGen
            }
            if (shouldProceed()) {
                failEngineInstance(network.id, msg, shouldProceed)
            }
            return Result.failure(IllegalStateException(msg))
        }
        return try {
            startNetworkUnlocked(
                network = network,
                expectedEpoch = startEpoch,
                requireServiceActive = false,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private data class SingleNetworkStartPlan(
        val epoch: Long,
        val opGen: Long,
        val network: SavedNetwork,
        val effective: SavedNetwork,
        val finalConfig: NetworkConfig,
        val alreadyRunning: Boolean,
        val resetIdleClock: Boolean,
        val enableFastBootstrap: Boolean,
        val toml: String,
    )

    private data class SingleNetworkCommitAction(
        val stopOrphanId: String? = null,
        val startForegroundText: String? = null,
        val triggerDiscovery: Boolean = false,
    )

    /**
     * 单网络启动逻辑：在释放 [startMutex] 的前提下读取设置并执行原生引擎启停，
     * 通过 [lifecycleEpoch] 与单网络操作代际 [networkOpGenerations] 保护提交、回滚与孤儿实例回收。
     */
    private suspend fun startNetworkUnlocked(
        network: SavedNetwork,
        isBackgroundRecovery: Boolean = false,
        expectedEpoch: Long? = null,
        requireServiceActive: Boolean = false,
    ): Result<Unit> {
        val abortedResult = {
            Result.failure<Unit>(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
        }
        if (requireServiceActive && !isServiceActive()) return abortedResult()
        if (expectedEpoch != null && lifecycleEpoch.get() != expectedEpoch) return abortedResult()
        val settings = settingsSource.settings.first()
        if (requireServiceActive && !isServiceActive()) return abortedResult()
        if (expectedEpoch != null && lifecycleEpoch.get() != expectedEpoch) return abortedResult()

        val id = network.id
        var earlyResult: Result<Unit>? = null
        val plan =
            startMutex.withLock {
                if (requireServiceActive && !isServiceActive()) {
                    earlyResult = abortedResult()
                    return@withLock null
                }
                val epoch = expectedEpoch ?: lifecycleEpoch.get()
                if (lifecycleEpoch.get() != epoch) {
                    earlyResult = abortedResult()
                    return@withLock null
                }
                val resolved =
                    resolveNetworkConfig(
                        network = network,
                        settings = settings,
                        occupiedConfigsById = occupiedConfigsForPortAvoidanceLocked(),
                    )
                val effective = resolved.effective
                val finalConfig = resolved.finalConfig
                val prevConfig = runningConfigs[id]
                val prevNetwork = runningNetworks[id]
                val configChanged = prevConfig != null && prevConfig != finalConfig
                val splitTunnelChanged =
                    prevNetwork != null &&
                        prevNetwork.splitTunnelOverride != network.splitTunnelOverride
                val alreadyRunning = engine.states.value[id] is InstanceState.Running
                if (alreadyRunning && configChanged && isTunOnlyConfigChange(prevConfig, finalConfig)) {
                    nextNetworkOpGenerationLocked(id)
                    runningNetworks[id] = network
                    runningConfigs[id] = finalConfig
                    displayNames[id] = network.config.networkName
                    engine.updateDisplayName(id, network.config.networkName)
                    lastTunPlanInputs.remove(id)
                    (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                        reconcileTunLocked(id, info)
                    }
                    publishTileRuntimeContext()
                    earlyResult = Result.success(Unit)
                    return@withLock null
                }
                if (!alreadyRunning || configChanged) {
                    val opGen = nextNetworkOpGenerationLocked(id)
                    inFlightStartGenerations[id] = opGen
                    inFlightPlannedConfigs[id] = finalConfig
                    displayNames[id] = network.config.networkName
                    engine.updateDisplayName(id, network.config.networkName)
                    val resetIdleClock = !isBackgroundRecovery
                    val enableFastBootstrap = !isBackgroundRecovery || screenSleepMonitor.screenInteractive
                    val toml = TomlGenerator.generate(finalConfig, instanceName = id)
                    SingleNetworkStartPlan(
                        epoch = epoch,
                        opGen = opGen,
                        network = network,
                        effective = effective,
                        finalConfig = finalConfig,
                        alreadyRunning = alreadyRunning,
                        resetIdleClock = resetIdleClock,
                        enableFastBootstrap = enableFastBootstrap,
                        toml = toml,
                    )
                } else {
                    nextNetworkOpGenerationLocked(id)
                    runningNetworks[id] = network
                    displayNames[id] = network.config.networkName
                    engine.updateDisplayName(id, network.config.networkName)
                    if (splitTunnelChanged) {
                        lastTunPlanInputs.remove(id)
                        if (vpnEnabled && !_isSleeping.value && _serviceRunning.value) {
                            (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                                reconcileTunLocked(id, info)
                            }
                        }
                    }
                    publishTileRuntimeContext()
                    earlyResult = Result.success(Unit)
                    null
                }
            } ?: return earlyResult ?: Result.success(Unit)

        val result =
            try {
                if (plan.alreadyRunning) {
                    restartEngineInstance(plan.effective, plan.toml)
                } else {
                    startEngineInstance(
                        plan.effective,
                        plan.toml,
                        plan.resetIdleClock,
                        plan.enableFastBootstrap,
                    )
                }
            } catch (t: Throwable) {
                startMutex.withLock {
                    if (inFlightStartGenerations[id] == plan.opGen) {
                        inFlightStartGenerations.remove(id)
                        inFlightPlannedConfigs.remove(id)
                    }
                }
                throw t
            }

        var finalResult: Result<Unit> = Result.success(Unit)
        val action =
            startMutex.withLock {
                if (inFlightStartGenerations[id] == plan.opGen) {
                    inFlightStartGenerations.remove(id)
                    inFlightPlannedConfigs.remove(id)
                }
                val epochValid =
                    lifecycleEpoch.get() == plan.epoch &&
                        (!requireServiceActive || isServiceActive())
                val genValid = networkOpGenerations[id] == plan.opGen
                if (!epochValid || !genValid) {
                    finalResult = abortedResult()
                    val shouldStopOrphan =
                        result.isSuccess &&
                            !runningConfigs.containsKey(id) &&
                            !inFlightStartGenerations.containsKey(id)
                    return@withLock SingleNetworkCommitAction(
                        stopOrphanId = if (shouldStopOrphan) id else null,
                    )
                }
                if (result.isFailure) {
                    val err = result.exceptionOrNull()
                    finalResult =
                        Result.failure(
                            err ?: IllegalStateException(platform.getString(R.string.editor_err_start_failed)),
                        )
                    runningNetworks.remove(id)
                    if (plan.alreadyRunning) {
                        runningConfigs.remove(id)
                        establishedTunSpecs.remove(id)
                        lastTunPlanInputs.remove(id)
                        if (activeTunOwner == id) {
                            activeTunOwner = null
                            lastNotifiedExitNodeLabel = null
                        }
                    }
                    reportInstanceStartFailure(plan.network.config.networkName, err)
                    if (plan.alreadyRunning) {
                        reconcileLifecycleStateLocked()
                    }
                    return@withLock SingleNetworkCommitAction()
                }
                runningNetworks[id] = plan.network
                runningConfigs[id] = plan.finalConfig
                displayNames[id] = plan.network.config.networkName
                establishedTunSpecs.remove(id)
                lastTunPlanInputs.remove(id)
                scheduleConnectWatchdog(id, plan.finalConfig)
                val fgText =
                    if (!vpnEnabled && isServiceActive()) {
                        currentNoTunNotificationText().also { lastNotifiedNoTunText = it }
                    } else {
                        if (plan.alreadyRunning && vpnEnabled && !_isSleeping.value && isServiceActive()) {
                            (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                                reconcileTunLocked(id, info)
                            } ?: refreshVpnNotificationLocked()
                        } else {
                            refreshVpnNotificationLocked()
                        }
                        null
                    }
                reconcileLifecycleStateLocked()
                SingleNetworkCommitAction(
                    startForegroundText = fgText,
                    triggerDiscovery = true,
                )
            }

        action.stopOrphanId?.let { orphanId ->
            stopEngineInstance(orphanId)
        }
        if (action.triggerDiscovery && lifecycleEpoch.get() == plan.epoch) {
            connectivityMonitor.triggerDiscoveryBurst()
        }
        action.startForegroundText?.let { text ->
            if (isServiceActive() && lifecycleEpoch.get() == plan.epoch) {
                platform.startForegroundService(text, sessionStartWallClockMs)
            }
        }
        return finalResult
    }

    private data class ResolvedNetworkConfig(
        val effective: SavedNetwork,
        val finalConfig: NetworkConfig,
    )

    /**
     * 注入全局 SOCKS5 / DNS 设置，并基于 [occupiedConfigsById] 执行多实例端口避让。
     * 按 `network.id` 排除自身旧配置，避免重命名或重启时将自身端口误判为冲突。
     * 不生成 TOML，由调用方在确认需要启动/重启时按需调用 [TomlGenerator.generate]。
     */
    private fun resolveNetworkConfig(
        network: SavedNetwork,
        settings: AppSettings,
        occupiedConfigsById: Map<String, NetworkConfig>,
    ): ResolvedNetworkConfig {
        // 应用层设置覆盖网络配置里的同名项（编辑器已不再暴露 SOCKS5）；
        // DNS 上游与自定义 Hosts 仅在启用 Magic DNS 时注入，未启用时清空
        val magicDnsEnabled = network.config.enableMagicDns
        val config =
            network.config.copy(
                enableSocks5 = settings.enableSocks5,
                socks5Port = if (settings.enableSocks5) settings.socks5Port else null,
                dnsForwardServers = if (magicDnsEnabled) settings.dnsServers.takeIf { it.isNotEmpty() } else null,
                customHosts = if (magicDnsEnabled) settings.customHosts.takeIf { it.isNotEmpty() } else null,
            )
        val effective = network.copy(config = config)
        // 多实例端口避让：监听/SOCKS5/VPN Portal 端口被其他运行实例占用时改用空闲端口，
        // 否则第二个网络会因 Address already in use 启动失败。
        val otherOccupiedConfigs =
            occupiedConfigsById
                .filterKeys { it != network.id }
                .values
        val finalConfig =
            PortAvoidance.resolve(
                config = config,
                runningConfigs = otherOccupiedConfigs,
                selfName = config.networkName,
                socks5Enabled = settings.enableSocks5,
                requestedSocks5Port = settings.socks5Port,
            )
        return ResolvedNetworkConfig(
            effective = effective,
            finalConfig = finalConfig,
        )
    }

    private fun reportInstanceStartFailure(
        name: String,
        err: Throwable?,
    ) {
        platform.logE(TAG, "实例启动失败: ${err?.message}")
        emitServiceError(
            platform.getString(
                R.string.error_instance_start_failed,
                name,
                err?.message ?: platform.getString(R.string.vpn_alert_unknown),
            ),
        )
    }

    private data class PlannedNetworkStart(
        val network: SavedNetwork,
        val effective: SavedNetwork,
        val finalConfig: NetworkConfig,
        val toml: String,
        val opGen: Long = 0L,
    )

    private data class BatchSyncPlan(
        val epoch: Long,
        val allToStop: List<String>,
        val entriesToStart: List<PlannedNetworkStart>,
        val splitTunnelChangedIds: List<String>,
    )

    private data class BatchSyncCommitResult(
        val startedCount: Int,
        val orphanedIds: List<String>,
        val triggerDiscovery: Boolean,
    )

    /**
     * 批量同步目标网络集合（短锁规划 -> 无锁 JNI 启停 -> 短锁提交 -> 无锁孤儿回收）：
     * 1. 在 [startMutex] 内清理已取消勾选及配置变更实例，基于内存暂存表按序执行 [PortAvoidance.resolve]；
     * 2. 释放 [startMutex] 后通过单次 [EasyTierEngine.stopMany] 批量停止，并通过单次 [EasyTierEngine.startBatch] 批量启动；
     * 3. 重新获取 [startMutex] 按 [lifecycleEpoch] 与单网络操作代际提交状态、看门狗与错误上报，若已过期则收集孤儿实例；
     * 4. 释放 [startMutex] 后停止孤儿实例，并在至少启动 1 个实例时触发一次 [ConnectivityMonitorPort.triggerDiscoveryBurst]。
     *
     * 返回本批次实际成功启动的实例数量；调用方按需在无 TUN 模式下统一刷新一次前台服务通知。
     */
    private suspend fun syncNetworksBatch(
        targetNetworks: List<SavedNetwork>,
        stopDeselected: Boolean,
        settings: AppSettings,
        expectedEpoch: Long,
        forceRestart: Boolean = false,
    ): Int {
        val plan =
            startMutex.withLock {
                if (!isServiceActive() || lifecycleEpoch.get() != expectedEpoch) return@withLock null
                val deselectedIds =
                    if (stopDeselected) {
                        val targetIds = targetNetworks.map { it.id }.toSet()
                        runningConfigs.keys.filter { it !in targetIds }.also { ids ->
                            ids.forEach { clearInstanceLocked(it) }
                        }
                    } else {
                        emptyList()
                    }

                val stagedConfigs = LinkedHashMap<String, NetworkConfig>(occupiedConfigsForPortAvoidanceLocked())
                val changedIds = ArrayList<String>()
                val splitTunnelChangedIds = ArrayList<String>()
                val pendingStarts = ArrayList<PlannedNetworkStart>(targetNetworks.size)

                for (network in targetNetworks) {
                    val resolved =
                        resolveNetworkConfig(
                            network = network,
                            settings = settings,
                            occupiedConfigsById = stagedConfigs,
                        )
                    val effective = resolved.effective
                    val finalConfig = resolved.finalConfig
                    val id = network.id
                    stagedConfigs[id] = finalConfig
                    displayNames[id] = network.config.networkName
                    engine.updateDisplayName(id, network.config.networkName)

                    val prevConfig = runningConfigs[id]
                    val engineRunning = engine.states.value[id] is InstanceState.Running
                    val alreadyRunning = prevConfig != null && engineRunning
                    val configChanged = prevConfig != null && prevConfig != finalConfig
                    val tunOnlyChanged = !forceRestart && alreadyRunning && configChanged && isTunOnlyConfigChange(prevConfig, finalConfig)
                    if (tunOnlyChanged) {
                        nextNetworkOpGenerationLocked(id)
                        runningNetworks[id] = network
                        runningConfigs[id] = finalConfig
                        lastTunPlanInputs.remove(id)
                        (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                            reconcileTunLocked(id, info)
                        }
                    } else {
                        if (engineRunning && (forceRestart || !alreadyRunning || configChanged)) {
                            changedIds.add(id)
                        }
                        if (forceRestart || !alreadyRunning || configChanged) {
                            pendingStarts.add(
                                PlannedNetworkStart(
                                    network = network,
                                    effective = effective,
                                    finalConfig = finalConfig,
                                    toml = TomlGenerator.generate(finalConfig, instanceName = id),
                                ),
                            )
                        } else {
                            val prevNetwork = runningNetworks[id]
                            runningNetworks[id] = network
                            if (prevNetwork != null && prevNetwork.splitTunnelOverride != network.splitTunnelOverride) {
                                lastTunPlanInputs.remove(id)
                                splitTunnelChangedIds.add(id)
                            }
                        }
                    }
                }

                changedIds.forEach { clearInstanceLocked(it) }
                val entriesToStart =
                    pendingStarts.map { pending ->
                        val id = pending.network.id
                        val opGen = nextNetworkOpGenerationLocked(id)
                        inFlightStartGenerations[id] = opGen
                        inFlightPlannedConfigs[id] = pending.finalConfig
                        pending.copy(opGen = opGen)
                    }
                BatchSyncPlan(
                    epoch = expectedEpoch,
                    allToStop = deselectedIds + changedIds,
                    entriesToStart = entriesToStart,
                    splitTunnelChangedIds = splitTunnelChangedIds,
                )
            } ?: return 0

        val results: Map<String, Result<Unit>> =
            try {
                if (plan.allToStop.isNotEmpty()) {
                    stopManyEngineInstances(plan.allToStop)
                }
                if (plan.entriesToStart.isNotEmpty() &&
                    isServiceActive() &&
                    lifecycleEpoch.get() == plan.epoch
                ) {
                    startEngineBatch(plan.entriesToStart.map { it.effective to it.toml })
                } else {
                    emptyMap()
                }
            } catch (t: Throwable) {
                startMutex.withLock {
                    for (planned in plan.entriesToStart) {
                        val id = planned.network.id
                        if (inFlightStartGenerations[id] == planned.opGen) {
                            inFlightStartGenerations.remove(id)
                            inFlightPlannedConfigs.remove(id)
                        }
                    }
                }
                throw t
            }

        val commitResult =
            startMutex.withLock {
                for (planned in plan.entriesToStart) {
                    val id = planned.network.id
                    if (inFlightStartGenerations[id] == planned.opGen) {
                        inFlightStartGenerations.remove(id)
                        inFlightPlannedConfigs.remove(id)
                    }
                }
                val epochValid = isServiceActive() && lifecycleEpoch.get() == plan.epoch
                val orphanedIds = ArrayList<String>()
                var startedCount = 0
                if (results.isNotEmpty() || epochValid) {
                    for (planned in plan.entriesToStart) {
                        val id = planned.network.id
                        val result = results[id]
                        val isCurrent = epochValid && networkOpGenerations[id] == planned.opGen
                        if (!isCurrent) {
                            if (result != null &&
                                result.isSuccess &&
                                !runningConfigs.containsKey(id) &&
                                !inFlightStartGenerations.containsKey(id)
                            ) {
                                orphanedIds.add(id)
                            }
                            continue
                        }
                        if (result != null && result.isSuccess) {
                            runningNetworks[id] = planned.network
                            runningConfigs[id] = planned.finalConfig
                            displayNames[id] = planned.network.config.networkName
                            establishedTunSpecs.remove(id)
                            lastTunPlanInputs.remove(id)
                            scheduleConnectWatchdog(id, planned.finalConfig)
                            startedCount++
                        } else {
                            runningNetworks.remove(id)
                            runningConfigs.remove(id)
                            reportInstanceStartFailure(planned.network.config.networkName, result?.exceptionOrNull())
                        }
                    }
                }

                if (epochValid) {
                    if (plan.splitTunnelChangedIds.isNotEmpty() && vpnEnabled && !_isSleeping.value && _serviceRunning.value) {
                        for (id in plan.splitTunnelChangedIds) {
                            (engine.states.value[id] as? InstanceState.Running)?.info?.let { info ->
                                reconcileTunLocked(id, info)
                            }
                        }
                    }
                    if (startedCount > 0 || plan.allToStop.isNotEmpty()) {
                        refreshVpnNotificationLocked()
                    }
                }

                BatchSyncCommitResult(
                    startedCount = startedCount,
                    orphanedIds = orphanedIds,
                    triggerDiscovery = epochValid && startedCount > 0,
                )
            }

        if (commitResult.orphanedIds.isNotEmpty()) {
            stopManyEngineInstances(commitResult.orphanedIds)
        }
        if (commitResult.triggerDiscovery && isServiceActive() && lifecycleEpoch.get() == plan.epoch) {
            connectivityMonitor.triggerDiscoveryBurst()
        }
        publishTileRuntimeContext()
        return commitResult.startedCount
    }

    private data class WatchdogAbortPlan(
        val networkId: String,
        val message: String,
        val epoch: Long,
        val opGen: Long,
        val teardownPlan: ServiceTeardownPlan?,
    )

    private fun scheduleConnectWatchdog(
        networkId: String,
        config: NetworkConfig,
    ) {
        connectWatchdogJobs.remove(networkId)?.cancel()
        if (!needsConnectionWatchdog(config)) return
        val watchdogEpoch = lifecycleEpoch.get()
        connectWatchdogJobs[networkId] =
            scope.launch {
                delay(connectWatchdogTimeoutMs)
                if (!_serviceRunning.value || lifecycleEpoch.get() != watchdogEpoch) return@launch
                if (runningConfigs[networkId] == null) return@launch
                val snap = connectivityMonitor.querySnapshot()
                val abortPlan =
                    startMutex.withLock {
                        connectWatchdogJobs.remove(networkId)
                        if (!_serviceRunning.value || lifecycleEpoch.get() != watchdogEpoch) return@withLock null
                        val currentConfig = runningConfigs[networkId] ?: return@withLock null
                        val state = engine.states.value[networkId] as? InstanceState.Running ?: return@withLock null
                        if (hasConnectedPeers(state.info)) return@withLock null

                        val failureReason =
                            evaluateUnconnectedFailure(
                                config = currentConfig,
                                hasPhysicalNetwork = snap.hasPhysicalNetwork,
                                hasValidatedInternet = snap.hasValidatedInternet,
                            ) ?: run {
                                // 纯局域网 / Standalone 正常度过首轮探测即视作进入稳定常驻恢复态
                                autoRecoverMode = true
                                return@withLock null
                            }

                        if (shouldAbortOnWatchdog(autoRecoverMode)) {
                            val message = platform.getString(failureReason.messageRes)
                            val opGen = clearInstanceLocked(networkId)
                            emitServiceError(message)
                            val teardownPlan =
                                if (runningConfigs.isEmpty()) {
                                    prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                                } else {
                                    null
                                }
                            return@withLock WatchdogAbortPlan(
                                networkId = networkId,
                                message = message,
                                epoch = watchdogEpoch,
                                opGen = opGen,
                                teardownPlan = teardownPlan,
                            )
                        } else {
                            val network = runningNetworks[networkId] ?: return@withLock null
                            platform.logW(TAG, "实例 ${displayNameFor(networkId)} 建连超时（原因=$failureReason），保持常驻并继续等待恢复")
                            if (!snap.hasPhysicalNetwork && requiresPhysicalNetworkConfigs(listOf(currentConfig))) {
                                // 等待物理网络恢复后重新探测或唤醒引擎
                                scheduleInstanceRecoveryLocked(network, stopEngineFirst = false)
                            } else {
                                scheduleInstanceRecoveryLocked(network, stopEngineFirst = true)
                            }
                        }
                        null
                    }
                if (abortPlan != null) {
                    val shouldProceed =
                        if (abortPlan.teardownPlan != null) {
                            { lifecycleEpoch.get() == abortPlan.teardownPlan.epoch }
                        } else {
                            {
                                lifecycleEpoch.get() == abortPlan.epoch &&
                                    networkOpGenerations[abortPlan.networkId] == abortPlan.opGen
                            }
                        }
                    if (shouldProceed()) {
                        failEngineInstance(abortPlan.networkId, abortPlan.message, shouldProceed)
                    }
                    abortPlan.teardownPlan?.let { executeServiceTeardownUnlocked(it) }
                }
            }
    }

    private data class StopNetworkPlan(
        val networkId: String,
        val epoch: Long,
        val opGen: Long,
        val teardownPlan: ServiceTeardownPlan?,
        val startForegroundText: String?,
    )

    /** 停止单个网络实例；若已无运行中或恢复中的网络，则同步停止服务并拆除 TUN。 */
    fun stopNetwork(network: SavedNetwork) {
        scope.launch {
            val plan = startMutex.withLock { stopNetworkLocked(network) }
            val shouldStopEngine =
                if (plan.teardownPlan != null) {
                    lifecycleEpoch.get() == plan.teardownPlan.epoch
                } else {
                    lifecycleEpoch.get() == plan.epoch && networkOpGenerations[plan.networkId] == plan.opGen
                }
            if (shouldStopEngine) {
                stopEngineInstance(plan.networkId)
            }
            plan.teardownPlan?.let { executeServiceTeardownUnlocked(it) }
            plan.startForegroundText?.let { text ->
                if (isServiceActive() && lifecycleEpoch.get() == plan.epoch) {
                    platform.startForegroundService(text, sessionStartWallClockMs)
                }
            }
        }
    }

    private fun stopNetworkLocked(network: SavedNetwork): StopNetworkPlan {
        val id = network.id
        val wasActiveTunOwner = activeTunOwner == id
        val opGen = clearInstanceLocked(id)
        sleepingNetworks.remove(id)
        val epoch = lifecycleEpoch.get()
        if (!isServiceActive()) {
            return StopNetworkPlan(
                networkId = id,
                epoch = epoch,
                opGen = opGen,
                teardownPlan = null,
                startForegroundText = null,
            )
        }
        val hasOtherInFlightStarts = inFlightStartGenerations.keys.any { it != id }
        if (runningConfigs.isEmpty() &&
            recoveryJobs.isEmpty() &&
            offlineWaitJob?.isActive != true &&
            sleepingNetworks.isEmpty() &&
            !hasOtherInFlightStarts
        ) {
            return StopNetworkPlan(
                networkId = id,
                epoch = epoch,
                opGen = opGen,
                teardownPlan = prepareTeardownServiceResourcesLocked(clearDesiredRunning = true),
                startForegroundText = null,
            )
        }
        if (wasActiveTunOwner && vpnEnabled && !_isSleeping.value && runningConfigs.isNotEmpty()) {
            val states = engine.states.value
            val fallbackId = runningConfigs.keys.firstOrNull { states[it] is InstanceState.Running }
            if (fallbackId != null) {
                establishedTunSpecs.remove(fallbackId)
                lastTunPlanInputs.remove(fallbackId)
                (states[fallbackId] as? InstanceState.Running)?.info?.let { info ->
                    reconcileTunLocked(fallbackId, info)
                }
            }
        }
        val startForegroundText =
            if (!vpnEnabled && runningConfigs.isNotEmpty()) {
                currentNoTunNotificationText().also { lastNotifiedNoTunText = it }
            } else {
                if (!wasActiveTunOwner && runningConfigs.isNotEmpty()) {
                    refreshVpnNotificationLocked()
                }
                null
            }
        reconcileLifecycleStateLocked()
        return StopNetworkPlan(
            networkId = id,
            epoch = epoch,
            opGen = opGen,
            teardownPlan = null,
            startForegroundText = startForegroundText,
        )
    }

    private fun clearInstanceLocked(
        name: String,
        keepRecoveryState: Boolean = false,
    ): Long {
        val opGen = nextNetworkOpGenerationLocked(name)
        connectWatchdogJobs.remove(name)?.cancel()
        if (!keepRecoveryState) {
            recoveryJobs.remove(name)?.cancel()
            recoveryAttempts.remove(name)
        }
        runningNetworks.remove(name)
        runningConfigs.remove(name)
        establishedTunSpecs.remove(name)
        if (activeTunOwner == name) {
            activeTunOwner = null
            lastNotifiedExitNodeLabel = null
        }
        lastTunPlanInputs.remove(name)
        publishTileRuntimeContext()
        return opGen
    }

    /**
     * 勾选状态变化：服务运行中则同步引擎（勾选启动、取消停止）。
     * 服务未运行时只改持久化（由仓库负责），启动服务时再统一拉起。
     */
    fun onEnabledChanged(
        network: SavedNetwork,
        enabled: Boolean,
    ) {
        if (!_serviceRunning.value) return
        if (enabled) startNetwork(network) else stopNetwork(network)
    }

    /**
     * 校验启动服务的同步前置条件：至少有一个已勾选网络，且需要物理网络时设备在线。
     * 返回本地化错误文案；通过校验时返回 null。
     */
    fun checkStartPreconditions(enabledNetworks: List<SavedNetwork>): String? {
        if (enabledNetworks.isEmpty()) {
            return platform.getString(R.string.error_no_enabled_networks)
        }
        if (requiresPhysicalNetwork(enabledNetworks) &&
            !connectivityMonitor.hasPhysicalNetwork.value
        ) {
            return platform.getString(R.string.error_no_network)
        }
        return null
    }

    /**
     * 启动服务（引擎 + TUN），拉起全部勾选的网络。
     * 没有勾选的网络或设备完全无网络连接时报错并不启动。
     */
    fun startService(enabledNetworks: List<SavedNetwork>): Result<Unit> {
        checkStartPreconditions(enabledNetworks)?.let { message ->
            return Result.failure(IllegalStateException(message))
        }
        startServiceAsync(
            enabledNetworks,
            notifyBackgroundError = true,
            persistentMode = false,
            notifyBackgroundAlert = true,
        )
        return Result.success(Unit)
    }

    private fun startServiceAsync(
        enabledNetworks: List<SavedNetwork>,
        notifyBackgroundError: Boolean,
        persistentMode: Boolean,
        notifyBackgroundAlert: Boolean = false,
    ): Job? {
        if (enabledNetworks.isEmpty()) return null
        val epoch = lifecycleEpoch.incrementAndGet()
        notifyBackgroundErrors = notifyBackgroundError
        notifyBackgroundErrorAlert = notifyBackgroundAlert
        autoRecoverMode = persistentMode
        val pendingAlarmCancels = clearAllSleepAlarmState()
        _isSleeping.value = false
        sleepingNetworks.clear()
        setLifecycleState(ServiceLifecycleState.Starting)
        engine.markTrafficActiveNow()
        return scope.launch {
            reconcilePendingAlarmCancelsOnIo(pendingAlarmCancels)
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            val requiresPhysical = requiresPhysicalNetwork(enabledNetworks)
            val snapshot = if (requiresPhysical) connectivityMonitor.querySnapshot() else null
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            if (!persistentMode && snapshot != null && !snapshot.hasPhysicalNetwork) {
                val teardownPlan =
                    startMutex.withLock {
                        if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@withLock null
                        emitServiceError(platform.getString(R.string.error_no_network))
                        prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                    }
                teardownPlan?.let { executeServiceTeardownUnlocked(it) }
                return@launch
            }

            runIgnoringExceptions { settingsSource.setServiceDesiredRunning(true) }
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            screenSleepMonitor.start()
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            engine.setScreenInteractive(screenSleepMonitor.screenInteractive)
            connectivityMonitor.start()
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            evaluateScreenSleepState()
            if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@launch

            if (persistentMode && snapshot != null && !snapshot.hasPhysicalNetwork) {
                val fgText =
                    if (vpnEnabled) {
                        platform.getString(R.string.vpn_state_starting)
                    } else {
                        noTunText(enabledNetworks.map { it.config.networkName })
                    }
                platform.startForegroundService(fgText)
                startMutex.withLock {
                    if (!isServiceActive() || lifecycleEpoch.get() != epoch) return@withLock
                    setLifecycleState(ServiceLifecycleState.Offline)
                    scheduleOfflineStartLocked(enabledNetworks, epoch)
                }
                return@launch
            }

            startEnabledNetworks(enabledNetworks, persistentMode, epoch)
        }
    }

    /** 释放 [startMutex] 执行设置读取与批量 JNI 启动，仅在规划与提交阶段短暂持锁并受 [lifecycleEpoch] 保护。 */
    private suspend fun startEnabledNetworks(
        enabledNetworks: List<SavedNetwork>,
        persistentMode: Boolean,
        epoch: Long,
    ) {
        if (!isServiceActive() || lifecycleEpoch.get() != epoch) return
        val settings = settingsSource.settings.first()
        if (!isServiceActive() || lifecycleEpoch.get() != epoch) return
        activeBatchSyncCount.incrementAndGet()
        var batchGuardReleased = false
        var startForegroundText: String? = null
        val teardownPlan =
            try {
                syncNetworksBatch(
                    targetNetworks = enabledNetworks,
                    stopDeselected = true,
                    settings = settings,
                    expectedEpoch = epoch,
                )
                if (!isServiceActive() || lifecycleEpoch.get() != epoch) return
                startMutex.withLock {
                    batchGuardReleased = true
                    activeBatchSyncCount.decrementAndGet()
                    if (!isServiceActive() || lifecycleEpoch.get() != epoch) {
                        return@withLock null
                    }
                    if (persistentMode) {
                        enabledNetworks.forEach { network ->
                            if (runningConfigs[network.id] == null) {
                                scheduleInstanceRecoveryLocked(network, stopEngineFirst = false)
                            }
                        }
                    }
                    if (runningConfigs.isEmpty() && !persistentMode) {
                        return@withLock prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                    }
                    if (!vpnEnabled) {
                        val activeNames =
                            runningDisplayNames()
                                .sorted()
                                .ifEmpty { enabledNetworks.map { it.config.networkName }.sorted() }
                        if (runningConfigs.isNotEmpty()) {
                            ensureSessionStartWallClockMsLocked()
                        }
                        startForegroundText =
                            appendTrafficSummary(
                                baseText =
                                    noTunText(
                                        names = activeNames,
                                        hostingNames = resolveHostingExitNodeDisplayNames(),
                                    ),
                                trafficSummary = lastNotifiedTrafficSummary,
                            ).also { lastNotifiedNoTunText = it }
                    } else {
                        // 已在跑且拿到 IP 的直接补 TUN；尚在等待 DHCP 分配虚拟 IP 期间先挂轻量前台保活，
                        // 防止弱网/开机自启等待 IP 的数秒内被定制系统冻结进程（TUN 建立后会自动关闭）
                        engine.states.value.forEach { (name, state) ->
                            (state as? InstanceState.Running)?.info?.let { reconcileTunLocked(name, it) }
                        }
                        if (establishedTunSpecs.isEmpty() && (runningConfigs.isNotEmpty() || persistentMode)) {
                            startForegroundText = platform.getString(R.string.vpn_state_starting)
                        }
                    }
                    reconcileLifecycleStateLocked()
                    null
                }
            } finally {
                if (!batchGuardReleased) {
                    activeBatchSyncCount.decrementAndGet()
                }
            }
        if (teardownPlan != null) {
            executeServiceTeardownUnlocked(teardownPlan)
            return
        }
        startForegroundText?.let { text ->
            if (isServiceActive() && lifecycleEpoch.get() == epoch) {
                val startMs = if (!vpnEnabled && runningConfigs.isNotEmpty()) sessionStartWallClockMs else null
                platform.startForegroundService(text, startMs)
            }
        }
    }

    /**
     * 从通知栏触发一键重连：在不清空 `serviceDesiredRunning` 的前提下重启所有运行中的网络实例，
     * 并在重连成功后重置会话开始时间戳（通知栏计时器归零重新计时）与流量摘要。
     */
    suspend fun reconnectRunningNetworks(): ReconnectOutcome {
        if (!reconnectInFlight.compareAndSet(false, true)) return ReconnectOutcome.AlreadyInFlight
        try {
            val planResult =
                startMutex.withLock {
                    if (!isServiceActive() || _isSleeping.value) {
                        return@withLock null to ReconnectOutcome.SkippedInactiveOrSleeping
                    }
                    val targets = runningNetworks.values.toList()
                    if (targets.isEmpty()) {
                        return@withLock null to ReconnectOutcome.NoRunningNetworks
                    }
                    (lifecycleEpoch.get() to targets) to null
                }
            val earlyOutcome = planResult.second
            if (earlyOutcome != null) return earlyOutcome
            val (epoch, targets) = planResult.first!!
            val latestSettings = settingsSource.settings.first()
            if (!isServiceActive() || _isSleeping.value || lifecycleEpoch.get() != epoch) {
                return ReconnectOutcome.SkippedInactiveOrSleeping
            }
            activeBatchSyncCount.incrementAndGet()
            var batchGuardReleased = false
            var fgUpdate: Pair<String, Long?>? = null
            var outcome: ReconnectOutcome = ReconnectOutcome.Failed
            try {
                val startedCount =
                    syncNetworksBatch(
                        targetNetworks = targets,
                        stopDeselected = false,
                        settings = latestSettings,
                        expectedEpoch = epoch,
                        forceRestart = true,
                    )
                startMutex.withLock {
                    batchGuardReleased = true
                    activeBatchSyncCount.decrementAndGet()
                    if (!isServiceActive() || _isSleeping.value || lifecycleEpoch.get() != epoch) {
                        outcome = ReconnectOutcome.SkippedInactiveOrSleeping
                        return@withLock
                    }
                    if (startedCount > 0) {
                        outcome = ReconnectOutcome.Reconnected
                        sessionStartWallClockMs = platform.currentTimeMillis()
                        lastNotifiedTrafficSummary = null
                        engine.resetNotificationTrafficSummary()
                        if (vpnEnabled) {
                            engine.states.value.forEach { (name, state) ->
                                (state as? InstanceState.Running)?.info?.let { reconcileTunLocked(name, it) }
                            }
                            if (activeTunOwner != null) {
                                refreshVpnNotificationLocked()
                            }
                        } else {
                            val text = currentNoTunNotificationText(trafficSummary = null).also { lastNotifiedNoTunText = it }
                            fgUpdate = text to sessionStartWallClockMs
                        }
                    } else if (runningConfigs.isNotEmpty()) {
                        outcome = ReconnectOutcome.Failed
                        if (vpnEnabled) {
                            refreshVpnNotificationLocked()
                        } else {
                            val text = currentNoTunNotificationText().also { lastNotifiedNoTunText = it }
                            fgUpdate = text to sessionStartWallClockMs
                        }
                    } else {
                        outcome = ReconnectOutcome.Failed
                    }
                    reconcileLifecycleStateLocked()
                }
            } finally {
                if (!batchGuardReleased) {
                    activeBatchSyncCount.decrementAndGet()
                }
            }
            fgUpdate?.let { (text, startMs) ->
                if (isServiceActive() && !_isSleeping.value && lifecycleEpoch.get() == epoch) {
                    platform.startForegroundService(text, startMs)
                }
            }
            return outcome
        } finally {
            reconnectInFlight.set(false)
        }
    }

    /** 断网开机/恢复时等待物理网络就绪后再拉起实例。调用方需持有 [startMutex]。 */
    private fun scheduleOfflineStartLocked(
        enabledNetworks: List<SavedNetwork>,
        epoch: Long,
    ) {
        offlineWaitJob?.cancel()
        offlineWaitJob =
            scope.launch {
                connectivityMonitor.hasPhysicalNetwork.first { it }
                if (!isServiceActive() || !autoRecoverMode || lifecycleEpoch.get() != epoch) return@launch
                val latestEnabled =
                    runCatching {
                        networksSource.networks.first().filter { it.enabled }
                    }.getOrDefault(enabledNetworks)
                if (!isServiceActive() || !autoRecoverMode || lifecycleEpoch.get() != epoch) return@launch
                var shouldStart = false
                val teardownPlan =
                    startMutex.withLock {
                        if (!isServiceActive() || !autoRecoverMode || lifecycleEpoch.get() != epoch) return@withLock null
                        offlineWaitJob = null
                        if (latestEnabled.isEmpty()) {
                            return@withLock prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                        }
                        setLifecycleState(ServiceLifecycleState.Starting)
                        shouldStart = true
                        null
                    }
                if (teardownPlan != null) {
                    executeServiceTeardownUnlocked(teardownPlan)
                } else if (shouldStart) {
                    startEnabledNetworks(latestEnabled, persistentMode = true, epoch = epoch)
                }
            }
    }

    /** 实例异常/超时后带指数退避自动重连。调用方需持有 [startMutex]。 */
    private fun scheduleInstanceRecoveryLocked(
        network: SavedNetwork,
        stopEngineFirst: Boolean = false,
    ) {
        val id = network.id
        recoveryJobs.remove(id)?.cancel()
        val attempt = recoveryAttempts[id] ?: 0
        recoveryAttempts[id] = attempt + 1
        val screenInteractive = screenSleepMonitor.screenInteractive
        val delayMs = nextRecoveryBackoffMs(attempt, screenInteractive = screenInteractive)
        val recoveryEpoch = lifecycleEpoch.get()
        recoveryJobs[id] =
            scope.launch {
                delay(delayMs)
                if (!_serviceRunning.value || !autoRecoverMode || lifecycleEpoch.get() != recoveryEpoch) return@launch
                if (requiresPhysicalNetworkConfigs(listOf(network.config)) &&
                    !connectivityMonitor.querySnapshot().hasPhysicalNetwork
                ) {
                    connectivityMonitor.hasPhysicalNetwork.first { it }
                }
                if (!_serviceRunning.value || !autoRecoverMode || lifecycleEpoch.get() != recoveryEpoch) return@launch
                val latest =
                    runCatching {
                        networksSource.networks.first().firstOrNull { it.id == network.id && it.enabled }
                    }.getOrNull() ?: return@launch
                val stopOpGen =
                    startMutex.withLock {
                        if (!_serviceRunning.value || !autoRecoverMode || lifecycleEpoch.get() != recoveryEpoch) {
                            return@withLock null
                        }
                        recoveryJobs.remove(id)
                        if (stopEngineFirst) {
                            clearInstanceLocked(id, keepRecoveryState = true)
                        } else {
                            0L
                        }
                    } ?: return@launch
                if (stopEngineFirst &&
                    lifecycleEpoch.get() == recoveryEpoch &&
                    networkOpGenerations[id] == stopOpGen
                ) {
                    stopEngineInstance(id)
                }
                startNetworkUnlocked(
                    network = latest,
                    isBackgroundRecovery = true,
                    expectedEpoch = recoveryEpoch,
                    requireServiceActive = true,
                )
                startMutex.withLock {
                    if (_serviceRunning.value &&
                        autoRecoverMode &&
                        lifecycleEpoch.get() == recoveryEpoch &&
                        runningConfigs[id] == null &&
                        !inFlightStartGenerations.containsKey(id)
                    ) {
                        scheduleInstanceRecoveryLocked(latest, stopEngineFirst = false)
                    }
                }
            }
    }

    /**
     * 系统重建（Always-On VPN 拉起 / START_STICKY 进程重建 / 任务清理兜底）时恢复服务。
     * 返回 true 表示已接管并触发恢复；false 表示无需恢复（应停掉空壳服务）。
     */
    suspend fun recoverFromSystemRestart(isAlwaysOnVpn: Boolean): Boolean {
        if (_serviceRunning.value) return true
        val settings = runCatching { settingsSource.settings.first() }.getOrNull() ?: return false
        val enabled =
            runCatching { networksSource.networks.first().filter { it.enabled } }
                .getOrDefault(emptyList())
        val hasVpnPermission = !settings.enableVpn || needsPermission() == null
        val shouldRecover =
            shouldRecoverOnSystemRestart(
                isAlwaysOnVpn = isAlwaysOnVpn,
                serviceDesiredRunning = settings.serviceDesiredRunning,
                autoStartOnBoot = settings.autoStartOnBoot,
                hasEnabledNetworks = enabled.isNotEmpty(),
                hasVpnPermission = hasVpnPermission,
            )
        if (!shouldRecover) return false

        val job =
            startServiceAsync(enabled, notifyBackgroundError = false, persistentMode = true)
                ?: return false
        job.join()
        return _serviceRunning.value
    }

    /**
     * 应用更新替换（MY_PACKAGE_REPLACED）后恢复此前运行中的服务。
     * 仅在更新前处于期望运行状态且存在启用网络时恢复，避免误拉起用户已手动断开的服务；
     * 若缺少 VPN 权限或恢复启动失败，则发送可操作的告警通知并返回结构化结果。
     */
    suspend fun recoverFromPackageReplaced(): PackageReplaceRecoveryOutcome {
        if (_serviceRunning.value) return PackageReplaceRecoveryOutcome.AlreadyRunning
        val settings =
            runCatching { settingsSource.settings.first() }.getOrElse { err ->
                platform.logE(TAG, "应用更新后读取设置失败", err)
                platform.postVpnFailureAlert(
                    title = platform.getString(R.string.vpn_alert_title),
                    message = platform.getString(R.string.vpn_post_update_recovery_failed_text),
                )
                return PackageReplaceRecoveryOutcome.Failed
            }
        if (!settings.serviceDesiredRunning) {
            return PackageReplaceRecoveryOutcome.SkippedNotDesired
        }
        val enabled =
            runCatching { networksSource.networks.first().filter { it.enabled } }.getOrElse { err ->
                platform.logE(TAG, "应用更新后读取网络列表失败", err)
                platform.postVpnFailureAlert(
                    title = platform.getString(R.string.vpn_alert_title),
                    message = platform.getString(R.string.vpn_post_update_recovery_failed_text),
                )
                return PackageReplaceRecoveryOutcome.Failed
            }
        if (enabled.isEmpty()) {
            return PackageReplaceRecoveryOutcome.SkippedNoEnabledNetworks
        }
        val hasVpnPermission = !settings.enableVpn || needsPermission() == null
        if (!hasVpnPermission) {
            platform.logW(TAG, "应用更新后恢复服务缺少 VPN 授权，发送授权提醒通知")
            platform.postVpnPermissionAlert(
                title = platform.getString(R.string.vpn_post_update_permission_title),
                message = platform.getString(R.string.vpn_post_update_permission_text),
            )
            return PackageReplaceRecoveryOutcome.PermissionRequired
        }

        val errorsBefore = serviceErrorSeq.get()
        val job =
            startServiceAsync(
                enabled,
                notifyBackgroundError = true,
                persistentMode = true,
                notifyBackgroundAlert = true,
            ) ?: run {
                platform.postVpnFailureAlert(
                    title = platform.getString(R.string.vpn_alert_title),
                    message = platform.getString(R.string.vpn_post_update_recovery_failed_text),
                )
                return PackageReplaceRecoveryOutcome.Failed
            }
        job.join()
        val hadStartupError = serviceErrorSeq.get() > errorsBefore
        if (!_serviceRunning.value) {
            if (!hadStartupError) {
                platform.postVpnFailureAlert(
                    title = platform.getString(R.string.vpn_alert_title),
                    message = platform.getString(R.string.vpn_post_update_recovery_failed_text),
                )
            }
            return PackageReplaceRecoveryOutcome.Failed
        }
        if (hadStartupError && (runningConfigs.isEmpty() || (settings.enableVpn && establishedTunSpecs.isEmpty()))) {
            return PackageReplaceRecoveryOutcome.Failed
        }
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        return PackageReplaceRecoveryOutcome.Recovered
    }

    fun shouldAutoRecover(): Boolean = _serviceRunning.value || autoRecoverMode

    fun isTunEstablished(): Boolean = _serviceRunning.value && vpnEnabled && establishedTunSpecs.isNotEmpty()

    internal fun currentSleepNotificationTextRes(): Int = R.string.fg_state_sleeping

    internal fun runningConfigsSnapshot(): Map<String, NetworkConfig> = HashMap(runningConfigs)

    internal fun isStartMutexLocked(): Boolean = startMutex.isLocked

    internal fun sleepScheduleSnapshot(): Pair<Long, Pair<Int, Int>?> = boundarySleepAlarmState.deadlineMs to sleepScheduleKey

    internal fun idleSleepAlarmDeadlineSnapshot(): Long = idleSleepAlarmState.deadlineMs

    internal fun activeRecoveryJobsSnapshot(): Set<String> = recoveryJobs.keys.toSet()

    /** 收到系统休眠/时段边界闹钟后在调用方 `goAsync()` 保护下重评状态并等待切换完成。 */
    internal suspend fun onSleepAlarmTriggered(kind: SleepAlarmKind) {
        if (!_serviceRunning.value) {
            cancelAllSleepAlarms()
            return
        }
        synchronized(sleepAlarmLock) {
            when (kind) {
                SleepAlarmKind.Idle -> {
                    idleSleepAlarmState.deadlineMs = 0L
                    idleSleepAlarmState.platformArmed = false
                }

                SleepAlarmKind.ScheduleBoundary -> {
                    boundarySleepAlarmState.deadlineMs = 0L
                    sleepScheduleKey = null
                    boundarySleepAlarmState.platformArmed = false
                }
            }
        }
        if (kind == SleepAlarmKind.Idle && !_isSleeping.value && engine.hasRunningInstances()) {
            engine.refreshStatusNow()
        }
        evaluateScreenSleepState()?.join()
    }

    /** 停止服务（引擎 + TUN 全停）。 */
    fun stopService() {
        requestStopServiceAsync(clearDesiredRunning = true)
    }

    /** 挂起式停止服务：等待停止服务的资源回收完成（供广播接收器 `goAsync()` 使用）。 */
    suspend fun stopServiceAndAwait() {
        requestStopServiceAsync(clearDesiredRunning = true).join()
    }

    /**
     * 外部自动化挂起启动入口：按调用方指定的目标网络列表启动并等待完成，
     * 保证广播接收器在 `PendingResult.finish()` 前已完成前景/VPN 服务拉起。
     */
    suspend fun startServiceAndAwait(targetNetworks: List<SavedNetwork>): Result<Unit> {
        checkStartPreconditions(targetNetworks)?.let { message ->
            return Result.failure(IllegalStateException(message))
        }
        val job =
            startServiceAsync(
                targetNetworks,
                notifyBackgroundError = true,
                persistentMode = false,
                notifyBackgroundAlert = true,
            )
                ?: return Result.failure(
                    IllegalStateException(platform.getString(R.string.error_no_enabled_networks)),
                )
        job.join()
        return if (_serviceRunning.value) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
        }
    }

    /**
     * 开机自启挂起入口：等待 [startMutex] 内的实例与前台/VPN 服务启动调用完成后再返回，
     * 确保 [BootCompletedReceiver] 在调用 `PendingResult.finish()` 前已完成 `startForegroundService`。
     */
    suspend fun startServiceWithNetworksAndAwait(networks: List<SavedNetwork>): Result<Unit> {
        val job =
            startServiceAsync(
                networks.filter { it.enabled },
                notifyBackgroundError = false,
                persistentMode = true,
            )
                ?: return Result.failure(
                    IllegalStateException(platform.getString(R.string.error_no_enabled_networks)),
                )
        job.join()
        return if (_serviceRunning.value) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(platform.getString(R.string.editor_err_start_failed)))
        }
    }

    /** 外部停止（通知栏「停止」/ VPN 被系统撤销 / TUN 建立失败）：停服务并停全部网络。 */
    fun onStoppedExternally() {
        requestStopServiceAsync(clearDesiredRunning = true)
    }

    private fun requestStopServiceAsync(clearDesiredRunning: Boolean): Job {
        val epoch = lifecycleEpoch.incrementAndGet()
        val pendingAlarmCancels = resetServiceStateInMemory()
        return scope.launch {
            reconcilePendingAlarmCancelsOnIo(pendingAlarmCancels)
            val plan =
                startMutex.withLock {
                    prepareTeardownServiceResourcesLocked(
                        expectedEpoch = epoch,
                        clearDesiredRunning = clearDesiredRunning,
                        stopEngine = true,
                    )
                } ?: return@launch
            executeServiceTeardownUnlocked(plan)
        }
    }

    /** 纯内存状态重置：无任何 Binder IPC，可在主线程同步调用以立即更新 UI 状态。 */
    private fun resetServiceStateInMemory(): PendingAlarmCancels {
        setLifecycleState(ServiceLifecycleState.Stopped)
        _isSleeping.value = false
        autoRecoverMode = false
        sessionStartWallClockMs = null
        lastNotifiedTrafficSummary = null
        val pendingAlarmCancels = clearAllSleepAlarmState()
        keepAwakeHoldActive = false
        keepAwakeReleasedAtMs = 0L
        sleepingNetworks.clear()
        offlineWaitJob?.cancel()
        offlineWaitJob = null
        offlineAlertJob?.cancel()
        offlineAlertJob = null
        recoveryJobs.values.forEach { it.cancel() }
        recoveryJobs.clear()
        recoveryAttempts.clear()
        return pendingAlarmCancels
    }

    /** 在 [startMutex] 保护下完成内存态清理并生成解锁后待执行的资源回收计划。 */
    private fun prepareTeardownServiceResourcesLocked(
        expectedEpoch: Long? = null,
        clearDesiredRunning: Boolean = false,
        stopEngine: Boolean = false,
    ): ServiceTeardownPlan? {
        val epoch =
            if (expectedEpoch != null) {
                if (lifecycleEpoch.get() != expectedEpoch) return null
                expectedEpoch
            } else {
                lifecycleEpoch.incrementAndGet()
            }
        val pendingAlarmCancels = resetServiceStateInMemory()
        clearAllInstancesLocked()
        return ServiceTeardownPlan(
            epoch = epoch,
            pendingAlarmCancels = pendingAlarmCancels,
            clearDesiredRunning = clearDesiredRunning,
            stopEngine = stopEngine,
        )
    }

    /** 在释放 [startMutex] 后按 [lifecycleEpoch] 保护执行停止清理 I/O，避免阻塞快速重启或误杀新启动资源。 */
    private suspend fun executeServiceTeardownUnlocked(plan: ServiceTeardownPlan) {
        if (lifecycleEpoch.get() != plan.epoch) return
        reconcilePendingAlarmCancelsOnIo(plan.pendingAlarmCancels)
        if (lifecycleEpoch.get() != plan.epoch) return
        screenSleepMonitor.stop()
        if (lifecycleEpoch.get() != plan.epoch) return
        connectivityMonitor.stop()
        if (lifecycleEpoch.get() != plan.epoch) return
        if (plan.clearDesiredRunning) {
            runIgnoringExceptions { settingsSource.setServiceDesiredRunning(false) }
            if (lifecycleEpoch.get() != plan.epoch) return
        }
        platform.stopVpnTun()
        if (lifecycleEpoch.get() != plan.epoch) return
        platform.stopForegroundService()
        if (lifecycleEpoch.get() != plan.epoch) return
        if (plan.stopEngine) {
            stopAllEngineInstances { lifecycleEpoch.get() == plan.epoch }
        }
    }

    private fun clearIdleSleepAlarmStateLocked(): Boolean = idleSleepAlarmState.clearLocked()

    private fun clearSleepScheduleAlarmStateLocked(): Boolean {
        val hadKey = sleepScheduleKey != null
        sleepScheduleKey = null
        return boundarySleepAlarmState.clearLocked(extraDirty = hadKey)
    }

    private fun clearAllSleepAlarmState(): PendingAlarmCancels =
        synchronized(sleepAlarmLock) {
            PendingAlarmCancels(
                cancelIdle = clearIdleSleepAlarmStateLocked(),
                cancelBoundary = clearSleepScheduleAlarmStateLocked(),
            )
        }

    private suspend fun reconcilePendingAlarmCancelsOnIo(pending: PendingAlarmCancels) {
        if (pending.cancelIdle) {
            reconcileIdleSleepAlarmOnIo()
        }
        if (pending.cancelBoundary) {
            reconcileBoundarySleepAlarmOnIo()
        }
    }

    private suspend fun reconcileSleepAlarmOnIo(
        slot: SleepAlarmSlotState,
        scheduleAlarm: (Long) -> Unit,
        cancelAlarm: () -> Unit,
    ) {
        sleepAlarmIpcMutex.withLock {
            while (true) {
                val snapshot =
                    synchronized(sleepAlarmLock) {
                        if (slot.platformSyncedGeneration == slot.generation) {
                            return@withLock
                        }
                        AlarmSyncSnapshot(
                            generation = slot.generation,
                            deadlineMs = slot.deadlineMs,
                            platformArmed = slot.platformArmed,
                        )
                    }
                if (snapshot.deadlineMs != 0L) {
                    scheduleAlarm(snapshot.deadlineMs)
                    val converged =
                        synchronized(sleepAlarmLock) {
                            slot.platformArmed = true
                            if (slot.generation == snapshot.generation) {
                                slot.platformSyncedGeneration = snapshot.generation
                                true
                            } else {
                                false
                            }
                        }
                    if (converged) return@withLock
                } else {
                    if (snapshot.platformArmed) {
                        cancelAlarm()
                    }
                    val converged =
                        synchronized(sleepAlarmLock) {
                            slot.platformArmed = false
                            if (slot.generation == snapshot.generation) {
                                slot.platformSyncedGeneration = snapshot.generation
                                true
                            } else {
                                false
                            }
                        }
                    if (converged) return@withLock
                }
            }
        }
    }

    private suspend fun reconcileIdleSleepAlarmOnIo() {
        reconcileSleepAlarmOnIo(
            slot = idleSleepAlarmState,
            scheduleAlarm = platform::scheduleIdleSleepAlarm,
            cancelAlarm = platform::cancelIdleSleepAlarm,
        )
    }

    private suspend fun reconcileBoundarySleepAlarmOnIo() {
        reconcileSleepAlarmOnIo(
            slot = boundarySleepAlarmState,
            scheduleAlarm = platform::scheduleBoundaryAlarm,
            cancelAlarm = platform::cancelBoundaryAlarm,
        )
    }

    private suspend fun cancelIdleSleepAlarm() {
        val needsSync =
            synchronized(sleepAlarmLock) {
                clearIdleSleepAlarmStateLocked()
            }
        if (needsSync) {
            reconcileIdleSleepAlarmOnIo()
        }
    }

    private suspend fun cancelAllSleepAlarms() {
        reconcilePendingAlarmCancelsOnIo(clearAllSleepAlarmState())
    }

    private fun currentScreenSleepSnapshot(): ScreenSleepSnapshot =
        if (screenSleepMonitor.isStarted) {
            screenSleepMonitor.currentSnapshot()
        } else {
            screenSleepMonitor.refresh()
        }

    private fun isKeepAwakeHeld(
        opts: ScreenSleepOptions,
        state: ScreenSleepSnapshot,
    ): Boolean =
        isKeepAwakeHeld(
            keepAwakeWhileCharging = opts.keepAwakeWhileCharging,
            isCharging = state.isCharging,
            keepAwakeOnWirelessDebugging = opts.keepAwakeOnWirelessDebugging,
            isWirelessDebugging = state.isWirelessDebugging,
        )

    private fun computeCurrentSleepDecision(
        opts: ScreenSleepOptions,
        state: ScreenSleepSnapshot,
        nowElapsedMs: Long,
        nowMillis: Long,
    ): SleepDecision =
        computeSleepDecision(
            serviceRunning = _serviceRunning.value,
            screenInteractive = state.screenInteractive,
            userUnlocked = state.userUnlocked,
            keepAwakeWhileCharging = opts.keepAwakeWhileCharging,
            isCharging = state.isCharging,
            keepAwakeOnWirelessDebugging = opts.keepAwakeOnWirelessDebugging,
            isWirelessDebugging = state.isWirelessDebugging,
            idleSleepMinutes = opts.idleSleepMinutes,
            lastActiveTrafficAtMs = maxOf(engine.lastActiveTrafficAtMs.value, keepAwakeReleasedAtMs),
            nowElapsedMs = nowElapsedMs,
            sleepScheduleEnabled = opts.scheduleEnabled,
            sleepScheduleStartMinutes = opts.scheduleStartMinutes,
            sleepScheduleEndMinutes = opts.scheduleEndMinutes,
            minuteOfDay = currentMinuteOfDay(nowMillis),
        )

    private suspend fun evaluateScreenSleepState(): Job? =
        sleepEvalMutex.withLock {
            if (!_serviceRunning.value) {
                cancelAllSleepAlarms()
                return@withLock null
            }
            val opts = sleepOptions
            val state = currentScreenSleepSnapshot()
            val nowElapsed = platform.currentElapsedRealtimeMs()
            val nowMillis = platform.currentTimeMillis()
            if (isKeepAwakeHeld(opts, state)) {
                keepAwakeHoldActive = true
            } else if (keepAwakeHoldActive) {
                // 连接（充电/无线调试）断开时刷新倒计时起点，等到无连接满 idleSleepMinutes 后再休眠
                keepAwakeHoldActive = false
                keepAwakeReleasedAtMs = nowElapsed
            }

            scheduleNextBoundaryCheck(opts, nowMillis)

            val decision =
                computeCurrentSleepDecision(
                    opts = opts,
                    state = state,
                    nowElapsedMs = nowElapsed,
                    nowMillis = nowMillis,
                )

            when (decision) {
                SleepDecision.SleepNow -> {
                    cancelIdleSleepAlarm()
                    if (!_isSleeping.value) {
                        scope.launch { enterSleep() }
                    } else {
                        null
                    }
                }

                is SleepDecision.SleepAfter -> {
                    if (_isSleeping.value) return@withLock null
                    armIdleSleepAlarmIfNeeded(nowElapsed = nowElapsed, decision = decision)
                    null
                }

                SleepDecision.Awake -> {
                    cancelIdleSleepAlarm()
                    if (_isSleeping.value) {
                        scope.launch { exitSleep() }
                    } else {
                        null
                    }
                }
            }
        }

    /**
     * 合并空闲休眠闹钟更新：当已有更早且尚未到期的闹钟时保持原闹钟，避免高频流量刷新反复触发
     * AlarmManager IPC；若该闹钟提前触发，重评时会为剩余时长重新注册一次闹钟。
     */
    private suspend fun armIdleSleepAlarmIfNeeded(
        nowElapsed: Long,
        decision: SleepDecision.SleepAfter,
    ) {
        val targetDeadlineMs = nowElapsed + decision.delayMs
        var logSchedule = false
        val needsSync =
            synchronized(sleepAlarmLock) {
                if (!_serviceRunning.value || _isSleeping.value) {
                    clearIdleSleepAlarmStateLocked()
                } else {
                    val existingDeadline = idleSleepAlarmState.deadlineMs
                    if (existingDeadline > nowElapsed && existingDeadline <= targetDeadlineMs) {
                        false
                    } else {
                        idleSleepAlarmState.deadlineMs = targetDeadlineMs
                        idleSleepAlarmState.generation++
                        logSchedule = true
                        true
                    }
                }
            }
        if (logSchedule) {
            platform.logD(TAG, "将在 ${decision.delayMs / 1000}s 后进入无流量休眠")
        }
        if (needsSync) {
            reconcileIdleSleepAlarmOnIo()
        }
    }

    private suspend fun scheduleNextBoundaryCheck(
        opts: ScreenSleepOptions,
        nowMillis: Long,
    ) {
        val needsSync =
            synchronized(sleepAlarmLock) {
                if (!_serviceRunning.value || !opts.scheduleEnabled || opts.idleSleepMinutes <= 0) {
                    clearSleepScheduleAlarmStateLocked()
                } else {
                    val delayMs =
                        millisUntilNextScheduleBoundary(
                            nowMillis = nowMillis,
                            startMinutes = opts.scheduleStartMinutes,
                            endMinutes = opts.scheduleEndMinutes,
                        )
                    if (delayMs == null) {
                        clearSleepScheduleAlarmStateLocked()
                    } else {
                        val targetDeadlineMs = nowMillis + delayMs
                        val key = opts.scheduleStartMinutes to opts.scheduleEndMinutes
                        if (boundarySleepAlarmState.deadlineMs > nowMillis &&
                            sleepScheduleKey == key &&
                            kotlin.math.abs(boundarySleepAlarmState.deadlineMs - targetDeadlineMs) < 1_000L
                        ) {
                            false
                        } else {
                            sleepScheduleKey = key
                            boundarySleepAlarmState.deadlineMs = targetDeadlineMs
                            boundarySleepAlarmState.generation++
                            true
                        }
                    }
                }
            }
        if (needsSync) {
            reconcileBoundarySleepAlarmOnIo()
        }
    }

    private data class EnterSleepPlan(
        val epoch: Long,
        val cancelIdleAlarm: Boolean,
    )

    private data class ExitSleepPlan(
        val epoch: Long,
        val cancelIdleAlarm: Boolean,
        val fallback: List<SavedNetwork>,
        val persistent: Boolean,
    )

    internal suspend fun enterSleep() {
        if (!_serviceRunning.value || _isSleeping.value) return
        val state = currentScreenSleepSnapshot()
        val plan =
            startMutex.withLock {
                if (!_serviceRunning.value || _isSleeping.value) return@withLock null
                val opts = sleepOptions
                val heldByConnection = isKeepAwakeHeld(opts, state)
                if (opts.idleSleepMinutes <= 0 || state.isUserEngaged) return@withLock null
                if (heldByConnection) {
                    keepAwakeHoldActive = true
                    return@withLock null
                }
                val nowElapsed = platform.currentElapsedRealtimeMs()
                if (keepAwakeHoldActive) {
                    keepAwakeHoldActive = false
                    keepAwakeReleasedAtMs = nowElapsed
                    scope.launch { evaluateScreenSleepState() }
                    return@withLock null
                }
                val decision =
                    computeCurrentSleepDecision(
                        opts = opts,
                        state = state,
                        nowElapsedMs = nowElapsed,
                        nowMillis = platform.currentTimeMillis(),
                    )
                if (decision != SleepDecision.SleepNow) {
                    scope.launch { evaluateScreenSleepState() }
                    return@withLock null
                }
                platform.logI(TAG, "进入无流量休眠：暂停核心实例与网络监听，保留轻量前台通知等待唤醒")
                sleepingNetworks.clear()
                sleepingNetworks.putAll(runningNetworks)
                _isSleeping.value = true
                sessionStartWallClockMs = null
                lastNotifiedTrafficSummary = null
                val cancelIdleAlarm = synchronized(sleepAlarmLock) { clearIdleSleepAlarmStateLocked() }
                offlineAlertJob?.cancel()
                offlineAlertJob = null
                offlineWaitJob?.cancel()
                offlineWaitJob = null
                clearAllInstancesLocked()
                EnterSleepPlan(
                    epoch = lifecycleEpoch.incrementAndGet(),
                    cancelIdleAlarm = cancelIdleAlarm,
                )
            } ?: return

        if (lifecycleEpoch.get() != plan.epoch) return
        if (plan.cancelIdleAlarm) {
            reconcileIdleSleepAlarmOnIo()
        }
        if (lifecycleEpoch.get() != plan.epoch) return
        connectivityMonitor.stop()
        if (lifecycleEpoch.get() != plan.epoch) return
        platform.stopVpnTun()
        if (lifecycleEpoch.get() != plan.epoch) return
        platform.startForegroundService(platform.getString(currentSleepNotificationTextRes()))
        if (lifecycleEpoch.get() != plan.epoch) return
        stopAllEngineInstances { lifecycleEpoch.get() == plan.epoch }
    }

    internal suspend fun exitSleep() {
        val plan =
            startMutex.withLock {
                if (!isServiceActive() || !_isSleeping.value) return@withLock null
                platform.logI(TAG, "退出无流量休眠：恢复网络监听与核心实例")
                val wakeEpoch = lifecycleEpoch.incrementAndGet()
                _isSleeping.value = false
                val cancelIdleAlarm = synchronized(sleepAlarmLock) { clearIdleSleepAlarmStateLocked() }
                engine.markTrafficActiveNow()
                val fallback = sleepingNetworks.values.toList()
                sleepingNetworks.clear()
                ExitSleepPlan(
                    epoch = wakeEpoch,
                    cancelIdleAlarm = cancelIdleAlarm,
                    fallback = fallback,
                    persistent = autoRecoverMode,
                )
            } ?: return

        if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return
        if (plan.cancelIdleAlarm) {
            reconcileIdleSleepAlarmOnIo()
        }
        if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return
        connectivityMonitor.start()
        if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return
        val latestEnabled =
            runCatching {
                networksSource.networks.first().filter { it.enabled }
            }.getOrDefault(plan.fallback).ifEmpty { plan.fallback }
        if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return
        if (latestEnabled.isEmpty()) {
            val teardownPlan =
                startMutex.withLock {
                    if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return@withLock null
                    prepareTeardownServiceResourcesLocked(clearDesiredRunning = true)
                }
            teardownPlan?.let { executeServiceTeardownUnlocked(it) }
            return
        }
        val requiresPhysical = requiresPhysicalNetwork(latestEnabled)
        val snapshot = if (requiresPhysical) connectivityMonitor.querySnapshot() else null
        if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return
        if (snapshot != null && !snapshot.hasPhysicalNetwork) {
            val fgText =
                if (vpnEnabled) {
                    platform.getString(R.string.vpn_state_starting)
                } else {
                    noTunText(latestEnabled.map { it.config.networkName })
                }
            platform.startForegroundService(fgText)
            startMutex.withLock {
                if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return@withLock
                setLifecycleState(ServiceLifecycleState.Offline)
                scheduleOfflineStartLocked(latestEnabled, plan.epoch)
            }
            return
        }
        val shouldStart =
            startMutex.withLock {
                if (!isServiceActive() || lifecycleEpoch.get() != plan.epoch) return@withLock false
                setLifecycleState(ServiceLifecycleState.Starting)
                true
            }
        if (!shouldStart) return
        startEnabledNetworks(latestEnabled, persistentMode = plan.persistent, epoch = plan.epoch)
    }

    private fun clearAllInstancesLocked() {
        networkOpGenerations.clear()
        connectWatchdogJobs.values.forEach { it.cancel() }
        connectWatchdogJobs.clear()
        recoveryJobs.values.forEach { it.cancel() }
        recoveryJobs.clear()
        recoveryAttempts.clear()
        runningNetworks.clear()
        runningConfigs.clear()
        displayNames.clear()
        establishedTunSpecs.clear()
        activeTunOwner = null
        lastNotifiedExitNodeLabel = null
        lastNotifiedNoTunText = null
        sessionStartWallClockMs = null
        lastNotifiedTrafficSummary = null
        lastTunPlanInputs.clear()
        publishTileRuntimeContext()
    }

    private fun emitServiceError(
        message: String,
        postBackgroundAlert: Boolean = true,
    ) {
        serviceErrorSeq.incrementAndGet()
        platform.logE(TAG, message)
        _serviceErrors.tryEmit(message)
        if (notifyBackgroundErrors && _serviceErrors.subscriptionCount.value == 0) {
            platform.showToast(message)
            if (postBackgroundAlert && notifyBackgroundErrorAlert) {
                platform.postVpnFailureAlert(
                    title = platform.getString(R.string.vpn_alert_title),
                    message = message,
                )
            }
        }
    }

    fun shutdown() {
        requestStopServiceAsync(clearDesiredRunning = false)
            .invokeOnCompletion { scope.cancel() }
    }

    /** 当前无 TUN 模式的前台通知文案（含运行中网络、本机出口节点托管状态与可选流量摘要）。 */
    internal fun currentNoTunNotificationText(
        states: Map<String, InstanceState> = engine.states.value,
        trafficSummary: String? = lastNotifiedTrafficSummary,
    ): String =
        appendTrafficSummary(
            baseText =
                noTunText(
                    names = runningDisplayNames().sorted(),
                    hostingNames = resolveHostingExitNodeDisplayNames(states),
                ),
            trafficSummary = trafficSummary,
        )

    private fun appendTrafficSummary(
        baseText: String,
        trafficSummary: String?,
    ): String {
        val normalized = trafficSummary?.trim()?.takeIf { it.isNotEmpty() }
        return if (normalized != null) "$baseText\n$normalized" else baseText
    }

    /** 无 TUN 模式的前台通知文案（随应用语言本地化）。 */
    internal fun noTunText(
        names: Collection<String>,
        hostingNames: Collection<String> = emptyList(),
    ): String {
        val normalizedNames = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val normalizedHosting =
            hostingNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
        return when {
            normalizedNames.isEmpty() && normalizedHosting.isEmpty() -> {
                platform.getString(R.string.fg_state_no_tun)
            }

            normalizedNames.isEmpty() -> {
                platform.getString(R.string.fg_state_no_tun_hosting, normalizedHosting.joinToString(", "))
            }

            normalizedHosting.isEmpty() -> {
                platform.getString(R.string.fg_state_no_tun_networks, normalizedNames.joinToString(", "))
            }

            else -> {
                platform.getString(
                    R.string.fg_state_no_tun_networks_hosting,
                    normalizedNames.joinToString(", "),
                    normalizedHosting.joinToString(", "),
                )
            }
        }
    }

    internal enum class ConnectionFailureReason(
        val messageRes: Int,
    ) {
        NO_NETWORK(R.string.error_no_network),
        NO_INTERNET_ACCESS(R.string.error_no_internet_access),
        PUBLIC_SERVER_UNREACHABLE(R.string.error_public_server_unreachable),
    }

    companion object {
        private const val TAG = "VpnController"
        private const val GLOBAL_NET_RELOAD_DEBOUNCE_MS = 600L
        private const val CONNECT_WATCHDOG_TIMEOUT_MS = 10_000L
        private const val OFFLINE_ALERT_DEBOUNCE_MS = 2_000L
        private const val RECOVERY_BASE_DELAY_MS = 3_000L
        private const val RECOVERY_MAX_DELAY_MS = 30_000L
        private const val RECOVERY_SCREEN_OFF_BASE_DELAY_MS = 5_000L
        private const val RECOVERY_SCREEN_OFF_MAX_DELAY_MS = 300_000L

        internal fun shouldRecoverOnSystemRestart(
            isAlwaysOnVpn: Boolean,
            serviceDesiredRunning: Boolean,
            autoStartOnBoot: Boolean,
            hasEnabledNetworks: Boolean,
            hasVpnPermission: Boolean,
        ): Boolean =
            hasEnabledNetworks &&
                hasVpnPermission &&
                (isAlwaysOnVpn || serviceDesiredRunning || autoStartOnBoot)

        internal fun shouldAbortOnWatchdog(autoRecoverMode: Boolean): Boolean = !autoRecoverMode

        internal fun nextRecoveryBackoffMs(
            attempt: Int,
            screenInteractive: Boolean = true,
        ): Long =
            if (screenInteractive) {
                val shift = attempt.coerceIn(0, 4)
                (RECOVERY_BASE_DELAY_MS shl shift).coerceAtMost(RECOVERY_MAX_DELAY_MS)
            } else {
                val shift = attempt.coerceIn(0, 6)
                (RECOVERY_SCREEN_OFF_BASE_DELAY_MS shl shift).coerceAtMost(RECOVERY_SCREEN_OFF_MAX_DELAY_MS)
            }

        internal fun requiresPhysicalNetwork(networks: List<SavedNetwork>): Boolean =
            networks.any { it.config.networkingMethod != NetworkingMethod.Standalone }

        internal fun requiresPhysicalNetworkConfigs(configs: Collection<NetworkConfig>): Boolean =
            configs.any { it.networkingMethod != NetworkingMethod.Standalone }

        internal fun needsConnectionWatchdog(config: NetworkConfig): Boolean =
            when (config.networkingMethod) {
                NetworkingMethod.PublicServer -> true
                NetworkingMethod.Manual -> config.peerUrls.isNotEmpty()
                NetworkingMethod.Standalone -> false
            }

        internal fun hasConnectedPeers(info: NetworkInstanceRunningInfo): Boolean = info.peers.isNotEmpty() || info.routes.isNotEmpty()

        internal fun isLocalPeerUrl(url: String): Boolean {
            val afterScheme = url.trim().substringAfter("://", url.trim())
            val host =
                if (afterScheme.startsWith("[")) {
                    afterScheme.substringAfter('[').substringBefore(']')
                } else {
                    afterScheme.substringBefore('/').substringBefore(':')
                }
            return host.isNotBlank() && isLocalAddress(host)
        }

        internal fun evaluateUnconnectedFailure(
            config: NetworkConfig,
            hasPhysicalNetwork: Boolean,
            hasValidatedInternet: Boolean,
        ): ConnectionFailureReason? {
            if (config.networkingMethod == NetworkingMethod.Standalone) return null
            if (!hasPhysicalNetwork) return ConnectionFailureReason.NO_NETWORK
            if (config.networkingMethod == NetworkingMethod.PublicServer) {
                return if (hasValidatedInternet) {
                    ConnectionFailureReason.PUBLIC_SERVER_UNREACHABLE
                } else {
                    ConnectionFailureReason.NO_INTERNET_ACCESS
                }
            }
            // Manual 模式：若配置了非局域网对端地址且系统已判无互联网，则失败；纯局域网地址允许无 WAN 等待
            val hasRemotePeers = config.peerUrls.any { !isLocalPeerUrl(it) }
            if (!hasValidatedInternet && hasRemotePeers) {
                return ConnectionFailureReason.NO_INTERNET_ACCESS
            }
            return null
        }
    }
}
