package com.easytier.android.core.vpn

import com.easytier.android.data.store.AppSettings

/**
 * 规范化 Android 返回或用户输入的 Wi-Fi SSID：
 * - 去除首尾空白及成对双引号（Android `WifiInfo.ssid` 默认带双引号）；
 * - 过滤空串与系统占位值 `<unknown ssid>`（大小写不敏感）。
 */
internal fun normalizeWifiSsid(raw: String?): String? {
    if (raw == null) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val unquoted =
        if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
    if (unquoted.isEmpty()) return null
    if (unquoted.equals(UNKNOWN_SSID_SENTINEL, ignoreCase = true)) return null
    return unquoted
}

private const val UNKNOWN_SSID_SENTINEL = "<unknown ssid>"

/** 自动隧道规则配置投影（源自 [AppSettings]）。 */
internal data class AutoTunnelConfig(
    val enabled: Boolean = false,
    val trustedWifiSsids: Set<String> = emptySet(),
    val connectOnUntrustedWifi: Boolean = true,
    val connectOnMobileData: Boolean = true,
    val connectOnEthernet: Boolean = false,
    val stopOnNoInternet: Boolean = true,
    val pauseOnCaptivePortal: Boolean = true,
    val wifiStopDelaySec: Int = DEFAULT_WIFI_STOP_DELAY_SEC,
) {
    companion object {
        const val DEFAULT_WIFI_STOP_DELAY_SEC = 5
        const val MIN_WIFI_STOP_DELAY_SEC = 0
        const val MAX_WIFI_STOP_DELAY_SEC = 60

        fun fromAppSettings(settings: AppSettings): AutoTunnelConfig =
            AutoTunnelConfig(
                enabled = settings.autoTunnelEnabled,
                trustedWifiSsids = settings.trustedWifiSsids,
                connectOnUntrustedWifi = settings.autoTunnelOnUntrustedWifi,
                connectOnMobileData = settings.autoTunnelOnMobileData,
                connectOnEthernet = settings.autoTunnelOnEthernet,
                stopOnNoInternet = settings.autoTunnelStopOnNoInternet,
                pauseOnCaptivePortal = settings.autoTunnelPauseOnCaptivePortal,
                wifiStopDelaySec = settings.autoTunnelWifiStopDelaySec.coerceIn(MIN_WIFI_STOP_DELAY_SEC, MAX_WIFI_STOP_DELAY_SEC),
            )
    }
}

/** 物理底层网络传输类型。 */
internal enum class NetworkTransport {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER,
}

/** 用于锁定手动覆盖与去重过渡通知的网络指纹。 */
internal data class NetworkFingerprint(
    val transport: NetworkTransport,
    val wifiSsid: String?,
)

/** 自动隧道评估所需的稳定网络快照。 */
internal data class AutoTunnelNetworkState(
    val transport: NetworkTransport = NetworkTransport.NONE,
    val wifiSsid: String? = null,
    val hasInternet: Boolean = false,
    val hasValidatedInternet: Boolean = false,
    val isCaptivePortal: Boolean = false,
    val otherVpnActive: Boolean = false,
    val locationPermissionGranted: Boolean = false,
) {
    val normalizedSsid: String?
        get() = if (transport == NetworkTransport.WIFI) normalizeWifiSsid(wifiSsid) else null

    val fingerprint: NetworkFingerprint
        get() =
            NetworkFingerprint(
                transport = transport,
                wifiSsid = if (locationPermissionGranted) normalizedSsid else null,
            )
}

/** 自动隧道在某次网络切换中被阻止启动的原因（每次切换仅提示一次通知）。 */
internal enum class AutoTunnelBlockReason {
    VPN_PERMISSION_REQUIRED,
    OTHER_VPN_ACTIVE,
}

/** 自动隧道纯决策输出。 */
internal sealed interface AutoTunnelDecision {
    data object StartVpn : AutoTunnelDecision

    data class StopVpn(
        val delaySeconds: Int,
    ) : AutoTunnelDecision

    data class Skip(
        val reason: String,
    ) : AutoTunnelDecision
}

/**
 * 纯函数：根据自动隧道规则、当前网络快照、VPN 运行态、休眠态与手动覆盖标记计算下一步动作。
 */
internal fun evaluateAutoTunnelDecision(
    config: AutoTunnelConfig,
    network: AutoTunnelNetworkState,
    vpnRunning: Boolean,
    isSleeping: Boolean,
    manualOverrideActive: Boolean,
    wasOnWifi: Boolean = false,
): AutoTunnelDecision {
    if (!config.enabled) {
        return AutoTunnelDecision.Skip("disabled")
    }
    if (manualOverrideActive) {
        return AutoTunnelDecision.Skip("manual_override")
    }
    if (network.otherVpnActive) {
        return AutoTunnelDecision.Skip("other_vpn_active")
    }

    // 处于受信任 Wi-Fi 且未开启/或需要断开时，即使正在休眠也允许停止服务；
    // 但在空闲休眠态下绝不触发重新连接，避免与 ScreenSleepMonitor 冲突。
    if (config.pauseOnCaptivePortal && network.isCaptivePortal) {
        return if (vpnRunning) {
            AutoTunnelDecision.StopVpn(delaySeconds = 0)
        } else {
            AutoTunnelDecision.Skip("captive_portal")
        }
    }

    if (network.transport == NetworkTransport.NONE) {
        return if (config.stopOnNoInternet && vpnRunning) {
            val delay = if (wasOnWifi) config.wifiStopDelaySec else 0
            AutoTunnelDecision.StopVpn(delaySeconds = delay)
        } else {
            AutoTunnelDecision.Skip("no_network")
        }
    }

    if (config.stopOnNoInternet && !network.hasInternet) {
        return if (vpnRunning) {
            val delay = if (network.transport == NetworkTransport.WIFI || wasOnWifi) config.wifiStopDelaySec else 0
            AutoTunnelDecision.StopVpn(delaySeconds = delay)
        } else {
            AutoTunnelDecision.Skip("no_internet")
        }
    }

    return when (network.transport) {
        NetworkTransport.WIFI -> {
            val ssid = if (network.locationPermissionGranted) network.normalizedSsid else null
            if (!network.locationPermissionGranted || ssid == null) {
                // 位置权限被拒绝/回收或无法读取 SSID 时，安全降级为仅传输层模式：不对 Wi-Fi 盲目启停
                AutoTunnelDecision.Skip("wifi_ssid_unavailable")
            } else if (ssid in config.trustedWifiSsids) {
                if (vpnRunning) {
                    AutoTunnelDecision.StopVpn(delaySeconds = config.wifiStopDelaySec)
                } else {
                    AutoTunnelDecision.Skip("trusted_wifi")
                }
            } else if (config.connectOnUntrustedWifi) {
                if (isSleeping) {
                    AutoTunnelDecision.Skip("sleeping")
                } else if (!network.hasValidatedInternet && config.stopOnNoInternet) {
                    AutoTunnelDecision.Skip("internet_unvalidated")
                } else if (!vpnRunning) {
                    AutoTunnelDecision.StartVpn
                } else {
                    AutoTunnelDecision.Skip("already_running")
                }
            } else {
                AutoTunnelDecision.Skip("untrusted_wifi_disabled")
            }
        }

        NetworkTransport.CELLULAR -> {
            if (config.connectOnMobileData) {
                if (isSleeping) {
                    AutoTunnelDecision.Skip("sleeping")
                } else if (!network.hasValidatedInternet && config.stopOnNoInternet) {
                    AutoTunnelDecision.Skip("internet_unvalidated")
                } else if (!vpnRunning) {
                    AutoTunnelDecision.StartVpn
                } else {
                    AutoTunnelDecision.Skip("already_running")
                }
            } else {
                AutoTunnelDecision.Skip("mobile_data_disabled")
            }
        }

        NetworkTransport.ETHERNET -> {
            if (config.connectOnEthernet) {
                if (isSleeping) {
                    AutoTunnelDecision.Skip("sleeping")
                } else if (!network.hasValidatedInternet && config.stopOnNoInternet) {
                    AutoTunnelDecision.Skip("internet_unvalidated")
                } else if (!vpnRunning) {
                    AutoTunnelDecision.StartVpn
                } else {
                    AutoTunnelDecision.Skip("already_running")
                }
            } else {
                AutoTunnelDecision.Skip("ethernet_disabled")
            }
        }

        NetworkTransport.OTHER, NetworkTransport.NONE -> {
            AutoTunnelDecision.Skip("unsupported_transport")
        }
    }
}
