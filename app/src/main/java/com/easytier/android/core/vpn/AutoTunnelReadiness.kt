package com.easytier.android.core.vpn

import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings

/**
 * 自动隧道统一就绪状态（供快捷磁贴、设置页摘要、自动隧道设置页与前台常驻通知共享）。
 *
 * 状态按优先级有序排列：
 * 1. [OFF]：总开关关闭（且不要求展示离线阻塞原因时）；
 * 2. [NO_ENABLED_NETWORK]：未勾选任何已保存网络且无有效触发目标映射；
 * 3. [NO_TRIGGERS_ENABLED]：三个网络触发开关与 SSID 映射均已关闭/为空；
 * 4. [LOCATION_SERVICES_OFF] / [FOREGROUND_ONLY] / [DENIED]：Wi-Fi 定位就绪降级（仅传输层模式）；
 * 5. [WATCHING]：完全就绪，正在后台监听 Wi-Fi SSID 与传输层变化。
 */
internal enum class AutoTunnelReadiness {
    OFF,
    NO_ENABLED_NETWORK,
    NO_TRIGGERS_ENABLED,
    LOCATION_SERVICES_OFF,
    FOREGROUND_ONLY,
    DENIED,
    WATCHING,
    ;

    /** 快捷设置磁贴是否应呈现为激活态（仅在已开启且至少存在一个有效目标网络与触发规则时为 true）。 */
    val isTileActive: Boolean
        get() =
            when (this) {
                OFF,
                NO_ENABLED_NETWORK,
                NO_TRIGGERS_ENABLED,
                -> false

                LOCATION_SERVICES_OFF,
                FOREGROUND_ONLY,
                DENIED,
                WATCHING,
                -> true
            }
}

/** 是否至少启用了一个自动隧道网络触发开关（不受信任 Wi-Fi / 移动数据 / 以太网 / Wi-Fi SSID 映射）。 */
internal fun hasAnyAutoTunnelTrigger(settings: AppSettings): Boolean =
    settings.autoTunnelOnUntrustedWifi ||
        settings.autoTunnelOnMobileData ||
        settings.autoTunnelOnEthernet ||
        settings.wifiSsidNetworkMappings.isNotEmpty()

/**
 * 纯函数：判断当前是否存在至少一个可供自动隧道启动的有效目标网络。
 *
 * 以下任一条件成立即返回 true：
 * 1. 至少有一个已保存网络处于全局勾选态（`enabled == true`）；
 * 2. 至少有一个已启用的传输层触发条件（不受信任 Wi-Fi / 移动数据 / 以太网）或 Wi-Fi SSID 映射
 *    指向仍然存在于 [savedNetworks] 中的目标网络 ID。
 */
internal fun hasEffectiveAutoTunnelTarget(
    settings: AppSettings,
    savedNetworks: List<SavedNetwork>,
): Boolean {
    if (savedNetworks.isEmpty()) return false
    if (savedNetworks.any { it.enabled }) return true

    val savedNetworkIds = savedNetworks.mapTo(HashSet()) { it.id }

    fun hasValidTarget(targetId: String?): Boolean {
        val normalized = targetId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return normalized in savedNetworkIds
    }

    if (settings.autoTunnelOnUntrustedWifi && hasValidTarget(settings.autoTunnelUntrustedWifiNetworkId)) {
        return true
    }
    if (settings.autoTunnelOnMobileData && hasValidTarget(settings.autoTunnelMobileDataNetworkId)) {
        return true
    }
    if (settings.autoTunnelOnEthernet && hasValidTarget(settings.autoTunnelEthernetNetworkId)) {
        return true
    }
    return settings.wifiSsidNetworkMappings.values.any(::hasValidTarget)
}

/**
 * 纯函数：根据 [AppSettings]、已保存网络列表与 [WifiLocationPermissionState] 解析统一的自动隧道就绪状态。
 *
 * @param reportBlockersWhenOff 为 true 时（如快捷设置磁贴），即使总开关当前关闭，也会优先呈现
 *   [AutoTunnelReadiness.NO_ENABLED_NETWORK] 或 [AutoTunnelReadiness.NO_TRIGGERS_ENABLED] 以便用户直观看到无法启用的原因。
 */
internal fun resolveAutoTunnelReadiness(
    settings: AppSettings,
    savedNetworks: List<SavedNetwork>,
    permissionState: WifiLocationPermissionState,
    reportBlockersWhenOff: Boolean = false,
): AutoTunnelReadiness =
    resolveAutoTunnelReadiness(
        settings = settings,
        hasTargetNetwork = hasEffectiveAutoTunnelTarget(settings, savedNetworks),
        permissionState = permissionState,
        reportBlockersWhenOff = reportBlockersWhenOff,
    )

/**
 * 纯函数：根据 [AppSettings]、预计算的有效目标网络标记与 [WifiLocationPermissionState] 解析统一的自动隧道就绪状态。
 *
 * @param reportBlockersWhenOff 为 true 时（如快捷设置磁贴），即使总开关当前关闭，也会优先呈现
 *   [AutoTunnelReadiness.NO_ENABLED_NETWORK] 或 [AutoTunnelReadiness.NO_TRIGGERS_ENABLED] 以便用户直观看到无法启用的原因。
 */
internal fun resolveAutoTunnelReadiness(
    settings: AppSettings,
    hasTargetNetwork: Boolean,
    permissionState: WifiLocationPermissionState,
    reportBlockersWhenOff: Boolean = false,
): AutoTunnelReadiness {
    if (!settings.autoTunnelEnabled && !reportBlockersWhenOff) {
        return AutoTunnelReadiness.OFF
    }
    if (!hasTargetNetwork) {
        return AutoTunnelReadiness.NO_ENABLED_NETWORK
    }
    if (!hasAnyAutoTunnelTrigger(settings)) {
        return AutoTunnelReadiness.NO_TRIGGERS_ENABLED
    }
    if (!settings.autoTunnelEnabled) {
        return AutoTunnelReadiness.OFF
    }
    return when (permissionState) {
        WifiLocationPermissionState.LOCATION_SERVICES_OFF -> AutoTunnelReadiness.LOCATION_SERVICES_OFF
        WifiLocationPermissionState.FOREGROUND_ONLY -> AutoTunnelReadiness.FOREGROUND_ONLY
        WifiLocationPermissionState.DENIED -> AutoTunnelReadiness.DENIED
        WifiLocationPermissionState.GRANTED -> AutoTunnelReadiness.WATCHING
    }
}
