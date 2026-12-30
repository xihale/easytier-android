package com.easytier.android.core.vpn

import com.easytier.android.data.store.AppSettings

/**
 * 自动隧道统一就绪状态（供快捷磁贴、设置页摘要、自动隧道设置页与前台常驻通知共享）。
 *
 * 状态按优先级有序排列：
 * 1. [OFF]：总开关关闭（且不要求展示离线阻塞原因时）；
 * 2. [NO_ENABLED_NETWORK]：未勾选任何已保存网络；
 * 3. [NO_TRIGGERS_ENABLED]：三个网络触发开关均已关闭；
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

    /** 快捷设置磁贴是否应呈现为激活态（仅在已开启且至少存在一个已勾选网络与触发规则时为 true）。 */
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
 * 纯函数：根据 [AppSettings]、已勾选网络数量与 [WifiLocationPermissionState] 解析统一的自动隧道就绪状态。
 *
 * @param reportBlockersWhenOff 为 true 时（如快捷设置磁贴），即使总开关当前关闭，也会优先呈现
 *   [AutoTunnelReadiness.NO_ENABLED_NETWORK] 或 [AutoTunnelReadiness.NO_TRIGGERS_ENABLED] 以便用户直观看到无法启用的原因。
 */
internal fun resolveAutoTunnelReadiness(
    settings: AppSettings,
    enabledNetworkCount: Int,
    permissionState: WifiLocationPermissionState,
    reportBlockersWhenOff: Boolean = false,
): AutoTunnelReadiness {
    if (!settings.autoTunnelEnabled && !reportBlockersWhenOff) {
        return AutoTunnelReadiness.OFF
    }
    if (enabledNetworkCount <= 0) {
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
