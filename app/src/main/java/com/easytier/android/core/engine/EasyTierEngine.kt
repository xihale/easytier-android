package com.easytier.android.core.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.easytier.android.R
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.data.model.Ipv4Inet
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.NetworkInstanceRunningInfoMap
import com.easytier.android.data.model.Route
import com.easytier.android.data.model.RuntimeJson
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.util.Format
import com.easytier.android.util.runIgnoringExceptions
import com.easytier.jni.EasyTierJNI
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** 单实例运行状态。 */
sealed interface InstanceState {
    data object Stopped : InstanceState

    data object Starting : InstanceState

    data class Running(
        val info: NetworkInstanceRunningInfo,
    ) : InstanceState

    data class Error(
        val message: String,
    ) : InstanceState
}

/** 原生 JNI 桥接接口（供 JVM 单元测试注入计数桩，生产默认直连 [EasyTierJNI]）。 */
internal interface NativeEngineBridge {
    fun runNetworkInstance(config: String): Int

    fun retainNetworkInstance(instanceNames: Array<String>?): Int

    fun stopAllInstances(): Int = retainNetworkInstance(null)

    fun collectNetworkInfos(maxLength: Int): String?

    fun refreshStunInfo(): Int = 0

    fun getLastError(): String?
}

internal object JniNativeEngineBridge : NativeEngineBridge {
    override fun runNetworkInstance(config: String): Int = EasyTierJNI.runNetworkInstance(config)

    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = EasyTierJNI.retainNetworkInstance(instanceNames)

    override fun stopAllInstances(): Int = EasyTierJNI.stopAllInstances()

    override fun collectNetworkInfos(maxLength: Int): String? = EasyTierJNI.collectNetworkInfos(maxLength)

    override fun refreshStunInfo(): Int = EasyTierJNI.refreshStunInfo()

    override fun getLastError(): String? = EasyTierJNI.getLastError()
}

/**
 * EasyTier 引擎：管理网络实例生命周期，自适应低功耗轮询运行状态。
 *
 * 轮询节拍随生命周期与收敛阶段动态伸缩：
 * - 启动/切网收敛期（尚未拿到虚拟 IP）：500ms 快速收敛，实现亚秒级 TUN 建立；
 * - UI 前台可见期：2000ms 刷新实时吞吐与延迟；
 * - 后台/息屏待机期：自动退避至 30s → 60s（息屏后进一步退避至 5 分钟）低频巡检，且仅在拓扑/IP/运行态变化时发射状态，
 *   避免流量计数器跳动在后台持续唤醒下游收集器与 CPU。
 */
class EasyTierEngine internal constructor(
    private val appContext: Context? = null,
    private val nativeBridge: NativeEngineBridge = JniNativeEngineBridge,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onPollWake: () -> Unit = {},
    private val clockMs: () -> Long = { runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L) },
    private val diagnosticLogStore: DiagnosticLogStore? = null,
    private val decodeRuntimeInfos: (String) -> NetworkInstanceRunningInfoMap = { raw ->
        RuntimeJson.json.decodeFromString(raw)
    },
) {
    constructor(
        appContext: Context? = null,
        diagnosticLogStore: DiagnosticLogStore? = null,
    ) : this(
        appContext = appContext,
        nativeBridge = JniNativeEngineBridge,
        diagnosticLogStore = diagnosticLogStore,
    )

    private fun activeBridge(): NativeEngineBridge = nativeBridgeForTest ?: nativeBridge

    /** 展示给用户的兜底错误文案（网络卡副标题/状态页提示），随应用语言本地化。 */
    private val notRunningMessage: String
        get() = appContext?.getString(R.string.engine_not_running) ?: "Instance not running"

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mutex = Mutex()
    private val pollMutex = Mutex()

    /**
     * 核心实例集合是否与 [runningInstances] 已同步（无启动失败/异常退出的孤儿实例残留）。
     * 批量停止后立即接续 [startBatch] 时可跳过冗余的 `retainNetworkInstance` JNI 调用。
     */
    @Volatile
    private var coreSynced: Boolean = false

    private val _states = MutableStateFlow<Map<String, InstanceState>>(emptyMap())
    val states: StateFlow<Map<String, InstanceState>> = _states.asStateFlow()

    private val _topologyStates = MutableStateFlow<Map<String, InstanceState>>(emptyMap())

    /**
     * 拓扑与生命周期状态流：仅在实例启停、异常、核心拓扑（虚拟 IP/路由）或节点连接状态变化时发射，
     * 屏蔽纯字节计数与延迟抖动，供 VpnController 与 ClashHelpScreen 等低频拓扑消费方订阅。
     */
    val topologyStates: StateFlow<Map<String, InstanceState>> = _topologyStates.asStateFlow()

    private var pollJob: Job? = null
    private val runningInstances = ConcurrentHashMap.newKeySet<String>()
    private val displayNames = ConcurrentHashMap<String, String>()
    private val instanceExpectsVirtualIpv4 = ConcurrentHashMap<String, Boolean>()
    private val restartingInstances = ConcurrentHashMap.newKeySet<String>()
    internal val pollWakeSignal = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    internal var isForeground: Boolean = false
        private set

    @Volatile
    private var isLiveTelemetryRoute: Boolean = false

    @Volatile
    private var isScreenInteractive: Boolean = true

    private val isLiveTelemetryEffective: Boolean
        get() = isForeground && isLiveTelemetryRoute

    @Volatile
    private var fastBootstrapUntilMs: Long = 0L

    @Volatile
    private var idleBackoffSteps: Int = 0

    @Volatile
    private var lastTotalTrafficBytes: Long = -1L

    @Volatile
    private var lastTrafficSampleAtMs: Long = 0L

    @Volatile
    private var lastRawPollJson: String? = null

    @Volatile
    private var lastObservedRxBytes: Long = 0L

    @Volatile
    private var lastObservedTxBytes: Long = 0L

    @Volatile
    private var lastTrafficNotificationEmitAtMs: Long = 0L

    private val _notificationTrafficSummary = MutableStateFlow<String?>(null)

    /** 亮屏节流后的通知栏流量摘要（至少 5 秒更新一次，息屏或零流量时不刷新）。 */
    val notificationTrafficSummary: StateFlow<String?> = _notificationTrafficSummary.asStateFlow()

    private val _lastActiveTrafficAtMs = MutableStateFlow(0L)

    /** 最近一次检测到有效业务流量（超过心跳阈值）的 elapsedRealtime 毫秒时间戳。 */
    val lastActiveTrafficAtMs: StateFlow<Long> = _lastActiveTrafficAtMs.asStateFlow()

    /**
     * 更新应用前后台可见性（由 Application ActivityLifecycleCallbacks 驱动）。
     * 仅当应用前台可见且处于实时遥测页面时，才启用 2s 轮询并立即唤醒一次无延迟采样。
     */
    fun setForeground(foreground: Boolean) {
        val prevForeground = isForeground
        val prevLive = isLiveTelemetryEffective
        isForeground = foreground
        if (foreground && !prevForeground) {
            markTrafficActiveNow()
        }
        onLiveTelemetryTransition(prevLive)
    }

    /**
     * 更新当前导航路由是否需要 2s 实时遥测（仅 NetworksScreen / StatusScreen 为 true）。
     * 切回实时遥测页面且应用位于前台时，重置退避并立即唤醒一次采样。
     */
    fun setLiveTelemetryActive(active: Boolean) {
        val prevLive = isLiveTelemetryEffective
        isLiveTelemetryRoute = active
        onLiveTelemetryTransition(prevLive)
    }

    /**
     * 更新屏幕交互状态（由 VpnController 转发 ScreenSleepMonitor 广播驱动）。
     * 亮屏时重置息屏退避并唤醒一次轮询，以便及时恢复正常前/后台巡检节拍。
     */
    fun setScreenInteractive(interactive: Boolean) {
        val prev = isScreenInteractive
        isScreenInteractive = interactive
        if (!prev && interactive) {
            idleBackoffSteps = 0
            if (runningInstances.isNotEmpty()) {
                wakePoll()
            }
        }
    }

    /** 当前是否存在至少一个运行中的核心实例。 */
    fun hasRunningInstances(): Boolean = runningInstances.isNotEmpty()

    /**
     * 按需在 [ioDispatcher] 上执行一次状态与流量采样，更新 [lastActiveTrafficAtMs] 与 [topologyStates]。
     * 供息屏退避期间的空闲休眠闹钟在重评休眠前刷新最新字节计数器。
     */
    suspend fun refreshStatusNow() {
        if (runningInstances.isEmpty()) return
        withContext(ioDispatcher) {
            pollMutex.withLock {
                if (runningInstances.isEmpty()) return@withLock
                runCatching { pollOnce() }.onFailure {
                    emitEvent("状态轮询失败: ${it.message}", DiagnosticLogLevel.WARN)
                }
            }
        }
    }

    private fun onLiveTelemetryTransition(prevLive: Boolean) {
        if (!prevLive && isLiveTelemetryEffective) {
            idleBackoffSteps = 0
            lastRawPollJson = null
            if (runningInstances.isNotEmpty()) {
                wakePoll()
            }
        }
    }

    /** 物理底层网络切换（Wi-Fi ↔ 蜂窝 / 重连 / 互联网验证恢复）时触发原生 STUN 重探测并唤醒快速巡检。 */
    fun onPhysicalNetworkChanged() {
        if (runningInstances.isEmpty()) return
        try {
            activeBridge().refreshStunInfo()
        } catch (err: UnsatisfiedLinkError) {
            val detail = err.message?.takeIf { it.isNotBlank() } ?: "refreshStunInfo"
            val msg = "原生 JNI 缺少必需符号 refreshStunInfo（二进制版本可能过旧，请更新 JNI 库）: $detail"
            emitEvent(msg, DiagnosticLogLevel.ERROR)
            runIgnoringExceptions { Log.e(TAG, msg, err) }
        } catch (err: Exception) {
            val detail = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            val msg = "刷新原生 STUN 探测失败: $detail"
            emitEvent(msg, DiagnosticLogLevel.WARN)
            runIgnoringExceptions { Log.w(TAG, msg, err) }
        }
        idleBackoffSteps = 0
        markFastBootstrap(NETWORK_HANDOFF_WINDOW_MS)
        wakePoll()
    }

    private fun wakePoll() {
        pollWakeSignal.trySend(Unit)
        onPollWake()
    }

    /** 重置空闲流量计时基准（服务启动/唤醒/回到前台时调用）。 */
    fun markTrafficActiveNow(nowElapsedMs: Long = currentElapsedMs()) {
        _lastActiveTrafficAtMs.value = nowElapsedMs
    }

    private fun currentElapsedMs(): Long = clockMs()

    /** 更新指定运行时实例的用户可读显示名称（用于重命名后保持诊断日志可读）。 */
    internal fun updateDisplayName(
        networkId: String,
        displayName: String,
    ) {
        if (displayName.isNotBlank()) {
            displayNames[networkId] = displayName
        }
    }

    private fun displayLabel(networkId: String): String = displayNames[networkId]?.takeIf { it.isNotBlank() } ?: networkId

    /** 启动单个网络实例。 */
    suspend fun start(
        network: SavedNetwork,
        toml: String,
        resetIdleClock: Boolean = true,
        enableFastBootstrap: Boolean = true,
    ): Result<Unit> =
        startBatch(
            entries = listOf(network to toml),
            resetIdleClock = resetIdleClock,
            enableFastBootstrap = enableFastBootstrap,
        ).getValue(network.id)

    /**
     * 原子重启单个网络实例：单次持有 [mutex] 完成核心实例替换，不在停启之间发射 [InstanceState.Stopped]
     * 或 [InstanceState.Starting]，亦不中断轮询协程；重启期间保留既有 [NetworkInstanceRunningInfo] 快照，
     * 待新实例启动后由下一拍轮询刷新实时拓扑，失败时直接跃迁到 [InstanceState.Error]。
     */
    suspend fun restart(
        network: SavedNetwork,
        toml: String,
    ): Result<Unit> =
        mutex.withLock {
            withContext(ioDispatcher) {
                val instanceId = network.id
                val label = network.config.networkName.ifBlank { instanceId }
                displayNames[instanceId] = label
                val preservedInfo = (_states.value[instanceId] as? InstanceState.Running)?.info ?: NetworkInstanceRunningInfo()
                emitEvent("重启实例 $label")
                restartingInstances.add(instanceId)
                val result =
                    try {
                        val keep = runningInstances.toMutableSet().apply { remove(instanceId) }
                        val syncResult = runCatching { syncCoreInstances(keep) }
                        if (syncResult.isFailure) {
                            val err = syncResult.exceptionOrNull()!!
                            coreSynced = false
                            runningInstances.remove(instanceId)
                            instanceExpectsVirtualIpv4.remove(instanceId)
                            val msg = err.message ?: "restart failed"
                            updateInstanceState(instanceId, InstanceState.Error(msg))
                            emitEvent("实例 $label 重启失败: $msg", DiagnosticLogLevel.ERROR)
                            if (runningInstances.isEmpty()) stopPolling()
                            return@withContext Result.failure(err)
                        }
                        coreSynced = true
                        runCatching {
                            val rc = activeBridge().runNetworkInstance(toml)
                            if (rc != 0) {
                                val err = activeBridge().getLastError() ?: "unknown error (rc=$rc)"
                                throw IllegalStateException(err)
                            }
                            instanceExpectsVirtualIpv4[instanceId] = expectsVirtualIpv4(network.config)
                            runningInstances.add(instanceId)
                            Unit
                        }.onSuccess {
                            updateInstanceState(instanceId, InstanceState.Running(preservedInfo))
                            emitEvent("实例 $label 已重启")
                        }.onFailure { err ->
                            coreSynced = false
                            runningInstances.remove(instanceId)
                            instanceExpectsVirtualIpv4.remove(instanceId)
                            val msg = err.message ?: "restart failed"
                            updateInstanceState(instanceId, InstanceState.Error(msg))
                            emitEvent("实例 $label 重启失败: $msg", DiagnosticLogLevel.ERROR)
                            if (runningInstances.isEmpty()) stopPolling()
                        }
                    } finally {
                        restartingInstances.remove(instanceId)
                        lastRawPollJson = null
                    }
                if (result.isSuccess) {
                    idleBackoffSteps = 0
                    lastTotalTrafficBytes = -1L
                    lastTrafficSampleAtMs = 0L
                    lastRawPollJson = null
                    markTrafficActiveNow()
                    markFastBootstrap(FAST_BOOTSTRAP_WINDOW_MS)
                    startPolling()
                    wakePoll()
                }
                result
            }
        }

    /**
     * 批量启动网络实例：单次持锁，必要时仅在循环前同步一次核心实例集，
     * 串行调用 `runNetworkInstance` 并合并状态发射、轮询启动与单次唤醒信号。
     */
    suspend fun startBatch(
        entries: List<Pair<SavedNetwork, String>>,
        resetIdleClock: Boolean = true,
        enableFastBootstrap: Boolean = true,
    ): Map<String, Result<Unit>> {
        if (entries.isEmpty()) return emptyMap()
        return mutex.withLock {
            withContext(ioDispatcher) {
                val results = LinkedHashMap<String, Result<Unit>>(entries.size)
                val startingUpdates = LinkedHashMap<String, InstanceState>(entries.size)
                for ((network, _) in entries) {
                    val instanceId = network.id
                    val label = network.config.networkName.ifBlank { instanceId }
                    displayNames[instanceId] = label
                    startingUpdates[instanceId] = InstanceState.Starting
                    emitEvent("启动实例 $label")
                }
                _states.value = _states.value + startingUpdates
                _topologyStates.value = _topologyStates.value + startingUpdates

                // 清理核心中遗留的孤儿实例：此前启动失败的实例仍注册在核心里，
                // 不清理的话重试会报 "instance already exists"。只保留我们仍在管理的实例。
                if (!coreSynced) {
                    runCatching { syncCoreInstances(runningInstances) }
                        .onSuccess { coreSynced = true }
                }

                var startedAny = false
                val finalUpdates = LinkedHashMap<String, InstanceState>(entries.size)
                for ((network, toml) in entries) {
                    val instanceId = network.id
                    val label = displayLabel(instanceId)
                    val result =
                        runCatching {
                            val rc = activeBridge().runNetworkInstance(toml)
                            if (rc != 0) {
                                val err = activeBridge().getLastError() ?: "unknown error (rc=$rc)"
                                throw IllegalStateException(err)
                            }
                            instanceExpectsVirtualIpv4[instanceId] = expectsVirtualIpv4(network.config)
                            runningInstances.add(instanceId)
                            startedAny = true
                            Unit
                        }.onSuccess {
                            finalUpdates[instanceId] = InstanceState.Running(NetworkInstanceRunningInfo())
                            emitEvent("实例 $label 已启动")
                        }.onFailure { err ->
                            coreSynced = false
                            instanceExpectsVirtualIpv4.remove(instanceId)
                            val msg = err.message ?: "start failed"
                            finalUpdates[instanceId] = InstanceState.Error(msg)
                            emitEvent("实例 $label 启动失败: $msg", DiagnosticLogLevel.ERROR)
                        }
                    results[instanceId] = result
                }
                _states.value = _states.value + finalUpdates
                _topologyStates.value = _topologyStates.value + finalUpdates

                if (startedAny) {
                    idleBackoffSteps = 0
                    lastTotalTrafficBytes = -1L
                    lastTrafficSampleAtMs = 0L
                    lastRawPollJson = null
                    if (resetIdleClock || _lastActiveTrafficAtMs.value <= 0L) {
                        markTrafficActiveNow()
                    }
                    if (enableFastBootstrap) {
                        markFastBootstrap(FAST_BOOTSTRAP_WINDOW_MS)
                    }
                    startPolling()
                    wakePoll()
                }
                results
            }
        }
    }

    /** 停止指定实例（保留其他运行中实例）。 */
    suspend fun stop(networkId: String) =
        mutex.withLock {
            withContext(ioDispatcher) {
                val label = displayLabel(networkId)
                val keep = runningInstances.toMutableSet().apply { remove(networkId) }
                runCatching { syncCoreInstances(keep) }
                    .onSuccess {
                        coreSynced = true
                        runningInstances.remove(networkId)
                        instanceExpectsVirtualIpv4.remove(networkId)
                        lastRawPollJson = null
                        updateInstanceState(networkId, InstanceState.Stopped)
                        emitEvent("实例 $label 已停止")
                        if (runningInstances.isEmpty()) stopPolling()
                    }.onFailure {
                        coreSynced = false
                        emitEvent("停止 $label 失败: ${it.message}", DiagnosticLogLevel.ERROR)
                    }
            }
        }

    /** 批量停止指定实例集（单次 `retainNetworkInstance` JNI 调用）。 */
    suspend fun stopMany(networkIds: Collection<String>) {
        if (networkIds.isEmpty()) return
        val targets = networkIds.toSet()
        mutex.withLock {
            withContext(ioDispatcher) {
                val keep = runningInstances.toMutableSet().apply { removeAll(targets) }
                runCatching { syncCoreInstances(keep) }
                    .onSuccess {
                        coreSynced = true
                        runningInstances.removeAll(targets)
                        targets.forEach { instanceExpectsVirtualIpv4.remove(it) }
                        lastRawPollJson = null
                        val updated = _states.value.toMutableMap()
                        val updatedTopology = _topologyStates.value.toMutableMap()
                        for (id in targets) {
                            updated[id] = InstanceState.Stopped
                            updatedTopology[id] = InstanceState.Stopped
                        }
                        _states.value = updated
                        _topologyStates.value = updatedTopology
                        for (id in targets) {
                            emitEvent("实例 ${displayLabel(id)} 已停止")
                        }
                        if (runningInstances.isEmpty()) stopPolling()
                    }.onFailure {
                        coreSynced = false
                        val labels = targets.joinToString(", ") { id -> displayLabel(id) }
                        emitEvent("批量停止 $labels 失败: ${it.message}", DiagnosticLogLevel.ERROR)
                    }
            }
        }
    }

    /** 将指定实例标记为失败并从核心停止（用于连接超时/无网络等控制器侧判定）；可选在 [mutex] 内通过 [shouldProceed] 校验生命周期代际，避免过期失败回调误伤新实例。 */
    suspend fun failInstance(
        networkId: String,
        message: String,
        shouldProceed: () -> Boolean = { true },
    ) = mutex.withLock {
        withContext(ioDispatcher) {
            if (!shouldProceed()) return@withContext
            val label = displayLabel(networkId)
            val keep = runningInstances.toMutableSet().apply { remove(networkId) }
            runCatching { syncCoreInstances(keep) }
                .onSuccess { coreSynced = true }
                .onFailure {
                    coreSynced = false
                    runIgnoringExceptions { Log.w(TAG, "停止失败实例 $label 异常: ${it.message}") }
                }
            runningInstances.remove(networkId)
            instanceExpectsVirtualIpv4.remove(networkId)
            lastRawPollJson = null
            updateInstanceState(networkId, InstanceState.Error(message))
            emitEvent("实例 $label 连接失败: $message", DiagnosticLogLevel.ERROR)
            if (runningInstances.isEmpty()) stopPolling()
        }
    }

    private fun syncCoreInstances(keep: Set<String>) {
        if (keep.isEmpty()) {
            activeBridge().stopAllInstances()
        } else {
            activeBridge().retainNetworkInstance(keep.toTypedArray())
        }
    }

    /** 停止全部；可选在 [mutex] 内通过 [shouldProceed] 校验生命周期纪元，避免过期清理误杀新启动实例。 */
    suspend fun stopAll(shouldProceed: () -> Boolean = { true }) =
        mutex.withLock {
            withContext(ioDispatcher) {
                if (!shouldProceed()) return@withContext
                runCatching { activeBridge().stopAllInstances() }
                    .onSuccess {
                        coreSynced = true
                        runningInstances.clear()
                        instanceExpectsVirtualIpv4.clear()
                        _states.value = _states.value.mapValues { InstanceState.Stopped as InstanceState }
                        _topologyStates.value = _topologyStates.value.mapValues { InstanceState.Stopped as InstanceState }
                        emitEvent("全部实例已停止")
                        stopPolling()
                    }.onFailure {
                        coreSynced = false
                    }
            }
        }

    private fun updateInstanceState(
        name: String,
        state: InstanceState,
    ) {
        _states.value = _states.value + (name to state)
        _topologyStates.value = _topologyStates.value + (name to state)
    }

    internal fun registerRunningInstance(
        name: String,
        info: NetworkInstanceRunningInfo = NetworkInstanceRunningInfo(),
    ) {
        instanceExpectsVirtualIpv4.remove(name)
        runningInstances.add(name)
        lastRawPollJson = null
        updateInstanceState(name, InstanceState.Running(info))
    }

    internal fun trackedVirtualIpv4Expectation(networkId: String): Boolean? = instanceExpectsVirtualIpv4[networkId]

    /** 取消引擎内部协程作用域，供宿主销毁时清理资源。 */
    fun shutdown() {
        stopPolling()
        scope.cancel()
    }

    private fun markFastBootstrap(durationMs: Long) {
        val target = currentElapsedMs() + durationMs
        if (target > fastBootstrapUntilMs) {
            fastBootstrapUntilMs = target
        }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob =
            scope.launch {
                while (isActive && runningInstances.isNotEmpty()) {
                    val intervalMs = currentPollIntervalMs()
                    withTimeoutOrNull(intervalMs) {
                        pollWakeSignal.receive()
                    }
                    if (!isActive || runningInstances.isEmpty()) break
                    pollMutex.withLock {
                        if (!isActive || runningInstances.isEmpty()) return@withLock
                        runCatching { pollOnce() }.onFailure {
                            emitEvent("状态轮询失败: ${it.message}", DiagnosticLogLevel.WARN)
                        }
                    }
                }
            }
    }

    /** 重置通知栏流量摘要缓存与节流计时（重连或会话停止时调用）。 */
    internal fun resetNotificationTrafficSummary() {
        lastObservedRxBytes = 0L
        lastObservedTxBytes = 0L
        lastTrafficNotificationEmitAtMs = 0L
        _notificationTrafficSummary.value = null
    }

    private fun maybeEmitTrafficNotificationSummary(
        rxBytes: Long,
        txBytes: Long,
        nowElapsed: Long,
    ) {
        if (!isScreenInteractive) return
        val summary = formatTrafficSummary(rxBytes, txBytes) ?: return
        if (summary == _notificationTrafficSummary.value) return
        val prevEmitAt = lastTrafficNotificationEmitAtMs
        val throttleElapsed =
            prevEmitAt <= 0L ||
                nowElapsed < prevEmitAt ||
                nowElapsed - prevEmitAt >= NOTIFICATION_TRAFFIC_THROTTLE_MS
        if (!throttleElapsed) return
        lastTrafficNotificationEmitAtMs = nowElapsed
        _notificationTrafficSummary.value = summary
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        idleBackoffSteps = 0
        fastBootstrapUntilMs = 0L
        lastRawPollJson = null
        resetNotificationTrafficSummary()
    }

    internal fun currentPollIntervalMs(): Long {
        val nowElapsed = currentElapsedMs()
        val inFastWindow = nowElapsed in 1 until fastBootstrapUntilMs
        val currentMap = _states.value
        val allSettled =
            runningInstances.all { name ->
                when (val s = currentMap[name]) {
                    is InstanceState.Running -> {
                        val expectsIpv4 = instanceExpectsVirtualIpv4[name] ?: true
                        !expectsIpv4 || s.info.myNodeInfo?.virtualIpv4 != null
                    }

                    is InstanceState.Error -> {
                        true
                    }

                    else -> {
                        false
                    }
                }
            }
        return computePollIntervalMs(
            isForeground = isForeground,
            isLiveTelemetryActive = isLiveTelemetryRoute,
            inFastWindow = inFastWindow,
            allSettled = allSettled,
            idleBackoffSteps = idleBackoffSteps,
            isScreenInteractive = isScreenInteractive,
        )
    }

    internal fun pollOnce() {
        if (runningInstances.isEmpty()) return
        val raw = activeBridge().collectNetworkInfos(MAX_INSTANCES) ?: return
        if (raw == lastRawPollJson) {
            val nowElapsed = currentElapsedMs()
            val prevAt = lastTrafficSampleAtMs
            if (lastTotalTrafficBytes >= 0L &&
                (prevAt <= 0L || nowElapsed < prevAt || nowElapsed - prevAt >= MIN_TRAFFIC_SAMPLE_WINDOW_MS)
            ) {
                lastTrafficSampleAtMs = nowElapsed
            }
            maybeEmitTrafficNotificationSummary(lastObservedRxBytes, lastObservedTxBytes, nowElapsed)
            if (!isLiveTelemetryEffective) {
                idleBackoffSteps = (idleBackoffSteps + 1).coerceAtMost(MAX_IDLE_BACKOFF_STEPS)
            }
            return
        }
        val parsed =
            runCatching {
                decodeRuntimeInfos(raw)
            }.onFailure {
                runIgnoringExceptions { Log.w(TAG, "运行信息解析失败: ${it.message}") }
                diagnosticLogStore?.w(TAG, "运行信息解析失败: ${it.message}")
            }.getOrNull() ?: return

        lastRawPollJson = raw
        applyPolledInfos(parsed.map)
    }

    internal fun applyPolledInfos(
        infos: Map<String, NetworkInstanceRunningInfo>,
        nowElapsed: Long = currentElapsedMs(),
    ) {
        if (runningInstances.isEmpty()) return

        val liveTelemetry = isLiveTelemetryEffective
        val oldStates = _states.value
        val oldTopologyStates = _topologyStates.value
        var newStates: MutableMap<String, InstanceState>? = null
        var newTopologyStates: MutableMap<String, InstanceState>? = null
        var topologyChanged = false
        var rxBytes = 0L
        var txBytes = 0L
        var peerCount = 0

        for ((name, info) in infos) {
            if (name !in runningInstances || name in restartingInstances) continue
            val nextState =
                if (info.running) {
                    for (peer in info.peers) {
                        if (peer.conns.isNotEmpty()) {
                            peerCount++
                            for (conn in peer.conns) {
                                val stats = conn.stats ?: continue
                                rxBytes += stats.rxBytesLong
                                txBytes += stats.txBytesLong
                            }
                        }
                    }
                    InstanceState.Running(info)
                } else {
                    coreSynced = false
                    runningInstances.remove(name)
                    instanceExpectsVirtualIpv4.remove(name)
                    val errMsg = info.errorMsg ?: notRunningMessage
                    emitEvent("实例 ${displayLabel(name)} 异常停止: $errMsg", DiagnosticLogLevel.ERROR)
                    InstanceState.Error(errMsg)
                }
            val prevTopologyState = oldTopologyStates[name]
            if (!isSameTopologyState(prevTopologyState, nextState)) {
                topologyChanged = true
                if (newTopologyStates == null) newTopologyStates = oldTopologyStates.toMutableMap()
                newTopologyStates[name] = nextState
            }
            val prevState = oldStates[name]
            if (liveTelemetry && prevState != nextState) {
                if (newStates == null) newStates = oldStates.toMutableMap()
                newStates[name] = nextState
            }
        }
        if (runningInstances.isEmpty()) {
            stopPolling()
        } else {
            val totalBytes = rxBytes + txBytes
            lastObservedRxBytes = rxBytes
            lastObservedTxBytes = txBytes
            maybeEmitTrafficNotificationSummary(rxBytes, txBytes, nowElapsed)
            val prev = lastTotalTrafficBytes
            val prevAt = lastTrafficSampleAtMs
            when {
                prev < 0L || prevAt <= 0L || totalBytes < prev || nowElapsed < prevAt -> {
                    lastTotalTrafficBytes = totalBytes
                    lastTrafficSampleAtMs = nowElapsed
                }

                nowElapsed - prevAt >= MIN_TRAFFIC_SAMPLE_WINDOW_MS -> {
                    val deltaBytes = totalBytes - prev
                    val deltaMs = nowElapsed - prevAt
                    // 每次采样都滚动基线，避免极小保活包跨多个周期累加后误触发唤醒。
                    lastTotalTrafficBytes = totalBytes
                    lastTrafficSampleAtMs = nowElapsed
                    if (isActiveTrafficBurst(deltaBytes, deltaMs, peerCount)) {
                        markTrafficActiveNow(nowElapsed)
                    }
                }
            }
        }

        if (newTopologyStates != null) {
            _topologyStates.value = newTopologyStates
        }

        if (liveTelemetry) {
            idleBackoffSteps = 0
            if (newStates != null) {
                _states.value = newStates
            }
        } else {
            // 非实时遥测态（后台/息屏或非遥测页面）：仅在运行状态、虚拟 IP、路由网段或节点连接态变化时发射 StateFlow，
            // 屏蔽纯 rxBytes/txBytes/latency 计数器跳动引起的无效锁竞争与重组唤醒。
            if (topologyChanged) {
                idleBackoffSteps = 0
                val bgStates = oldStates.toMutableMap()
                for ((name, info) in infos) {
                    if (name in restartingInstances) continue
                    if (info.running) {
                        if (name in runningInstances) {
                            bgStates[name] = InstanceState.Running(info)
                        }
                    } else if (name in oldStates && oldStates[name] !is InstanceState.Error) {
                        bgStates[name] = InstanceState.Error(info.errorMsg ?: notRunningMessage)
                    }
                }
                _states.value = bgStates
            } else {
                idleBackoffSteps = (idleBackoffSteps + 1).coerceAtMost(MAX_IDLE_BACKOFF_STEPS)
            }
        }
    }

    private fun emitEvent(
        message: String,
        level: DiagnosticLogLevel = DiagnosticLogLevel.INFO,
    ) {
        diagnosticLogStore?.append(level = level, tag = TAG, message = message)
    }

    companion object {
        /** JVM 单元测试注入无 JNI 桩实现；生产环境始终为 null 并直连 [JniNativeEngineBridge]。 */
        @Volatile
        internal var nativeBridgeForTest: NativeEngineBridge? = null

        private const val TAG = "EasyTierEngine"
        internal const val FAST_POLL_INTERVAL_MS = 500L
        internal const val FOREGROUND_POLL_INTERVAL_MS = 2_000L
        internal const val BG_CONVERGING_POLL_INTERVAL_MS = 5_000L
        internal const val BG_IDLE_POLL_INTERVAL_MS = 30_000L
        internal const val BG_DEEP_IDLE_POLL_INTERVAL_MS = 60_000L
        internal const val BG_SCREEN_OFF_POLL_INTERVAL_MS = 300_000L

        private const val FAST_BOOTSTRAP_WINDOW_MS = 12_000L
        private const val NETWORK_HANDOFF_WINDOW_MS = 8_000L
        internal const val MAX_BG_CONVERGING_STEPS = 12
        private const val MAX_IDLE_BACKOFF_STEPS = MAX_BG_CONVERGING_STEPS + 3
        private const val MAX_INSTANCES = 16
        internal const val MIN_TRAFFIC_SAMPLE_WINDOW_MS = 1_000L
        internal const val NOTIFICATION_TRAFFIC_THROTTLE_MS = 5_000L
        internal const val MIN_ACTIVE_BURST_BYTES = 2_048L
        internal const val IDLE_BASE_NOISE_BYTES_PER_SEC = 1_024L
        internal const val IDLE_NOISE_BYTES_PER_PEER_SEC = 256L

        internal fun formatTrafficSummary(
            rxBytes: Long,
            txBytes: Long,
        ): String? {
            if (rxBytes <= 0L && txBytes <= 0L) return null
            return "↓ ${Format.bytes(rxBytes.coerceAtLeast(0L))}  ↑ ${Format.bytes(txBytes.coerceAtLeast(0L))}"
        }

        /**
         * 判断一个采样窗口内的总流量增量是否属于有效业务流量。
         *
         * 相比固定 4KB 绝对值阈值，按采样时长与节点数线性放宽底噪预算，
         * 避免多节点 mesh 的 ping / OSPF 路由同步 / 重连握手底噪永久阻止息屏休眠。
         */
        internal fun isActiveTrafficBurst(
            deltaBytes: Long,
            deltaMs: Long,
            peerCount: Int,
        ): Boolean {
            if (deltaBytes < MIN_ACTIVE_BURST_BYTES || deltaMs <= 0L) return false
            val budgetBytesPerSec =
                IDLE_BASE_NOISE_BYTES_PER_SEC +
                    peerCount.coerceAtLeast(0) * IDLE_NOISE_BYTES_PER_PEER_SEC
            val thresholdBytes = (budgetBytesPerSec * deltaMs) / 1_000L
            return deltaBytes >= maxOf(MIN_ACTIVE_BURST_BYTES, thresholdBytes)
        }

        /** 判断给定网络配置在运行时是否预期分配虚拟 IPv4 地址。 */
        internal fun expectsVirtualIpv4(config: NetworkConfig): Boolean =
            config.noTun != true && (config.dhcp || !config.virtualIpv4.isNullOrBlank())

        /** 纯函数：计算下一拍轮询间隔（ms）。 */
        internal fun computePollIntervalMs(
            isForeground: Boolean,
            inFastWindow: Boolean,
            allSettled: Boolean,
            idleBackoffSteps: Int,
            isLiveTelemetryActive: Boolean = true,
            isScreenInteractive: Boolean = true,
        ): Long =
            when {
                inFastWindow && !allSettled -> {
                    FAST_POLL_INTERVAL_MS
                }

                isForeground && isLiveTelemetryActive -> {
                    FOREGROUND_POLL_INTERVAL_MS
                }

                !allSettled -> {
                    when {
                        idleBackoffSteps < MAX_BG_CONVERGING_STEPS -> {
                            BG_CONVERGING_POLL_INTERVAL_MS
                        }

                        idleBackoffSteps < MAX_BG_CONVERGING_STEPS + 2 -> {
                            BG_IDLE_POLL_INTERVAL_MS
                        }

                        !isScreenInteractive && idleBackoffSteps >= MAX_BG_CONVERGING_STEPS + 3 -> {
                            BG_SCREEN_OFF_POLL_INTERVAL_MS
                        }

                        else -> {
                            BG_DEEP_IDLE_POLL_INTERVAL_MS
                        }
                    }
                }

                !isScreenInteractive && idleBackoffSteps >= 3 -> {
                    BG_SCREEN_OFF_POLL_INTERVAL_MS
                }

                idleBackoffSteps >= 2 -> {
                    BG_DEEP_IDLE_POLL_INTERVAL_MS
                }

                else -> {
                    BG_IDLE_POLL_INTERVAL_MS
                }
            }

        private data class RouteTopologyKey(
            val peerId: Long,
            val ipv4Addr: Ipv4Inet?,
            val nextHopPeerId: Long,
            val cost: Long,
            val proxyCidrs: List<String>,
            val hostname: String,
        )

        private fun isSameRouteFields(
            ra: Route,
            rb: Route,
        ): Boolean =
            ra.peerId == rb.peerId &&
                ra.ipv4Addr == rb.ipv4Addr &&
                ra.nextHopPeerId == rb.nextHopPeerId &&
                ra.cost == rb.cost &&
                ra.proxyCidrs == rb.proxyCidrs &&
                ra.hostname == rb.hostname

        /**
         * 判断两个实例状态在「核心拓扑与连接可用性」层面是否一致（忽略字节计数与微秒延迟抖动）。
         */
        internal fun isSameTopologyState(
            prev: InstanceState?,
            next: InstanceState?,
        ): Boolean {
            if (prev === next) return true
            if (prev == null || next == null || prev::class != next::class) return false
            return when (prev) {
                is InstanceState.Stopped, is InstanceState.Starting -> {
                    true
                }

                is InstanceState.Error -> {
                    prev.message == (next as InstanceState.Error).message
                }

                is InstanceState.Running -> {
                    val a = prev.info
                    val b = (next as InstanceState.Running).info
                    a.running == b.running &&
                        a.errorMsg == b.errorMsg &&
                        a.devName == b.devName &&
                        a.myNodeInfo?.virtualIpv4 == b.myNodeInfo?.virtualIpv4 &&
                        (a.peers.isNotEmpty() || a.routes.isNotEmpty()) ==
                        (b.peers.isNotEmpty() || b.routes.isNotEmpty()) &&
                        a.routes.size == b.routes.size &&
                        hasSameRouteTopology(a, b)
                }
            }
        }

        private fun hasSameRouteTopology(
            a: NetworkInstanceRunningInfo,
            b: NetworkInstanceRunningInfo,
        ): Boolean {
            val routesA = a.routes
            val routesB = b.routes
            if (routesA.size != routesB.size) return false
            var mismatchIndex = -1
            for (i in routesA.indices) {
                if (!isSameRouteFields(routesA[i], routesB[i])) {
                    mismatchIndex = i
                    break
                }
            }
            if (mismatchIndex == -1) return true
            if (routesA.size <= 1) return false

            // 仅在多路由顺序可能漂移时回退到无序多重集比对，常规有序情况零分配。
            val remaining = routesA.size - mismatchIndex
            val counts = HashMap<RouteTopologyKey, Int>(remaining * 2)
            for (i in mismatchIndex until routesA.size) {
                val r = routesA[i]
                val key = RouteTopologyKey(r.peerId, r.ipv4Addr, r.nextHopPeerId, r.cost, r.proxyCidrs, r.hostname)
                counts[key] = (counts[key] ?: 0) + 1
            }
            for (i in mismatchIndex until routesB.size) {
                val r = routesB[i]
                val key = RouteTopologyKey(r.peerId, r.ipv4Addr, r.nextHopPeerId, r.cost, r.proxyCidrs, r.hostname)
                val count = counts[key] ?: return false
                if (count == 1) counts.remove(key) else counts[key] = count - 1
            }
            return counts.isEmpty()
        }
    }
}
