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
internal const val AUTO_TUNNEL_SKIP_SCREEN_OFF_DEFERRED = "screen_off_deferred"

/** 判断规则在当前模式下是否为 `!` 开头的排除规则。 */
internal fun isExclusionWifiRule(
    rule: String,
    useWildcards: Boolean,
): Boolean = useWildcards && rule.startsWith('!')

/**
 * 使用迭代双指针通配符匹配器检查 [ssid] 是否整串匹配 [pattern]（从 [patternStart] 开始）：
 * - `*` 匹配任意长度的任意字符（含换行符）；
 * - `?` 匹配单个任意字符（含换行符）；
 * - `\` 转义紧随其后的字面字符（如 `\*`、`\?`、`\!`、`\\`），末尾孤立 `\` 匹配字面 `\`；
 * - O(1) 额外空间、零堆分配、无指数级回溯。
 */
private fun matchesWildcardPattern(
    ssid: String,
    pattern: String,
    patternStart: Int = 0,
): Boolean {
    var s = 0
    var p = patternStart
    var starPatternIdx = -1
    var starSsidIdx = 0
    val sLen = ssid.length
    val pLen = pattern.length

    while (s < sLen) {
        if (p < pLen) {
            val ch = pattern[p]
            when {
                ch == '*' -> {
                    while (p < pLen && pattern[p] == '*') {
                        p++
                    }
                    if (p == pLen) return true
                    starPatternIdx = p
                    starSsidIdx = s
                    continue
                }

                ch == '?' -> {
                    s++
                    p++
                    continue
                }

                ch == '\\' -> {
                    val hasNext = p + 1 < pLen
                    val literal = if (hasNext) pattern[p + 1] else '\\'
                    if (ssid[s] == literal) {
                        s++
                        p += if (hasNext) 2 else 1
                        continue
                    }
                }

                ssid[s] == ch -> {
                    s++
                    p++
                    continue
                }
            }
        }

        if (starPatternIdx != -1) {
            starSsidIdx++
            s = starSsidIdx
            p = starPatternIdx
        } else {
            return false
        }
    }

    while (p < pLen && pattern[p] == '*') {
        p++
    }
    return p == pLen
}

/**
 * 检查单个正向规则是否匹配给定 SSID。
 * - `useWildcards == false` 时仅执行精确字符串比较；
 * - `useWildcards == true` 时排除规则（`!` 开头）返回 `false`，其余按通配符规则匹配。
 */
internal fun matchesTrustedWifiRule(
    ssid: String,
    rule: String,
    useWildcards: Boolean,
): Boolean {
    if (!useWildcards) return ssid == rule
    if (rule.startsWith('!')) return false
    return matchesWildcardPattern(ssid, rule)
}

/**
 * 检查给定 SSID 是否受规则集信任。
 * - `useWildcards == false` 时仅执行精确集合成员判断；
 * - `useWildcards == true` 时单趟扫描规则：命中任意非空 `!` 排除规则立即返回 `false`（忽略孤立 `!`），
 *   并在命中首个正向规则后跳过后续正向匹配、仅继续检查剩余排除规则。
 */
internal fun isTrustedWifiSsid(
    ssid: String,
    rules: Set<String>,
    useWildcards: Boolean,
): Boolean {
    if (!useWildcards) return ssid in rules
    if (rules.isEmpty()) return false
    var matchedPositive = false
    for (rule in rules) {
        if (rule.startsWith('!')) {
            if (rule.length > 1 && matchesWildcardPattern(ssid, rule, patternStart = 1)) {
                return false
            }
        } else if (!matchedPositive && matchesWildcardPattern(ssid, rule)) {
            matchedPositive = true
        }
    }
    return matchedPositive
}

/**
 * 返回当前令 [ssid] 受信任的规则文本；若 [ssid] 不受规则集信任（例如未命中任何正向规则，或被 `!` 排除规则排除）则返回 `null`。
 * - `useWildcards == false` 时仅在精确命中时返回 [ssid]；
 * - `useWildcards == true` 时优先返回精确命中规则，否则按不区分大小写的字典序返回首个命中的正向通配符规则。
 */
internal fun matchingTrustedWifiRule(
    ssid: String,
    rules: Set<String>,
    useWildcards: Boolean,
): String? {
    if (!isTrustedWifiSsid(ssid, rules, useWildcards)) return null
    if (!useWildcards) return ssid
    if (ssid in rules && matchesTrustedWifiRule(ssid, ssid, useWildcards = true)) {
        return ssid
    }
    return rules
        .asSequence()
        .filter { rule -> matchesTrustedWifiRule(ssid, rule, useWildcards = true) }
        .minWithOrNull(compareBy<String> { it.lowercase() }.thenBy { it })
}

internal val DEFAULT_SCREEN_SLEEP_SNAPSHOT =
    ScreenSleepSnapshot(
        screenInteractive = true,
        userUnlocked = true,
        isCharging = false,
        isWirelessDebugging = false,
    )

/** 自动隧道规则配置投影（源自 [AppSettings]）。 */
internal data class AutoTunnelConfig(
    val enabled: Boolean = false,
    val trustedWifiSsids: Set<String> = emptySet(),
    val wifiSsidNetworkMappings: Map<String, String> = emptyMap(),
    val useWildcards: Boolean = false,
    val connectOnUntrustedWifi: Boolean = true,
    val untrustedWifiNetworkId: String? = null,
    val connectOnMobileData: Boolean = true,
    val mobileDataNetworkId: String? = null,
    val connectOnEthernet: Boolean = false,
    val ethernetNetworkId: String? = null,
    val stopOnNoInternet: Boolean = true,
    val pauseOnCaptivePortal: Boolean = true,
    val wifiStopDelaySec: Int = DEFAULT_WIFI_STOP_DELAY_SEC,
    val idleSleepMinutes: Int = DEFAULT_IDLE_SLEEP_MINUTES,
    val sleepScheduleEnabled: Boolean = false,
    val sleepScheduleStartMinutes: Int = DEFAULT_SLEEP_SCHEDULE_START_MINUTES,
    val sleepScheduleEndMinutes: Int = DEFAULT_SLEEP_SCHEDULE_END_MINUTES,
    val keepAwakeWhileCharging: Boolean = true,
    val keepAwakeOnWirelessDebugging: Boolean = false,
) {
    companion object {
        const val DEFAULT_WIFI_STOP_DELAY_SEC = 5
        const val MIN_WIFI_STOP_DELAY_SEC = 0
        const val MAX_WIFI_STOP_DELAY_SEC = 60
        const val DEFAULT_IDLE_SLEEP_MINUTES = 10
        const val DEFAULT_SLEEP_SCHEDULE_START_MINUTES = 23 * 60
        const val DEFAULT_SLEEP_SCHEDULE_END_MINUTES = 7 * 60

        fun fromAppSettings(settings: AppSettings): AutoTunnelConfig =
            AutoTunnelConfig(
                enabled = settings.autoTunnelEnabled,
                trustedWifiSsids = settings.trustedWifiSsids,
                wifiSsidNetworkMappings = settings.wifiSsidNetworkMappings,
                useWildcards = settings.autoTunnelUseWildcards,
                connectOnUntrustedWifi = settings.autoTunnelOnUntrustedWifi,
                untrustedWifiNetworkId = settings.autoTunnelUntrustedWifiNetworkId,
                connectOnMobileData = settings.autoTunnelOnMobileData,
                mobileDataNetworkId = settings.autoTunnelMobileDataNetworkId,
                connectOnEthernet = settings.autoTunnelOnEthernet,
                ethernetNetworkId = settings.autoTunnelEthernetNetworkId,
                stopOnNoInternet = settings.autoTunnelStopOnNoInternet,
                pauseOnCaptivePortal = settings.autoTunnelPauseOnCaptivePortal,
                wifiStopDelaySec = settings.autoTunnelWifiStopDelaySec.coerceIn(MIN_WIFI_STOP_DELAY_SEC, MAX_WIFI_STOP_DELAY_SEC),
                idleSleepMinutes = settings.idleSleepMinutes,
                sleepScheduleEnabled = settings.sleepScheduleEnabled,
                sleepScheduleStartMinutes = settings.sleepScheduleStartMinutes,
                sleepScheduleEndMinutes = settings.sleepScheduleEndMinutes,
                keepAwakeWhileCharging = settings.keepAwakeWhileCharging,
                keepAwakeOnWirelessDebugging = settings.keepAwakeOnWirelessDebugging,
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
    data class StartVpn(
        val targetNetworkId: String? = null,
    ) : AutoTunnelDecision

    data class StopVpn(
        val delaySeconds: Int,
    ) : AutoTunnelDecision

    data class Skip(
        val reason: String,
    ) : AutoTunnelDecision
}

private fun shouldDeferScreenOffStart(
    config: AutoTunnelConfig,
    screenSleep: ScreenSleepSnapshot,
    minuteOfDay: Int,
): Boolean {
    if (config.idleSleepMinutes <= 0) return false
    if (screenSleep.isUserEngaged) return false
    if (
        isKeepAwakeHeld(
            keepAwakeWhileCharging = config.keepAwakeWhileCharging,
            isCharging = screenSleep.isCharging,
            keepAwakeOnWirelessDebugging = config.keepAwakeOnWirelessDebugging,
            isWirelessDebugging = screenSleep.isWirelessDebugging,
        )
    ) {
        return false
    }
    if (
        config.sleepScheduleEnabled &&
        !isInSleepSchedule(
            minuteOfDay = minuteOfDay,
            startMinutes = config.sleepScheduleStartMinutes,
            endMinutes = config.sleepScheduleEndMinutes,
        )
    ) {
        return false
    }
    return true
}

private fun evaluateStartBranch(
    config: AutoTunnelConfig,
    network: AutoTunnelNetworkState,
    vpnRunning: Boolean,
    activeTargetNetworkId: String?,
    targetNetworkId: String?,
    isSleeping: Boolean,
    screenSleep: ScreenSleepSnapshot,
    minuteOfDay: Int,
): AutoTunnelDecision {
    val normalizedTarget = targetNetworkId?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedActive = activeTargetNetworkId?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        isSleeping -> {
            AutoTunnelDecision.Skip("sleeping")
        }

        !network.hasValidatedInternet && config.stopOnNoInternet -> {
            AutoTunnelDecision.Skip("internet_unvalidated")
        }

        !vpnRunning && shouldDeferScreenOffStart(config, screenSleep, minuteOfDay) -> {
            AutoTunnelDecision.Skip(AUTO_TUNNEL_SKIP_SCREEN_OFF_DEFERRED)
        }

        !vpnRunning || normalizedActive != normalizedTarget -> {
            AutoTunnelDecision.StartVpn(targetNetworkId = normalizedTarget)
        }

        else -> {
            AutoTunnelDecision.Skip("already_running")
        }
    }
}

/**
 * 纯函数：根据自动隧道规则、当前网络快照、VPN 运行态、休眠态、息屏/时段状态与手动覆盖标记计算下一步动作。
 */
internal fun evaluateAutoTunnelDecision(
    config: AutoTunnelConfig,
    network: AutoTunnelNetworkState,
    vpnRunning: Boolean,
    isSleeping: Boolean,
    manualOverrideActive: Boolean,
    wasOnWifi: Boolean = false,
    screenSleep: ScreenSleepSnapshot = DEFAULT_SCREEN_SLEEP_SNAPSHOT,
    minuteOfDay: Int = 0,
    activeTargetNetworkId: String? = null,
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

    // 处于受信任 Wi-Fi 或持续强制门户时，即使正在休眠也允许停止服务，避免后续在受信任网络下唤醒；
    // 但在空闲休眠态下绝不因短暂断网触发停止或重新连接，避免与 ScreenSleepMonitor 冲突。
    if (config.pauseOnCaptivePortal && network.isCaptivePortal) {
        return if (vpnRunning) {
            AutoTunnelDecision.StopVpn(delaySeconds = 0)
        } else {
            AutoTunnelDecision.Skip("captive_portal")
        }
    }

    if (network.transport == NetworkTransport.NONE) {
        return when {
            vpnRunning && isSleeping -> {
                AutoTunnelDecision.Skip("sleeping")
            }

            config.stopOnNoInternet && vpnRunning -> {
                val delay = if (wasOnWifi) config.wifiStopDelaySec else 0
                AutoTunnelDecision.StopVpn(delaySeconds = delay)
            }

            else -> {
                AutoTunnelDecision.Skip("no_network")
            }
        }
    }

    if (config.stopOnNoInternet && !network.hasInternet) {
        return when {
            vpnRunning && isSleeping -> {
                AutoTunnelDecision.Skip("sleeping")
            }

            vpnRunning -> {
                val delay = if (network.transport == NetworkTransport.WIFI || wasOnWifi) config.wifiStopDelaySec else 0
                AutoTunnelDecision.StopVpn(delaySeconds = delay)
            }

            else -> {
                AutoTunnelDecision.Skip("no_internet")
            }
        }
    }

    return when (network.transport) {
        NetworkTransport.WIFI -> {
            val ssid = if (network.locationPermissionGranted) network.normalizedSsid else null
            val mappedNetworkId =
                ssid
                    ?.let { config.wifiSsidNetworkMappings[it] }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (!network.locationPermissionGranted || ssid == null) {
                // 位置权限被拒绝/回收或无法读取 SSID 时，安全降级为仅传输层模式：不对 Wi-Fi 盲目启停
                AutoTunnelDecision.Skip("wifi_ssid_unavailable")
            } else if (mappedNetworkId != null) {
                evaluateStartBranch(
                    config = config,
                    network = network,
                    vpnRunning = vpnRunning,
                    activeTargetNetworkId = activeTargetNetworkId,
                    targetNetworkId = mappedNetworkId,
                    isSleeping = isSleeping,
                    screenSleep = screenSleep,
                    minuteOfDay = minuteOfDay,
                )
            } else if (isTrustedWifiSsid(ssid, config.trustedWifiSsids, config.useWildcards)) {
                if (vpnRunning) {
                    AutoTunnelDecision.StopVpn(delaySeconds = config.wifiStopDelaySec)
                } else {
                    AutoTunnelDecision.Skip("trusted_wifi")
                }
            } else if (config.connectOnUntrustedWifi) {
                evaluateStartBranch(
                    config = config,
                    network = network,
                    vpnRunning = vpnRunning,
                    activeTargetNetworkId = activeTargetNetworkId,
                    targetNetworkId = config.untrustedWifiNetworkId,
                    isSleeping = isSleeping,
                    screenSleep = screenSleep,
                    minuteOfDay = minuteOfDay,
                )
            } else {
                AutoTunnelDecision.Skip("untrusted_wifi_disabled")
            }
        }

        NetworkTransport.CELLULAR -> {
            if (config.connectOnMobileData) {
                evaluateStartBranch(
                    config = config,
                    network = network,
                    vpnRunning = vpnRunning,
                    activeTargetNetworkId = activeTargetNetworkId,
                    targetNetworkId = config.mobileDataNetworkId,
                    isSleeping = isSleeping,
                    screenSleep = screenSleep,
                    minuteOfDay = minuteOfDay,
                )
            } else {
                AutoTunnelDecision.Skip("mobile_data_disabled")
            }
        }

        NetworkTransport.ETHERNET -> {
            if (config.connectOnEthernet) {
                evaluateStartBranch(
                    config = config,
                    network = network,
                    vpnRunning = vpnRunning,
                    activeTargetNetworkId = activeTargetNetworkId,
                    targetNetworkId = config.ethernetNetworkId,
                    isSleeping = isSleeping,
                    screenSleep = screenSleep,
                    minuteOfDay = minuteOfDay,
                )
            } else {
                AutoTunnelDecision.Skip("ethernet_disabled")
            }
        }

        NetworkTransport.OTHER, NetworkTransport.NONE -> {
            AutoTunnelDecision.Skip("unsupported_transport")
        }
    }
}
