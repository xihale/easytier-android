package com.easytier.android.core.backup

import com.easytier.android.core.vpn.AutoTunnelConfig
import com.easytier.android.core.vpn.normalizeWifiSsid
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.model.SplitTunnelOverride
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworkSortMode
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.util.DnsServers
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Authenticated header stored at the beginning of a `.etbackup` archive.
 *
 * When [encrypted] is `true`, the serialized header bytes (along with the magic
 * and length prefix) are bound as GCM Additional Authenticated Data (AAD), so any
 * tampering with the KDF parameters, schema version, or encryption flag fails tag
 * verification.
 */
@Serializable
data class BackupEnvelopeHeader(
    @SerialName("schema_version") val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("encrypted") val encrypted: Boolean,
    @SerialName("cipher") val cipher: String? = null,
    @SerialName("kdf") val kdf: String? = null,
    @SerialName("kdf_iterations") val kdfIterations: Int? = null,
    @SerialName("salt_b64") val saltB64: String? = null,
    @SerialName("iv_b64") val ivB64: String? = null,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("app_version") val appVersion: String = "",
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * Versioned full-app backup payload serialized as JSON inside the archive ZIP.
 */
@Serializable
data class BackupPayload(
    @SerialName("schema_version") val schemaVersion: Int = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("app_version") val appVersion: String = "",
    @SerialName("networks") val networks: List<BackupNetworkEntry> = emptyList(),
    @SerialName("settings") val settings: PortableAppSettings = PortableAppSettings(),
) {
    /**
     * Returns `true` when any auto-tunnel SSID or transport network target in [settings]
     * cannot be matched to a network's [BackupNetworkEntry.backupRefId] in this archive
     * (for example, legacy v1 archives created before `backup_ref_id` was recorded).
     */
    fun hasUnresolvableAutoTunnelMappings(): Boolean {
        val normalizedSettings = settings.normalized()
        val availableRefIds =
            networks
                .mapNotNull { it.backupRefId?.trim()?.takeIf(String::isNotEmpty) }
                .toSet()
        if (normalizedSettings.wifiSsidNetworkMappings.values.any { it !in availableRefIds }) {
            return true
        }
        val transportTargetIds =
            listOfNotNull(
                normalizedSettings.autoTunnelUntrustedWifiNetworkId,
                normalizedSettings.autoTunnelMobileDataNetworkId,
                normalizedSettings.autoTunnelEthernetNetworkId,
            )
        return transportTargetIds.any { it !in availableRefIds }
    }
}

/**
 * Portable representation of a [SavedNetwork].
 *
 * Clears [NetworkConfig.instanceId] and allocates fresh UUIDs on restore to avoid
 * EasyTier peer ID collisions across devices. Stores [backupRefId] strictly as an
 * archive-internal key so auto-tunnel network mappings can be remapped to the newly
 * allocated UUIDs during restore.
 */
@Serializable
data class BackupNetworkEntry(
    @SerialName("backup_ref_id") val backupRefId: String? = null,
    @SerialName("config") val config: NetworkConfig,
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
    @SerialName("last_used_at") val lastUsedAt: Long = 0L,
    @SerialName("split_tunnel_override") val splitTunnelOverride: SplitTunnelOverride? = null,
    @SerialName("last_used_exit_node") val lastUsedExitNode: String? = null,
) {
    fun toRestoredSavedNetwork(idProvider: () -> String = { UUID.randomUUID().toString() }): SavedNetwork {
        val freshId = idProvider()
        val now = System.currentTimeMillis()
        return SavedNetwork(
            id = freshId,
            config = config.copy(instanceId = freshId),
            enabled = enabled,
            createdAt = if (createdAt > 0L) createdAt else now,
            updatedAt = if (updatedAt > 0L) updatedAt else now,
            lastUsedAt = lastUsedAt.coerceAtLeast(0L),
            splitTunnelOverride = splitTunnelOverride?.normalized(),
            lastUsedExitNode = lastUsedExitNode?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    companion object {
        fun fromSavedNetwork(network: SavedNetwork): BackupNetworkEntry =
            BackupNetworkEntry(
                backupRefId = network.id.trim().takeIf { it.isNotEmpty() },
                config = network.config.copy(instanceId = null),
                enabled = network.enabled,
                createdAt = network.createdAt,
                updatedAt = network.updatedAt,
                lastUsedAt = network.lastUsedAt,
                splitTunnelOverride = network.splitTunnelOverride?.normalized(),
                lastUsedExitNode = network.lastUsedExitNode?.trim()?.takeIf { it.isNotEmpty() },
            )
    }
}

/**
 * Portable subset of [AppSettings].
 *
 * Explicitly excludes transient and device-local fields:
 * `serviceDesiredRunning`, `notificationPermissionPrompted`,
 * `batteryOptimizationPrompted`, `quickTileAdded`, `autoTunnelTileAdded`,
 * `lastUpdateCheckAt`, `pendingUpdate*`, `updateCheckEtag`, and
 * `updateCheckCachedVersion`.
 */
@Serializable
data class PortableAppSettings(
    @SerialName("theme_mode") val themeMode: String = "system",
    @SerialName("networks_sort_mode") val networksSortMode: String = NetworkSortMode.Created.wireValue,
    @SerialName("enable_vpn") val enableVpn: Boolean = true,
    @SerialName("split_tunnel_mode") val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Off,
    @SerialName("split_tunnel_apps") val splitTunnelApps: Set<String> = emptySet(),
    @SerialName("pinned_peers") val pinnedPeers: Set<String> = emptySet(),
    @SerialName("allow_lan_access") val allowLanAccess: Boolean = false,
    @SerialName("auto_start_on_boot") val autoStartOnBoot: Boolean = false,
    @SerialName("allow_automation_intents") val allowAutomationIntents: Boolean = false,
    @SerialName("auto_tunnel_enabled") val autoTunnelEnabled: Boolean = false,
    @SerialName("trusted_wifi_ssids") val trustedWifiSsids: Set<String> = emptySet(),
    @SerialName("wifi_ssid_network_mappings") val wifiSsidNetworkMappings: Map<String, String> = emptyMap(),
    @SerialName("auto_tunnel_use_wildcards") val autoTunnelUseWildcards: Boolean = false,
    @SerialName("auto_tunnel_on_untrusted_wifi") val autoTunnelOnUntrustedWifi: Boolean = true,
    @SerialName("auto_tunnel_untrusted_wifi_network_id") val autoTunnelUntrustedWifiNetworkId: String? = null,
    @SerialName("auto_tunnel_on_mobile_data") val autoTunnelOnMobileData: Boolean = true,
    @SerialName("auto_tunnel_mobile_data_network_id") val autoTunnelMobileDataNetworkId: String? = null,
    @SerialName("auto_tunnel_on_ethernet") val autoTunnelOnEthernet: Boolean = false,
    @SerialName("auto_tunnel_ethernet_network_id") val autoTunnelEthernetNetworkId: String? = null,
    @SerialName("auto_tunnel_stop_on_no_internet") val autoTunnelStopOnNoInternet: Boolean = true,
    @SerialName("auto_tunnel_pause_on_captive_portal") val autoTunnelPauseOnCaptivePortal: Boolean = true,
    @SerialName("auto_tunnel_wifi_stop_delay_sec")
    val autoTunnelWifiStopDelaySec: Int = AutoTunnelConfig.DEFAULT_WIFI_STOP_DELAY_SEC,
    @SerialName("idle_sleep_minutes") val idleSleepMinutes: Int = 10,
    @SerialName("sleep_schedule_enabled") val sleepScheduleEnabled: Boolean = false,
    @SerialName("sleep_schedule_start_minutes") val sleepScheduleStartMinutes: Int = 23 * 60,
    @SerialName("sleep_schedule_end_minutes") val sleepScheduleEndMinutes: Int = 7 * 60,
    @SerialName("keep_awake_while_charging") val keepAwakeWhileCharging: Boolean = true,
    @SerialName("keep_awake_on_wireless_debugging") val keepAwakeOnWirelessDebugging: Boolean = false,
    @SerialName("enable_socks5") val enableSocks5: Boolean = false,
    @SerialName("socks5_port") val socks5Port: Int = 1080,
    @SerialName("dns_servers") val dnsServers: List<String> = DnsServers.DEFAULT_SERVERS,
    @SerialName("custom_hosts") val customHosts: List<String> = emptyList(),
    @SerialName("update_check_interval") val updateCheckInterval: String = "off",
) {
    fun normalized(): PortableAppSettings {
        val normalizedTrusted =
            trustedWifiSsids
                .mapNotNull(::normalizeWifiSsid)
                .toSet()
        val normalizedMappings =
            buildMap {
                for ((rawSsid, rawNetworkId) in wifiSsidNetworkMappings) {
                    val ssid = normalizeWifiSsid(rawSsid) ?: continue
                    val networkId = rawNetworkId.trim().takeIf { it.isNotEmpty() } ?: continue
                    if (ssid !in normalizedTrusted) {
                        put(ssid, networkId)
                    }
                }
            }
        return copy(
            themeMode = if (themeMode in VALID_THEME_MODES) themeMode else "system",
            networksSortMode = NetworkSortMode.fromWireValue(networksSortMode).wireValue,
            splitTunnelApps =
                splitTunnelApps
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .toSet(),
            pinnedPeers =
                pinnedPeers
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .toSet(),
            trustedWifiSsids = normalizedTrusted,
            wifiSsidNetworkMappings = normalizedMappings,
            autoTunnelUntrustedWifiNetworkId = autoTunnelUntrustedWifiNetworkId?.trim()?.takeIf { it.isNotEmpty() },
            autoTunnelMobileDataNetworkId = autoTunnelMobileDataNetworkId?.trim()?.takeIf { it.isNotEmpty() },
            autoTunnelEthernetNetworkId = autoTunnelEthernetNetworkId?.trim()?.takeIf { it.isNotEmpty() },
            autoTunnelWifiStopDelaySec =
                autoTunnelWifiStopDelaySec.coerceIn(
                    AutoTunnelConfig.MIN_WIFI_STOP_DELAY_SEC..AutoTunnelConfig.MAX_WIFI_STOP_DELAY_SEC,
                ),
            idleSleepMinutes = idleSleepMinutes.coerceIn(0..240),
            sleepScheduleStartMinutes = sleepScheduleStartMinutes.coerceIn(0 until 1440),
            sleepScheduleEndMinutes = sleepScheduleEndMinutes.coerceIn(0 until 1440),
            socks5Port = socks5Port.coerceIn(1024..65535),
            dnsServers = dnsServers.map { it.trim() }.filter { it.isNotEmpty() },
            customHosts = customHosts.map { it.trim() }.filter { it.isNotEmpty() },
            updateCheckInterval = if (updateCheckInterval in VALID_UPDATE_INTERVALS) updateCheckInterval else "off",
        )
    }

    /**
     * Remaps exported auto-tunnel network ID references to newly allocated restored network UUIDs.
     *
     * Any SSID mapping or transport target whose original ID is absent from [idMap] is dropped
     * or cleared to `null` so restore never persists orphaned network UUIDs.
     */
    fun remapNetworkReferences(idMap: Map<String, String>): PortableAppSettings {
        val normalized = normalized()
        val remappedMappings =
            buildMap {
                for ((ssid, originalNetworkId) in normalized.wifiSsidNetworkMappings) {
                    val remappedId = idMap[originalNetworkId]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    put(ssid, remappedId)
                }
            }
        return normalized.copy(
            wifiSsidNetworkMappings = remappedMappings,
            autoTunnelUntrustedWifiNetworkId =
                normalized.autoTunnelUntrustedWifiNetworkId
                    ?.let(idMap::get)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            autoTunnelMobileDataNetworkId =
                normalized.autoTunnelMobileDataNetworkId
                    ?.let(idMap::get)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            autoTunnelEthernetNetworkId =
                normalized.autoTunnelEthernetNetworkId
                    ?.let(idMap::get)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
        )
    }

    companion object {
        private val VALID_THEME_MODES = setOf("system", "light", "dark")
        private val VALID_UPDATE_INTERVALS = setOf("off", "startup", "daily", "weekly")

        fun fromAppSettings(settings: AppSettings): PortableAppSettings =
            PortableAppSettings(
                themeMode = settings.themeMode,
                networksSortMode = settings.networksSortMode.wireValue,
                enableVpn = settings.enableVpn,
                splitTunnelMode = settings.splitTunnelMode,
                splitTunnelApps = settings.splitTunnelApps,
                pinnedPeers = settings.pinnedPeers,
                allowLanAccess = settings.allowLanAccess,
                autoStartOnBoot = settings.autoStartOnBoot,
                allowAutomationIntents = settings.allowAutomationIntents,
                autoTunnelEnabled = settings.autoTunnelEnabled,
                trustedWifiSsids = settings.trustedWifiSsids,
                wifiSsidNetworkMappings = settings.wifiSsidNetworkMappings,
                autoTunnelUseWildcards = settings.autoTunnelUseWildcards,
                autoTunnelOnUntrustedWifi = settings.autoTunnelOnUntrustedWifi,
                autoTunnelUntrustedWifiNetworkId = settings.autoTunnelUntrustedWifiNetworkId,
                autoTunnelOnMobileData = settings.autoTunnelOnMobileData,
                autoTunnelMobileDataNetworkId = settings.autoTunnelMobileDataNetworkId,
                autoTunnelOnEthernet = settings.autoTunnelOnEthernet,
                autoTunnelEthernetNetworkId = settings.autoTunnelEthernetNetworkId,
                autoTunnelStopOnNoInternet = settings.autoTunnelStopOnNoInternet,
                autoTunnelPauseOnCaptivePortal = settings.autoTunnelPauseOnCaptivePortal,
                autoTunnelWifiStopDelaySec = settings.autoTunnelWifiStopDelaySec,
                idleSleepMinutes = settings.idleSleepMinutes,
                sleepScheduleEnabled = settings.sleepScheduleEnabled,
                sleepScheduleStartMinutes = settings.sleepScheduleStartMinutes,
                sleepScheduleEndMinutes = settings.sleepScheduleEndMinutes,
                keepAwakeWhileCharging = settings.keepAwakeWhileCharging,
                keepAwakeOnWirelessDebugging = settings.keepAwakeOnWirelessDebugging,
                enableSocks5 = settings.enableSocks5,
                socks5Port = settings.socks5Port,
                dnsServers = settings.dnsServers,
                customHosts = settings.customHosts,
                updateCheckInterval = settings.updateCheckInterval,
            ).normalized()
    }
}

/**
 * Summary of items included in a backup or restored from a backup.
 */
data class BackupSummary(
    val networkCount: Int,
    val enabledNetworkCount: Int,
    val hasNetworkSecrets: Boolean,
    val autoTunnelEnabled: Boolean,
    val trustedWifiCount: Int,
    val splitTunnelMode: SplitTunnelMode,
    val splitTunnelAppCount: Int,
    val dnsServerCount: Int,
    val customHostsCount: Int,
    val pinnedPeersCount: Int,
    val socks5Enabled: Boolean,
    val socks5Port: Int,
) {
    companion object {
        fun from(
            networks: List<SavedNetwork>,
            settings: AppSettings,
        ): BackupSummary =
            BackupSummary(
                networkCount = networks.size,
                enabledNetworkCount = networks.count { it.enabled },
                hasNetworkSecrets = networks.any { !it.config.networkSecret.isNullOrBlank() },
                autoTunnelEnabled = settings.autoTunnelEnabled,
                trustedWifiCount = settings.trustedWifiSsids.size,
                splitTunnelMode = settings.splitTunnelMode,
                splitTunnelAppCount = settings.splitTunnelApps.size,
                dnsServerCount = settings.dnsServers.size,
                customHostsCount = settings.customHosts.size,
                pinnedPeersCount = settings.pinnedPeers.size,
                socks5Enabled = settings.enableSocks5,
                socks5Port = settings.socks5Port,
            )

        fun fromPayload(payload: BackupPayload): BackupSummary {
            val s = payload.settings.normalized()
            return BackupSummary(
                networkCount = payload.networks.size,
                enabledNetworkCount = payload.networks.count { it.enabled },
                hasNetworkSecrets = payload.networks.any { !it.config.networkSecret.isNullOrBlank() },
                autoTunnelEnabled = s.autoTunnelEnabled,
                trustedWifiCount = s.trustedWifiSsids.size,
                splitTunnelMode = s.splitTunnelMode,
                splitTunnelAppCount = s.splitTunnelApps.size,
                dnsServerCount = s.dnsServers.size,
                customHostsCount = s.customHosts.size,
                pinnedPeersCount = s.pinnedPeers.size,
                socks5Enabled = s.enableSocks5,
                socks5Port = s.socks5Port,
            )
        }
    }
}

/**
 * Result of inspecting a `.etbackup` archive header before decryption.
 */
data class BackupInspection(
    val header: BackupEnvelopeHeader,
    val rawBytes: ByteArray,
)

/**
 * Decrypted and validated backup ready to be staged and committed.
 */
data class PreparedBackupRestore(
    val header: BackupEnvelopeHeader,
    val payload: BackupPayload,
    val summary: BackupSummary,
)

sealed class BackupArchiveException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

class BackupInvalidFormatException(
    message: String,
    cause: Throwable? = null,
) : BackupArchiveException(message, cause)

class BackupAuthFailedException(
    message: String,
    cause: Throwable? = null,
) : BackupArchiveException(message, cause)

class BackupVersionUnsupportedException(
    val archiveVersion: Int,
    val maxSupportedVersion: Int = BackupEnvelopeHeader.CURRENT_SCHEMA_VERSION,
) : BackupArchiveException("Unsupported backup schema version: $archiveVersion (max supported: $maxSupportedVersion)")

class BackupSecurityException(
    message: String,
) : BackupArchiveException(message)

class BackupLimitExceededException(
    message: String,
) : BackupArchiveException(message)
