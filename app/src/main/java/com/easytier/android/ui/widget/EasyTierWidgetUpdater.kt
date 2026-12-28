package com.easytier.android.ui.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.easytier.android.EasyTierApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * 轻量级桌面小组件状态同步器：
 * - 仅在已放置小组件时按需启动，避免冷启动时提前构造 AppContainer 或 VpnController；
 * - 未启动 VPN 服务时只监听 NetworksRepository 与 vpnControllerInitialized，绝不提前构造 VpnController / EasyTierEngine；
 * - 对 WidgetSnapshot 做 distinctUntilChanged 去重，过滤掉仅流量计数跳动产生的无效重绘。
 */
internal object EasyTierWidgetUpdater {
    private const val TAG = "EasyTierWidgetUpdater"

    private val lock = Any()
    private var observeJob: Job? = null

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
        onUpdate: suspend (Context) -> Unit = { ctx ->
            if (hasPlacedWidgets(ctx)) {
                EasyTierGlanceWidget().updateAll(ctx)
            }
        },
    ) {
        val app = context.applicationContext as? EasyTierApp ?: return
        synchronized(lock) {
            if (observeJob?.isActive == true) return
            val scope = scopeOverride ?: app.applicationScope
            observeJob =
                scope.launch {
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
                        // 跳过订阅瞬间的首帧，由小组件自身 provideGlance 负责首次绘制
                        .drop(1)
                        .collect {
                            runCatching { onUpdate(app) }
                                .onFailure { err -> Log.w(TAG, "Failed to update Glance widgets", err) }
                        }
                }
        }
    }

    fun stop() {
        val jobToCancel =
            synchronized(lock) {
                val job = observeJob
                observeJob = null
                job
            }
        jobToCancel?.cancel()
    }

    internal val isRunning: Boolean
        get() = synchronized(lock) { observeJob?.isActive == true }
}
