package com.easytier.android.ui.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 轻量级桌面小组件状态同步器：
 * - 仅在已放置小组件时按需启动，避免冷启动时提前构造 AppContainer 或 VpnController；
 * - 未启动 VPN 服务时只监听 NetworksRepository 与 vpnControllerInitialized，绝不提前构造 VpnController / EasyTierEngine；
 * - 对 WidgetSnapshot 做 distinctUntilChanged 去重，并通过共享快照缓存与 collectLatest 合并高频状态抖动。
 */
internal object EasyTierWidgetUpdater {
    private const val TAG = "EasyTierWidgetUpdater"

    private val lock = Any()
    private var observeJob: Job? = null
    private val latestSnapshot = AtomicReference<WidgetSnapshot?>(null)
    private val skipNextEmission = AtomicBoolean(false)

    internal fun cachedSnapshot(): WidgetSnapshot? = latestSnapshot.get()

    fun hasPlacedWidgets(context: Context): Boolean =
        runCatching {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, EasyTierWidgetReceiver::class.java)
            manager.getAppWidgetIds(component).isNotEmpty()
        }.getOrDefault(false)

    fun ensureStartedIfWidgetsPlaced(context: Context) {
        if (!hasPlacedWidgets(context)) return
        ensureStarted(context)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun ensureStarted(
        context: Context,
        scopeOverride: CoroutineScope? = null,
        skipInitialEmission: Boolean = true,
        onUpdate: suspend (Context) -> Unit = { ctx ->
            EasyTierGlanceWidget().updateAll(ctx)
        },
    ) {
        val app = context.applicationContext as? EasyTierApp ?: return
        synchronized(lock) {
            if (!skipInitialEmission) {
                skipNextEmission.set(false)
            }
            if (observeJob?.isActive == true) return
            skipNextEmission.set(skipInitialEmission)
            val scope = scopeOverride ?: app.applicationScope
            observeJob =
                scope.launch {
                    val currentJob = coroutineContext[Job]
                    val container = app.container
                    val runtimeFlow =
                        container.vpnControllerInitialized.flatMapLatest { initialized ->
                            if (initialized || container.isVpnControllerInitialized) {
                                val controller = container.vpnController
                                combine(
                                    controller.lifecycleState,
                                    controller.isSleeping,
                                    container.engine.topologyStates,
                                ) { lifecycleState, isSleeping, states ->
                                    WidgetRuntimeSnapshot(
                                        lifecycleState = lifecycleState,
                                        isSleeping = isSleeping,
                                        instanceStates = states,
                                    )
                                }
                            } else {
                                flowOf(WidgetRuntimeSnapshot())
                            }
                        }
                    combine(
                        runtimeFlow,
                        container.networksRepository.networks,
                    ) { runtime, networks ->
                        resolveWidgetSnapshot(runtime, networks)
                    }.distinctUntilChanged()
                        .collectLatest { snapshot ->
                            val isCurrent =
                                synchronized(lock) {
                                    if (observeJob === currentJob) {
                                        latestSnapshot.set(snapshot)
                                        true
                                    } else {
                                        false
                                    }
                                }
                            if (!isCurrent) return@collectLatest
                            // 默认跳过订阅瞬间的首帧，由小组件自身 provideGlance 负责首次绘制；
                            // 冷启动交互写状态时允许首帧直出，避免丢弃首次变更。
                            if (skipNextEmission.compareAndSet(true, false)) {
                                return@collectLatest
                            }
                            runCatching { onUpdate(app) }
                                .onFailure { err ->
                                    if (err is CancellationException) throw err
                                    Log.w(TAG, "Failed to update Glance widgets", err)
                                }
                        }
                }
        }
    }

    fun stop() {
        val jobToCancel =
            synchronized(lock) {
                val job = observeJob
                observeJob = null
                latestSnapshot.set(null)
                skipNextEmission.set(false)
                job
            }
        jobToCancel?.cancel()
    }

    internal val isRunning: Boolean
        get() = synchronized(lock) { observeJob?.isActive == true }
}
