package com.easytier.android.ui.widget

import com.easytier.android.EasyTierApp
import com.easytier.android.core.engine.InstanceState
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.flow.first

internal enum class WidgetStatus {
    NO_NETWORK,
    OFF,
    STARTING,
    RUNNING,
    OFFLINE,
    SLEEPING,
}

internal enum class WidgetNetworkStatus {
    OFF,
    STARTING,
    RUNNING,
    SLEEPING,
    ERROR,
}

internal data class WidgetNetworkItem(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val status: WidgetNetworkStatus,
    val virtualIp: String? = null,
)

internal data class WidgetSnapshot(
    val serviceActive: Boolean,
    val status: WidgetStatus,
    val activeNetworkCount: Int,
    val totalNetworkCount: Int,
    val networks: List<WidgetNetworkItem>,
)

internal data class WidgetRuntimeSnapshot(
    val lifecycleState: ServiceLifecycleState = ServiceLifecycleState.Stopped,
    val isSleeping: Boolean = false,
    val instanceStates: Map<String, InstanceState> = emptyMap(),
)

internal fun resolveWidgetSnapshot(
    runtime: WidgetRuntimeSnapshot,
    savedNetworks: List<SavedNetwork>,
): WidgetSnapshot {
    val serviceActive = runtime.lifecycleState != ServiceLifecycleState.Stopped
    val enabledNetworks = savedNetworks.filter { it.enabled }
    val status =
        when {
            runtime.lifecycleState == ServiceLifecycleState.Stopped -> {
                if (enabledNetworks.isEmpty()) {
                    WidgetStatus.NO_NETWORK
                } else {
                    WidgetStatus.OFF
                }
            }

            runtime.isSleeping -> {
                WidgetStatus.SLEEPING
            }

            runtime.lifecycleState == ServiceLifecycleState.Starting -> {
                WidgetStatus.STARTING
            }

            runtime.lifecycleState == ServiceLifecycleState.Running -> {
                WidgetStatus.RUNNING
            }

            else -> {
                WidgetStatus.OFFLINE
            }
        }

    val items =
        savedNetworks.map { network ->
            val instanceState = runtime.instanceStates[network.id]
            val itemStatus =
                when {
                    !serviceActive -> {
                        WidgetNetworkStatus.OFF
                    }

                    runtime.isSleeping && network.enabled -> {
                        WidgetNetworkStatus.SLEEPING
                    }

                    instanceState is InstanceState.Running -> {
                        WidgetNetworkStatus.RUNNING
                    }

                    instanceState is InstanceState.Starting -> {
                        WidgetNetworkStatus.STARTING
                    }

                    instanceState is InstanceState.Error -> {
                        WidgetNetworkStatus.ERROR
                    }

                    else -> {
                        WidgetNetworkStatus.OFF
                    }
                }
            val virtualIp =
                if (itemStatus == WidgetNetworkStatus.RUNNING) {
                    (instanceState as? InstanceState.Running)
                        ?.info
                        ?.myNodeInfo
                        ?.virtualIpv4
                        ?.toIpString()
                        ?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            WidgetNetworkItem(
                id = network.id,
                name = network.config.networkName.ifBlank { network.id },
                enabled = network.enabled,
                status = itemStatus,
                virtualIp = virtualIp,
            )
        }

    val activeCount =
        if (serviceActive) {
            items.count {
                it.status == WidgetNetworkStatus.RUNNING ||
                    it.status == WidgetNetworkStatus.STARTING ||
                    it.status == WidgetNetworkStatus.SLEEPING
            }
        } else {
            0
        }

    return WidgetSnapshot(
        serviceActive = serviceActive,
        status = status,
        activeNetworkCount = activeCount,
        totalNetworkCount = savedNetworks.size,
        networks = items,
    )
}

internal suspend fun loadWidgetSnapshot(app: EasyTierApp): WidgetSnapshot =
    EasyTierWidgetUpdater.cachedSnapshot() ?: readWidgetSnapshot(app)

/**
 * 读取小组件所需的最新状态快照。
 * 服务未初始化时绝不构造 [com.easytier.android.core.vpn.VpnController] 或
 * [com.easytier.android.core.engine.EasyTierEngine]，仅读取已保存网络列表。
 */
internal suspend fun readWidgetSnapshot(app: EasyTierApp): WidgetSnapshot {
    val container = app.container
    val savedNetworks = container.networksRepository.networks.first()
    val runtime =
        if (container.isVpnControllerInitialized) {
            val controller = container.vpnController
            WidgetRuntimeSnapshot(
                lifecycleState = controller.lifecycleState.value,
                isSleeping = controller.isSleeping.value,
                instanceStates =
                    if (container.isEngineInitialized) {
                        container.engine.states.value
                    } else {
                        emptyMap()
                    },
            )
        } else {
            WidgetRuntimeSnapshot()
        }
    return resolveWidgetSnapshot(runtime, savedNetworks)
}
