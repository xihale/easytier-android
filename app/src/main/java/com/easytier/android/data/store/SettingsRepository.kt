package com.easytier.android.data.store

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.easytier.android.core.backup.PortableAppSettings
import com.easytier.android.core.vpn.AutoTunnelConfig
import com.easytier.android.core.vpn.normalizeWifiSsid
import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.util.DnsServers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/** 分应用代理（Split Tunneling）模式。 */
@Serializable
enum class SplitTunnelMode(
    val wireValue: String,
) {
    @SerialName("off")
    Off("off"),

    @SerialName("exclude")
    Exclude("exclude"),

    @SerialName("include")
    Include("include"),
    ;

    companion object {
        fun fromWireValue(raw: String?): SplitTunnelMode = entries.firstOrNull { it.wireValue == raw } ?: Off
    }
}

/** 首页网络列表排序模式。 */
enum class NetworkSortMode(
    val wireValue: String,
) {
    Created("created"),
    Name("name"),
    ActiveFirst("active_first"),
    RecentlyUsed("recently_used"),
    Custom("custom"),
    ;

    companion object {
        fun fromWireValue(raw: String?): NetworkSortMode = entries.firstOrNull { it.wireValue == raw } ?: Created
    }
}

/** 应用锁后台宽限时长常量（秒）。 */
object AppLockTimeout {
    const val IMMEDIATE_SEC = 0
    const val THIRTY_SEC = 30
    const val DEFAULT_SEC = 60
    const val FIVE_MIN_SEC = 300

    val SUPPORTED_SECONDS = setOf(IMMEDIATE_SEC, THIRTY_SEC, DEFAULT_SEC, FIVE_MIN_SEC)

    fun sanitize(seconds: Int?): Int = if (seconds != null && seconds in SUPPORTED_SECONDS) seconds else DEFAULT_SEC
}

/** 应用设置。 */
data class AppSettings(
    val themeMode: String = "system", // system | light | dark
    val networksSortMode: NetworkSortMode = NetworkSortMode.Created,
    val enableVpn: Boolean = true,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Off,
    val splitTunnelApps: Set<String> = emptySet(),
    val pinnedPeers: Set<String> = emptySet(),
    val allowLanAccess: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val allowAutomationIntents: Boolean = false,
    val appLockEnabled: Boolean = false,
    val appLockTimeoutSec: Int = AppLockTimeout.DEFAULT_SEC,
    val lockQuickControls: Boolean = false,
    val screenProtectionEnabled: Boolean = false,
    val serviceDesiredRunning: Boolean = false,
    val notificationPermissionPrompted: Boolean = false,
    val batteryOptimizationPrompted: Boolean = false,
    val quickTileAdded: Boolean = false,
    // 自动隧道（按受信任 Wi-Fi SSID / 蜂窝 / 以太网自动启停）
    val autoTunnelEnabled: Boolean = false,
    val trustedWifiSsids: Set<String> = emptySet(),
    val wifiSsidNetworkMappings: Map<String, String> = emptyMap(),
    val autoTunnelUseWildcards: Boolean = false,
    val autoTunnelOnUntrustedWifi: Boolean = true,
    val autoTunnelUntrustedWifiNetworkId: String? = null,
    val autoTunnelOnMobileData: Boolean = true,
    val autoTunnelMobileDataNetworkId: String? = null,
    val autoTunnelOnEthernet: Boolean = false,
    val autoTunnelEthernetNetworkId: String? = null,
    val autoTunnelStopOnNoInternet: Boolean = true,
    val autoTunnelPauseOnCaptivePortal: Boolean = true,
    val autoTunnelWifiStopDelaySec: Int = AutoTunnelConfig.DEFAULT_WIFI_STOP_DELAY_SEC,
    val autoTunnelTileAdded: Boolean = false,
    // 空闲休眠：0 = 关闭；>0 表示无有效流量超过 N 分钟后自动暂停核心（默认 10 分钟，可限定生效时段）
    val idleSleepMinutes: Int = 10,
    val sleepScheduleEnabled: Boolean = false,
    val sleepScheduleStartMinutes: Int = 23 * 60, // 23:00
    val sleepScheduleEndMinutes: Int = 7 * 60, // 07:00
    val keepAwakeWhileCharging: Boolean = true,
    val keepAwakeOnWirelessDebugging: Boolean = false,
    val enableSocks5: Boolean = false,
    val socks5Port: Int = 1080,
    // Magic DNS 转发普通域名查询的上游服务器，支持 udp:// tcp:// tls://(DoT) https://(DoH)。
    // 默认阿里 DoT + 腾讯 DoT 双上游互备；显式清空 = 核心内置默认
    val dnsServers: List<String> = DnsServers.DEFAULT_SERVERS,
    // Magic DNS 自定义静态 Hosts 条目（每项一行标准 hosts 语法）
    val customHosts: List<String> = emptyList(),
    // 检测更新（默认关闭）。off | startup | daily | weekly
    val updateCheckInterval: String = "off",
    val lastUpdateCheckAt: Long = 0L,
    val pendingUpdateVersion: String = "", // 非空 = 有待查看的新版本
    val pendingUpdateUrl: String = "",
    val pendingUpdateNotes: String = "",
    val pendingUpdateApkUrl: String = "",
    val pendingUpdateApkSize: Long = 0L,
    val pendingUpdateApkSha256: String = "",
    val pendingUpdateApkChecksumUrl: String = "",
    val updateCheckEtag: String = "",
    val updateCheckCachedVersion: String = "",
)

internal interface SettingsSource {
    val settings: Flow<AppSettings>

    suspend fun setServiceDesiredRunning(running: Boolean)
}

internal interface UpdateCheckSettingsStore {
    val settings: Flow<AppSettings>

    suspend fun clearPendingUpdate()

    suspend fun recordUpdateCheck(
        checkedAt: Long,
        pendingUpdate: ReleaseInfo? = null,
        clearPending: Boolean = false,
    )

    suspend fun saveUpdateCheckEtagCache(
        etag: String,
        cachedVersion: String,
    )

    suspend fun clearUpdateCheckEtagCache()
}

/**
 * 应用设置仓库（DataStore）。
 */
class SettingsRepository(
    private val context: Context,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SettingsSource,
    UpdateCheckSettingsStore {
    private val bootPrefs by lazy {
        context.applicationContext
            .getSharedPreferences(BOOT_PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Volatile
    private var latestSnapshot: AppSettings? = null

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val NETWORKS_SORT_MODE = stringPreferencesKey("networks_sort_mode")
        val ENABLE_VPN = booleanPreferencesKey("enable_vpn")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val SPLIT_TUNNEL_APPS = stringSetPreferencesKey("split_tunnel_apps")
        val PINNED_PEERS = stringSetPreferencesKey("pinned_peers")
        val ALLOW_LAN_ACCESS = booleanPreferencesKey("allow_lan_access")
        val AUTO_START = booleanPreferencesKey("auto_start_on_boot")
        val ALLOW_AUTOMATION_INTENTS = booleanPreferencesKey("allow_automation_intents")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val APP_LOCK_TIMEOUT_SEC = intPreferencesKey("app_lock_timeout_sec")
        val LOCK_QUICK_CONTROLS = booleanPreferencesKey("lock_quick_controls")
        val SCREEN_PROTECTION_ENABLED = booleanPreferencesKey("screen_protection_enabled")
        val SERVICE_DESIRED_RUNNING = booleanPreferencesKey("service_desired_running")
        val NOTIFICATION_PERMISSION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
        val BATTERY_OPTIMIZATION_PROMPTED = booleanPreferencesKey("battery_optimization_prompted")
        val QUICK_TILE_ADDED = booleanPreferencesKey("quick_tile_added")
        val AUTO_TUNNEL_ENABLED = booleanPreferencesKey("auto_tunnel_enabled")
        val TRUSTED_WIFI_SSIDS = stringSetPreferencesKey("trusted_wifi_ssids")
        val AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS = stringPreferencesKey("auto_tunnel_wifi_ssid_network_mappings")
        val AUTO_TUNNEL_USE_WILDCARDS = booleanPreferencesKey("auto_tunnel_use_wildcards")
        val AUTO_TUNNEL_UNTRUSTED_WIFI = booleanPreferencesKey("auto_tunnel_untrusted_wifi")
        val AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID = stringPreferencesKey("auto_tunnel_untrusted_wifi_network_id")
        val AUTO_TUNNEL_MOBILE_DATA = booleanPreferencesKey("auto_tunnel_mobile_data")
        val AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID = stringPreferencesKey("auto_tunnel_mobile_data_network_id")
        val AUTO_TUNNEL_ETHERNET = booleanPreferencesKey("auto_tunnel_ethernet")
        val AUTO_TUNNEL_ETHERNET_NETWORK_ID = stringPreferencesKey("auto_tunnel_ethernet_network_id")
        val AUTO_TUNNEL_STOP_NO_INTERNET = booleanPreferencesKey("auto_tunnel_stop_no_internet")
        val AUTO_TUNNEL_PAUSE_CAPTIVE_PORTAL = booleanPreferencesKey("auto_tunnel_pause_captive_portal")
        val AUTO_TUNNEL_WIFI_STOP_DELAY_SEC = intPreferencesKey("auto_tunnel_wifi_stop_delay_sec")
        val AUTO_TUNNEL_TILE_ADDED = booleanPreferencesKey("auto_tunnel_tile_added")
        val IDLE_SLEEP_MIN = intPreferencesKey("idle_sleep_minutes")
        val SLEEP_SCHEDULE_ENABLED = booleanPreferencesKey("sleep_schedule_enabled")
        val SLEEP_SCHEDULE_START_MIN = intPreferencesKey("sleep_schedule_start_minutes")
        val SLEEP_SCHEDULE_END_MIN = intPreferencesKey("sleep_schedule_end_minutes")
        val KEEP_AWAKE_CHARGING = booleanPreferencesKey("keep_awake_while_charging")
        val KEEP_AWAKE_WIRELESS_DEBUGGING = booleanPreferencesKey("keep_awake_on_wireless_debugging")
        val SOCKS5_ENABLED = booleanPreferencesKey("enable_socks5")
        val SOCKS5_PORT = intPreferencesKey("socks5_port")

        // 换行分隔保序（DNS 按顺序做故障转移）
        val DNS_SERVERS = stringPreferencesKey("dns_servers")
        val CUSTOM_HOSTS = stringPreferencesKey("custom_hosts")

        val UPDATE_INTERVAL = stringPreferencesKey("update_check_interval")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check_at")
        val PENDING_VERSION = stringPreferencesKey("pending_update_version")
        val PENDING_URL = stringPreferencesKey("pending_update_url")
        val PENDING_NOTES = stringPreferencesKey("pending_update_notes")
        val PENDING_APK_URL = stringPreferencesKey("pending_update_apk_url")
        val PENDING_APK_SIZE = longPreferencesKey("pending_update_apk_size")
        val PENDING_APK_SHA256 = stringPreferencesKey("pending_update_apk_sha256")
        val PENDING_APK_CHECKSUM_URL = stringPreferencesKey("pending_update_apk_checksum_url")
        val UPDATE_CHECK_ETAG = stringPreferencesKey("update_check_etag")
        val UPDATE_CHECK_CACHED_VERSION = stringPreferencesKey("update_check_cached_version")
    }

    override val settings: Flow<AppSettings> =
        run {
            var cachedRawCustomHosts: String? = null
            var cachedCustomHosts: List<String> = emptyList()
            context.settingsDataStore.data
                .catch { e ->
                    if (e is IOException) emit(emptyPreferences()) else throw e
                }.map { p ->
                    val rawCustomHosts = p[Keys.CUSTOM_HOSTS]
                    val parsedCustomHosts =
                        if (rawCustomHosts == cachedRawCustomHosts) {
                            cachedCustomHosts
                        } else {
                            val parsed =
                                rawCustomHosts
                                    ?.split('\n')
                                    ?.map { it.trim() }
                                    ?.filter { it.isNotEmpty() }
                                    ?: emptyList()
                            cachedRawCustomHosts = rawCustomHosts
                            cachedCustomHosts = parsed
                            parsed
                        }
                    val trustedSsids =
                        p[Keys.TRUSTED_WIFI_SSIDS]
                            .orEmpty()
                            .mapNotNull(::normalizeWifiSsid)
                            .toSet()
                    val ssidMappings =
                        decodeWifiSsidNetworkMappings(p[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS])
                            .filterKeys { it !in trustedSsids }
                    AppSettings(
                        themeMode = p[Keys.THEME] ?: "system",
                        networksSortMode = NetworkSortMode.fromWireValue(p[Keys.NETWORKS_SORT_MODE]),
                        enableVpn = p[Keys.ENABLE_VPN] ?: true,
                        splitTunnelMode = SplitTunnelMode.fromWireValue(p[Keys.SPLIT_TUNNEL_MODE]),
                        splitTunnelApps =
                            p[Keys.SPLIT_TUNNEL_APPS]
                                .orEmpty()
                                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                                .toSet(),
                        pinnedPeers =
                            p[Keys.PINNED_PEERS]
                                .orEmpty()
                                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                                .toSet(),
                        allowLanAccess = p[Keys.ALLOW_LAN_ACCESS] ?: false,
                        autoStartOnBoot = p[Keys.AUTO_START] ?: false,
                        allowAutomationIntents = p[Keys.ALLOW_AUTOMATION_INTENTS] ?: false,
                        appLockEnabled = p[Keys.APP_LOCK_ENABLED] ?: false,
                        appLockTimeoutSec = AppLockTimeout.sanitize(p[Keys.APP_LOCK_TIMEOUT_SEC]),
                        lockQuickControls = p[Keys.LOCK_QUICK_CONTROLS] ?: false,
                        screenProtectionEnabled = p[Keys.SCREEN_PROTECTION_ENABLED] ?: false,
                        serviceDesiredRunning = p[Keys.SERVICE_DESIRED_RUNNING] ?: false,
                        notificationPermissionPrompted = p[Keys.NOTIFICATION_PERMISSION_PROMPTED] ?: false,
                        batteryOptimizationPrompted = p[Keys.BATTERY_OPTIMIZATION_PROMPTED] ?: false,
                        quickTileAdded = p[Keys.QUICK_TILE_ADDED] ?: false,
                        autoTunnelEnabled = p[Keys.AUTO_TUNNEL_ENABLED] ?: false,
                        trustedWifiSsids = trustedSsids,
                        wifiSsidNetworkMappings = ssidMappings,
                        autoTunnelUseWildcards = p[Keys.AUTO_TUNNEL_USE_WILDCARDS] ?: false,
                        autoTunnelOnUntrustedWifi = p[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI] ?: true,
                        autoTunnelUntrustedWifiNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID]),
                        autoTunnelOnMobileData = p[Keys.AUTO_TUNNEL_MOBILE_DATA] ?: true,
                        autoTunnelMobileDataNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID]),
                        autoTunnelOnEthernet = p[Keys.AUTO_TUNNEL_ETHERNET] ?: false,
                        autoTunnelEthernetNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID]),
                        autoTunnelStopOnNoInternet = p[Keys.AUTO_TUNNEL_STOP_NO_INTERNET] ?: true,
                        autoTunnelPauseOnCaptivePortal = p[Keys.AUTO_TUNNEL_PAUSE_CAPTIVE_PORTAL] ?: true,
                        autoTunnelWifiStopDelaySec =
                            (p[Keys.AUTO_TUNNEL_WIFI_STOP_DELAY_SEC] ?: AutoTunnelConfig.DEFAULT_WIFI_STOP_DELAY_SEC)
                                .coerceIn(AutoTunnelConfig.MIN_WIFI_STOP_DELAY_SEC..AutoTunnelConfig.MAX_WIFI_STOP_DELAY_SEC),
                        autoTunnelTileAdded = p[Keys.AUTO_TUNNEL_TILE_ADDED] ?: false,
                        idleSleepMinutes = (p[Keys.IDLE_SLEEP_MIN] ?: 10).coerceIn(0..240),
                        sleepScheduleEnabled = p[Keys.SLEEP_SCHEDULE_ENABLED] ?: false,
                        sleepScheduleStartMinutes = (p[Keys.SLEEP_SCHEDULE_START_MIN] ?: (23 * 60)).coerceIn(0 until 1440),
                        sleepScheduleEndMinutes = (p[Keys.SLEEP_SCHEDULE_END_MIN] ?: (7 * 60)).coerceIn(0 until 1440),
                        keepAwakeWhileCharging = p[Keys.KEEP_AWAKE_CHARGING] ?: true,
                        keepAwakeOnWirelessDebugging = p[Keys.KEEP_AWAKE_WIRELESS_DEBUGGING] ?: false,
                        enableSocks5 = p[Keys.SOCKS5_ENABLED] ?: false,
                        socks5Port = p[Keys.SOCKS5_PORT] ?: 1080,
                        // 键缺失 = 用默认双 DoT 上游；键存在但为空串 = 用户显式清空，用核心内置回退
                        dnsServers =
                            p[Keys.DNS_SERVERS].let { raw ->
                                when (raw) {
                                    null -> DnsServers.DEFAULT_SERVERS
                                    else -> raw.split('\n').filter { it.isNotBlank() }
                                }
                            },
                        customHosts = parsedCustomHosts,
                        updateCheckInterval = p[Keys.UPDATE_INTERVAL] ?: "off",
                        lastUpdateCheckAt = p[Keys.LAST_UPDATE_CHECK] ?: 0L,
                        pendingUpdateVersion = p[Keys.PENDING_VERSION] ?: "",
                        pendingUpdateUrl = p[Keys.PENDING_URL] ?: "",
                        pendingUpdateNotes = p[Keys.PENDING_NOTES] ?: "",
                        pendingUpdateApkUrl = p[Keys.PENDING_APK_URL] ?: "",
                        pendingUpdateApkSize = p[Keys.PENDING_APK_SIZE] ?: 0L,
                        pendingUpdateApkSha256 = p[Keys.PENDING_APK_SHA256] ?: "",
                        pendingUpdateApkChecksumUrl = p[Keys.PENDING_APK_CHECKSUM_URL] ?: "",
                        updateCheckEtag = p[Keys.UPDATE_CHECK_ETAG] ?: "",
                        updateCheckCachedVersion = p[Keys.UPDATE_CHECK_CACHED_VERSION] ?: "",
                    )
                }.distinctUntilChanged()
                .onEach { snapshot ->
                    latestSnapshot = snapshot
                    synchronized(bootCacheLock) {
                        if (!disableBootCacheSyncForTest) {
                            cachedBootThemeMode = snapshot.themeMode
                            cachedBootAppLockEnabled = snapshot.appLockEnabled
                            cachedBootScreenProtectionEnabled = snapshot.screenProtectionEnabled
                            val editor = bootPrefs.edit()
                            var dirty = false
                            if (bootPrefs.getString(BOOT_THEME_KEY, DEFAULT_THEME_MODE) != snapshot.themeMode) {
                                editor.putString(BOOT_THEME_KEY, snapshot.themeMode)
                                dirty = true
                            }
                            if (bootPrefs.getBoolean(BOOT_APP_LOCK_ENABLED_KEY, false) != snapshot.appLockEnabled) {
                                editor.putBoolean(BOOT_APP_LOCK_ENABLED_KEY, snapshot.appLockEnabled)
                                dirty = true
                            }
                            if (bootPrefs.getBoolean(BOOT_SCREEN_PROTECTION_KEY, false) != snapshot.screenProtectionEnabled) {
                                editor.putBoolean(BOOT_SCREEN_PROTECTION_KEY, snapshot.screenProtectionEnabled)
                                dirty = true
                            }
                            if (dirty) {
                                editor.apply()
                            }
                        }
                    }
                }.flowOn(ioDispatcher)
                .shareIn(scope, SharingStarted.Eagerly, replay = 1)
        }

    /** Reads the latest settings directly from DataStore without relying on SharedFlow replay. */
    suspend fun getCurrentSettings(): AppSettings =
        withContext(ioDispatcher) {
            val prefs =
                try {
                    context.settingsDataStore.data.first()
                } catch (_: IOException) {
                    emptyPreferences()
                }
            mapPreferencesToAppSettings(prefs)
        }

    /**
     * Atomically applies portable settings from a backup archive without overwriting
     * transient or device-local fields.
     */
    suspend fun restorePortableSettings(portable: PortableAppSettings) {
        val normalized = portable.normalized()
        synchronized(bootCacheLock) {
            if (!disableBootCacheSyncForTest) {
                cachedBootThemeMode = normalized.themeMode
            }
        }
        withContext(ioDispatcher) {
            synchronized(bootCacheLock) {
                if (!disableBootCacheSyncForTest) {
                    bootPrefs.edit().putString(BOOT_THEME_KEY, normalized.themeMode).apply()
                }
            }
        }
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.THEME] = normalized.themeMode
            prefs[Keys.NETWORKS_SORT_MODE] = normalized.networksSortMode
            prefs[Keys.ENABLE_VPN] = normalized.enableVpn
            prefs[Keys.SPLIT_TUNNEL_MODE] = normalized.splitTunnelMode.wireValue
            prefs[Keys.SPLIT_TUNNEL_APPS] = normalized.splitTunnelApps
            prefs[Keys.PINNED_PEERS] = normalized.pinnedPeers
            prefs[Keys.ALLOW_LAN_ACCESS] = normalized.allowLanAccess
            prefs[Keys.AUTO_START] = normalized.autoStartOnBoot
            prefs[Keys.ALLOW_AUTOMATION_INTENTS] = normalized.allowAutomationIntents
            prefs[Keys.AUTO_TUNNEL_ENABLED] = normalized.autoTunnelEnabled
            prefs[Keys.TRUSTED_WIFI_SSIDS] = normalized.trustedWifiSsids
            if (normalized.wifiSsidNetworkMappings.isEmpty()) {
                prefs.remove(Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS)
            } else {
                prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS] = encodeWifiSsidNetworkMappings(normalized.wifiSsidNetworkMappings)
            }
            prefs[Keys.AUTO_TUNNEL_USE_WILDCARDS] = normalized.autoTunnelUseWildcards
            prefs[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI] = normalized.autoTunnelOnUntrustedWifi
            normalized.autoTunnelUntrustedWifiNetworkId?.let { prefs[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID] = it }
                ?: prefs.remove(Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID)
            prefs[Keys.AUTO_TUNNEL_MOBILE_DATA] = normalized.autoTunnelOnMobileData
            normalized.autoTunnelMobileDataNetworkId?.let { prefs[Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID] = it }
                ?: prefs.remove(Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID)
            prefs[Keys.AUTO_TUNNEL_ETHERNET] = normalized.autoTunnelOnEthernet
            normalized.autoTunnelEthernetNetworkId?.let { prefs[Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID] = it }
                ?: prefs.remove(Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID)
            prefs[Keys.AUTO_TUNNEL_STOP_NO_INTERNET] = normalized.autoTunnelStopOnNoInternet
            prefs[Keys.AUTO_TUNNEL_PAUSE_CAPTIVE_PORTAL] = normalized.autoTunnelPauseOnCaptivePortal
            prefs[Keys.AUTO_TUNNEL_WIFI_STOP_DELAY_SEC] = normalized.autoTunnelWifiStopDelaySec
            prefs[Keys.IDLE_SLEEP_MIN] = normalized.idleSleepMinutes
            prefs[Keys.SLEEP_SCHEDULE_ENABLED] = normalized.sleepScheduleEnabled
            prefs[Keys.SLEEP_SCHEDULE_START_MIN] = normalized.sleepScheduleStartMinutes
            prefs[Keys.SLEEP_SCHEDULE_END_MIN] = normalized.sleepScheduleEndMinutes
            prefs[Keys.KEEP_AWAKE_CHARGING] = normalized.keepAwakeWhileCharging
            prefs[Keys.KEEP_AWAKE_WIRELESS_DEBUGGING] = normalized.keepAwakeOnWirelessDebugging
            prefs[Keys.SOCKS5_ENABLED] = normalized.enableSocks5
            prefs[Keys.SOCKS5_PORT] = normalized.socks5Port
            prefs[Keys.DNS_SERVERS] = normalized.dnsServers.joinToString("\n")
            prefs[Keys.CUSTOM_HOSTS] = normalized.customHosts.joinToString("\n")
            prefs[Keys.UPDATE_INTERVAL] = normalized.updateCheckInterval
        }
    }

    private fun mapPreferencesToAppSettings(
        p: Preferences,
        parsedCustomHosts: List<String>? = null,
    ): AppSettings =
        AppSettings(
            themeMode = p[Keys.THEME] ?: "system",
            networksSortMode = NetworkSortMode.fromWireValue(p[Keys.NETWORKS_SORT_MODE]),
            enableVpn = p[Keys.ENABLE_VPN] ?: true,
            splitTunnelMode = SplitTunnelMode.fromWireValue(p[Keys.SPLIT_TUNNEL_MODE]),
            splitTunnelApps =
                p[Keys.SPLIT_TUNNEL_APPS]
                    .orEmpty()
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .toSet(),
            pinnedPeers =
                p[Keys.PINNED_PEERS]
                    .orEmpty()
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .toSet(),
            allowLanAccess = p[Keys.ALLOW_LAN_ACCESS] ?: false,
            autoStartOnBoot = p[Keys.AUTO_START] ?: false,
            allowAutomationIntents = p[Keys.ALLOW_AUTOMATION_INTENTS] ?: false,
            serviceDesiredRunning = p[Keys.SERVICE_DESIRED_RUNNING] ?: false,
            notificationPermissionPrompted = p[Keys.NOTIFICATION_PERMISSION_PROMPTED] ?: false,
            batteryOptimizationPrompted = p[Keys.BATTERY_OPTIMIZATION_PROMPTED] ?: false,
            quickTileAdded = p[Keys.QUICK_TILE_ADDED] ?: false,
            autoTunnelEnabled = p[Keys.AUTO_TUNNEL_ENABLED] ?: false,
            trustedWifiSsids =
                p[Keys.TRUSTED_WIFI_SSIDS]
                    .orEmpty()
                    .mapNotNull(::normalizeWifiSsid)
                    .toSet(),
            wifiSsidNetworkMappings =
                run {
                    val trusted =
                        p[Keys.TRUSTED_WIFI_SSIDS]
                            .orEmpty()
                            .mapNotNull(::normalizeWifiSsid)
                            .toSet()
                    decodeWifiSsidNetworkMappings(p[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS])
                        .filterKeys { it !in trusted }
                },
            autoTunnelUseWildcards = p[Keys.AUTO_TUNNEL_USE_WILDCARDS] ?: false,
            autoTunnelOnUntrustedWifi = p[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI] ?: true,
            autoTunnelUntrustedWifiNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID]),
            autoTunnelOnMobileData = p[Keys.AUTO_TUNNEL_MOBILE_DATA] ?: true,
            autoTunnelMobileDataNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID]),
            autoTunnelOnEthernet = p[Keys.AUTO_TUNNEL_ETHERNET] ?: false,
            autoTunnelEthernetNetworkId = normalizeTargetNetworkId(p[Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID]),
            autoTunnelStopOnNoInternet = p[Keys.AUTO_TUNNEL_STOP_NO_INTERNET] ?: true,
            autoTunnelPauseOnCaptivePortal = p[Keys.AUTO_TUNNEL_PAUSE_CAPTIVE_PORTAL] ?: true,
            autoTunnelWifiStopDelaySec =
                (p[Keys.AUTO_TUNNEL_WIFI_STOP_DELAY_SEC] ?: AutoTunnelConfig.DEFAULT_WIFI_STOP_DELAY_SEC)
                    .coerceIn(AutoTunnelConfig.MIN_WIFI_STOP_DELAY_SEC..AutoTunnelConfig.MAX_WIFI_STOP_DELAY_SEC),
            autoTunnelTileAdded = p[Keys.AUTO_TUNNEL_TILE_ADDED] ?: false,
            idleSleepMinutes = (p[Keys.IDLE_SLEEP_MIN] ?: 10).coerceIn(0..240),
            sleepScheduleEnabled = p[Keys.SLEEP_SCHEDULE_ENABLED] ?: false,
            sleepScheduleStartMinutes = (p[Keys.SLEEP_SCHEDULE_START_MIN] ?: (23 * 60)).coerceIn(0 until 1440),
            sleepScheduleEndMinutes = (p[Keys.SLEEP_SCHEDULE_END_MIN] ?: (7 * 60)).coerceIn(0 until 1440),
            keepAwakeWhileCharging = p[Keys.KEEP_AWAKE_CHARGING] ?: true,
            keepAwakeOnWirelessDebugging = p[Keys.KEEP_AWAKE_WIRELESS_DEBUGGING] ?: false,
            enableSocks5 = p[Keys.SOCKS5_ENABLED] ?: false,
            socks5Port = p[Keys.SOCKS5_PORT] ?: 1080,
            // 键缺失 = 用默认双 DoT 上游；键存在但为空串 = 用户显式清空，用核心内置回退
            dnsServers =
                p[Keys.DNS_SERVERS].let { raw ->
                    when (raw) {
                        null -> DnsServers.DEFAULT_SERVERS
                        else -> raw.split('\n').filter { it.isNotBlank() }
                    }
                },
            customHosts =
                parsedCustomHosts
                    ?: p[Keys.CUSTOM_HOSTS]
                        ?.split('\n')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                    ?: emptyList(),
            updateCheckInterval = p[Keys.UPDATE_INTERVAL] ?: "off",
            lastUpdateCheckAt = p[Keys.LAST_UPDATE_CHECK] ?: 0L,
            pendingUpdateVersion = p[Keys.PENDING_VERSION] ?: "",
            pendingUpdateUrl = p[Keys.PENDING_URL] ?: "",
            pendingUpdateNotes = p[Keys.PENDING_NOTES] ?: "",
            pendingUpdateApkUrl = p[Keys.PENDING_APK_URL] ?: "",
            pendingUpdateApkSize = p[Keys.PENDING_APK_SIZE] ?: 0L,
            pendingUpdateApkSha256 = p[Keys.PENDING_APK_SHA256] ?: "",
            pendingUpdateApkChecksumUrl = p[Keys.PENDING_APK_CHECKSUM_URL] ?: "",
            updateCheckEtag = p[Keys.UPDATE_CHECK_ETAG] ?: "",
            updateCheckCachedVersion = p[Keys.UPDATE_CHECK_CACHED_VERSION] ?: "",
        )

    /**
     * 非阻塞获取首帧初始设置：优先内存最新快照，其次后台 IO 预热的主题模式缓存，
     * 避免 MainActivity.onCreate 主线程触发 SharedPreferences 或 DataStore 磁盘 I/O。
     */
    fun initialSettings(): AppSettings =
        latestSnapshot ?: AppSettings(
            themeMode = cachedBootThemeMode ?: DEFAULT_THEME_MODE,
            appLockEnabled = cachedBootAppLockEnabled ?: false,
            screenProtectionEnabled = cachedBootScreenProtectionEnabled ?: false,
        )

    suspend fun setVpnEnabled(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.ENABLE_VPN] = enabled }

    suspend fun setNetworksSortMode(mode: NetworkSortMode) = context.settingsDataStore.edit { it[Keys.NETWORKS_SORT_MODE] = mode.wireValue }

    /**
     * 关闭系统 VPN 模式并同步开启 SOCKS5 代理（单次 DataStore 原子写入），
     * 避免切换到仅引擎模式后既无 TUN 又无 SOCKS5 导致虚拟网流量无本地入口。
     */
    suspend fun disableVpnWithSocks5() =
        context.settingsDataStore.edit {
            it[Keys.ENABLE_VPN] = false
            it[Keys.SOCKS5_ENABLED] = true
        }

    suspend fun setSplitTunnelMode(mode: SplitTunnelMode) = context.settingsDataStore.edit { it[Keys.SPLIT_TUNNEL_MODE] = mode.wireValue }

    suspend fun setSplitTunnelApps(packages: Set<String>) =
        context.settingsDataStore.edit {
            it[Keys.SPLIT_TUNNEL_APPS] =
                packages
                    .mapNotNull { pkg -> pkg.trim().takeIf(String::isNotEmpty) }
                    .toSet()
        }

    suspend fun togglePinnedPeer(
        peerKey: String,
        legacyPeerKey: String? = null,
    ) {
        val normalized = peerKey.trim()
        if (normalized.isEmpty()) return
        val normalizedLegacy = legacyPeerKey?.trim()?.takeIf { it.isNotEmpty() && it != normalized }
        context.settingsDataStore.edit { prefs ->
            val current =
                prefs[Keys.PINNED_PEERS]
                    .orEmpty()
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .toMutableSet()
            val removedPrimary = current.remove(normalized)
            val removedLegacy = normalizedLegacy != null && current.remove(normalizedLegacy)
            if (!removedPrimary && !removedLegacy) {
                current.add(normalized)
            }
            prefs[Keys.PINNED_PEERS] = current
        }
    }

    suspend fun setAllowLanAccess(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.ALLOW_LAN_ACCESS] = enabled }

    suspend fun setThemeMode(mode: String) {
        synchronized(bootCacheLock) {
            if (!disableBootCacheSyncForTest) {
                cachedBootThemeMode = mode
            }
        }
        withContext(ioDispatcher) {
            synchronized(bootCacheLock) {
                if (!disableBootCacheSyncForTest) {
                    bootPrefs.edit().putString(BOOT_THEME_KEY, mode).apply()
                }
            }
        }
        context.settingsDataStore.edit { it[Keys.THEME] = mode }
    }

    suspend fun setAutoStart(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.AUTO_START] = enabled }

    suspend fun setAllowAutomationIntents(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.ALLOW_AUTOMATION_INTENTS] = enabled }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        synchronized(bootCacheLock) {
            if (!disableBootCacheSyncForTest) {
                cachedBootAppLockEnabled = enabled
            }
        }
        withContext(ioDispatcher) {
            synchronized(bootCacheLock) {
                if (!disableBootCacheSyncForTest) {
                    bootPrefs.edit().putBoolean(BOOT_APP_LOCK_ENABLED_KEY, enabled).apply()
                }
            }
        }
        context.settingsDataStore.edit { it[Keys.APP_LOCK_ENABLED] = enabled }
    }

    suspend fun setAppLockTimeoutSec(seconds: Int) =
        context.settingsDataStore.edit {
            it[Keys.APP_LOCK_TIMEOUT_SEC] = AppLockTimeout.sanitize(seconds)
        }

    suspend fun setLockQuickControls(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.LOCK_QUICK_CONTROLS] = enabled }

    suspend fun setScreenProtectionEnabled(enabled: Boolean) {
        synchronized(bootCacheLock) {
            if (!disableBootCacheSyncForTest) {
                cachedBootScreenProtectionEnabled = enabled
            }
        }
        withContext(ioDispatcher) {
            synchronized(bootCacheLock) {
                if (!disableBootCacheSyncForTest) {
                    bootPrefs.edit().putBoolean(BOOT_SCREEN_PROTECTION_KEY, enabled).apply()
                }
            }
        }
        context.settingsDataStore.edit { it[Keys.SCREEN_PROTECTION_ENABLED] = enabled }
    }

    override suspend fun setServiceDesiredRunning(running: Boolean) {
        context.settingsDataStore.edit { it[Keys.SERVICE_DESIRED_RUNNING] = running }
    }

    suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
        context.settingsDataStore.edit { it[Keys.NOTIFICATION_PERMISSION_PROMPTED] = prompted }
    }

    suspend fun setBatteryOptimizationPrompted(prompted: Boolean) {
        context.settingsDataStore.edit { it[Keys.BATTERY_OPTIMIZATION_PROMPTED] = prompted }
    }

    suspend fun setQuickTileAdded(added: Boolean) {
        context.settingsDataStore.edit { it[Keys.QUICK_TILE_ADDED] = added }
    }

    suspend fun setAutoTunnelEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_ENABLED] = enabled }
    }

    suspend fun addTrustedWifiSsid(ssid: String) {
        val normalized = normalizeWifiSsid(ssid) ?: return
        context.settingsDataStore.edit { prefs ->
            val current =
                prefs[Keys.TRUSTED_WIFI_SSIDS]
                    .orEmpty()
                    .mapNotNull(::normalizeWifiSsid)
                    .toMutableSet()
            current.add(normalized)
            prefs[Keys.TRUSTED_WIFI_SSIDS] = current

            val mappings =
                decodeWifiSsidNetworkMappings(prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS])
                    .toMutableMap()
            if (mappings.remove(normalized) != null) {
                if (mappings.isEmpty()) {
                    prefs.remove(Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS)
                } else {
                    prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS] = encodeWifiSsidNetworkMappings(mappings)
                }
            }
        }
    }

    suspend fun removeTrustedWifiSsid(ssid: String) {
        val normalized = normalizeWifiSsid(ssid) ?: return
        context.settingsDataStore.edit { prefs ->
            val current =
                prefs[Keys.TRUSTED_WIFI_SSIDS]
                    .orEmpty()
                    .mapNotNull(::normalizeWifiSsid)
                    .toMutableSet()
            current.remove(normalized)
            prefs[Keys.TRUSTED_WIFI_SSIDS] = current
        }
    }

    suspend fun setWifiSsidNetworkMapping(
        ssid: String,
        networkId: String,
    ) {
        val normalizedSsid = normalizeWifiSsid(ssid) ?: return
        val normalizedNetworkId = normalizeTargetNetworkId(networkId) ?: return
        context.settingsDataStore.edit { prefs ->
            val mappings =
                decodeWifiSsidNetworkMappings(prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS])
                    .toMutableMap()
            mappings[normalizedSsid] = normalizedNetworkId
            prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS] = encodeWifiSsidNetworkMappings(mappings)

            val trusted =
                prefs[Keys.TRUSTED_WIFI_SSIDS]
                    .orEmpty()
                    .mapNotNull(::normalizeWifiSsid)
                    .toMutableSet()
            if (trusted.remove(normalizedSsid)) {
                prefs[Keys.TRUSTED_WIFI_SSIDS] = trusted
            }
        }
    }

    suspend fun removeWifiSsidNetworkMapping(ssid: String) {
        val normalizedSsid = normalizeWifiSsid(ssid) ?: return
        context.settingsDataStore.edit { prefs ->
            val mappings =
                decodeWifiSsidNetworkMappings(prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS])
                    .toMutableMap()
            if (mappings.remove(normalizedSsid) != null) {
                if (mappings.isEmpty()) {
                    prefs.remove(Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS)
                } else {
                    prefs[Keys.AUTO_TUNNEL_WIFI_SSID_NETWORK_MAPPINGS] = encodeWifiSsidNetworkMappings(mappings)
                }
            }
        }
    }

    suspend fun setAutoTunnelUseWildcards(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_USE_WILDCARDS] = enabled }
    }

    suspend fun setAutoTunnelOnUntrustedWifi(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI] = enabled }
    }

    suspend fun setAutoTunnelUntrustedWifiNetworkId(networkId: String?) {
        val normalized = normalizeTargetNetworkId(networkId)
        context.settingsDataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID)
            } else {
                prefs[Keys.AUTO_TUNNEL_UNTRUSTED_WIFI_NETWORK_ID] = normalized
            }
        }
    }

    suspend fun setAutoTunnelOnMobileData(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_MOBILE_DATA] = enabled }
    }

    suspend fun setAutoTunnelMobileDataNetworkId(networkId: String?) {
        val normalized = normalizeTargetNetworkId(networkId)
        context.settingsDataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID)
            } else {
                prefs[Keys.AUTO_TUNNEL_MOBILE_DATA_NETWORK_ID] = normalized
            }
        }
    }

    suspend fun setAutoTunnelOnEthernet(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_ETHERNET] = enabled }
    }

    suspend fun setAutoTunnelEthernetNetworkId(networkId: String?) {
        val normalized = normalizeTargetNetworkId(networkId)
        context.settingsDataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID)
            } else {
                prefs[Keys.AUTO_TUNNEL_ETHERNET_NETWORK_ID] = normalized
            }
        }
    }

    suspend fun setAutoTunnelStopOnNoInternet(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_STOP_NO_INTERNET] = enabled }
    }

    suspend fun setAutoTunnelPauseOnCaptivePortal(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_PAUSE_CAPTIVE_PORTAL] = enabled }
    }

    suspend fun setAutoTunnelWifiStopDelaySec(seconds: Int) {
        context.settingsDataStore.edit {
            it[Keys.AUTO_TUNNEL_WIFI_STOP_DELAY_SEC] =
                seconds.coerceIn(AutoTunnelConfig.MIN_WIFI_STOP_DELAY_SEC..AutoTunnelConfig.MAX_WIFI_STOP_DELAY_SEC)
        }
    }

    suspend fun setAutoTunnelTileAdded(added: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_TUNNEL_TILE_ADDED] = added }
    }

    suspend fun setIdleSleepMinutes(minutes: Int) = context.settingsDataStore.edit { it[Keys.IDLE_SLEEP_MIN] = minutes.coerceIn(0..240) }

    suspend fun setSleepScheduleEnabled(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.SLEEP_SCHEDULE_ENABLED] = enabled }

    suspend fun setSleepScheduleWindow(
        startMinutes: Int,
        endMinutes: Int,
    ) = context.settingsDataStore.edit {
        it[Keys.SLEEP_SCHEDULE_START_MIN] = startMinutes.coerceIn(0 until 1440)
        it[Keys.SLEEP_SCHEDULE_END_MIN] = endMinutes.coerceIn(0 until 1440)
    }

    suspend fun setKeepAwakeWhileCharging(enabled: Boolean) = context.settingsDataStore.edit { it[Keys.KEEP_AWAKE_CHARGING] = enabled }

    suspend fun setKeepAwakeOnWirelessDebugging(enabled: Boolean) =
        context.settingsDataStore.edit { it[Keys.KEEP_AWAKE_WIRELESS_DEBUGGING] = enabled }

    suspend fun setSocks5(
        enabled: Boolean,
        port: Int,
    ) = context.settingsDataStore.edit {
        it[Keys.SOCKS5_ENABLED] = enabled
        it[Keys.SOCKS5_PORT] = port.coerceIn(1024..65535)
    }

    suspend fun setDnsServers(servers: List<String>) =
        context.settingsDataStore.edit {
            // 空列表也写键（空串）：区分「显式清空 = 核心内置回退」与「未设置 = 默认阿里 DoT」
            it[Keys.DNS_SERVERS] = servers.filter { s -> s.isNotBlank() }.joinToString("\n")
        }

    suspend fun resetDnsServers() =
        context.settingsDataStore.edit {
            it.remove(Keys.DNS_SERVERS)
        }

    suspend fun setCustomHosts(entries: List<String>) =
        context.settingsDataStore.edit {
            it[Keys.CUSTOM_HOSTS] = entries.map { line -> line.trim() }.filter { line -> line.isNotEmpty() }.joinToString("\n")
        }

    suspend fun setUpdateInterval(mode: String) = context.settingsDataStore.edit { it[Keys.UPDATE_INTERVAL] = mode }

    override suspend fun clearPendingUpdate() {
        context.settingsDataStore.edit {
            it.remove(Keys.PENDING_VERSION)
            it.remove(Keys.PENDING_URL)
            it.remove(Keys.PENDING_NOTES)
            it.remove(Keys.PENDING_APK_URL)
            it.remove(Keys.PENDING_APK_SIZE)
            it.remove(Keys.PENDING_APK_SHA256)
            it.remove(Keys.PENDING_APK_CHECKSUM_URL)
        }
    }

    override suspend fun recordUpdateCheck(
        checkedAt: Long,
        pendingUpdate: ReleaseInfo?,
        clearPending: Boolean,
    ) {
        context.settingsDataStore.edit {
            it[Keys.LAST_UPDATE_CHECK] = checkedAt
            when {
                pendingUpdate != null -> {
                    it[Keys.PENDING_VERSION] = pendingUpdate.version
                    it[Keys.PENDING_URL] = pendingUpdate.url
                    it[Keys.PENDING_NOTES] = pendingUpdate.notes ?: ""
                    it[Keys.PENDING_APK_URL] = pendingUpdate.apkUrl ?: ""
                    it[Keys.PENDING_APK_SIZE] = pendingUpdate.apkSize
                    it[Keys.PENDING_APK_SHA256] = pendingUpdate.apkSha256 ?: ""
                    it[Keys.PENDING_APK_CHECKSUM_URL] = pendingUpdate.apkChecksumUrl ?: ""
                }

                clearPending -> {
                    it.remove(Keys.PENDING_VERSION)
                    it.remove(Keys.PENDING_URL)
                    it.remove(Keys.PENDING_NOTES)
                    it.remove(Keys.PENDING_APK_URL)
                    it.remove(Keys.PENDING_APK_SIZE)
                    it.remove(Keys.PENDING_APK_SHA256)
                    it.remove(Keys.PENDING_APK_CHECKSUM_URL)
                }
            }
        }
    }

    override suspend fun saveUpdateCheckEtagCache(
        etag: String,
        cachedVersion: String,
    ) {
        val normalizedEtag = etag.trim()
        val normalizedVersion = cachedVersion.trim()
        if (normalizedEtag.isEmpty() || normalizedVersion.isEmpty()) {
            clearUpdateCheckEtagCache()
            return
        }
        context.settingsDataStore.edit {
            it[Keys.UPDATE_CHECK_ETAG] = normalizedEtag
            it[Keys.UPDATE_CHECK_CACHED_VERSION] = normalizedVersion
        }
    }

    override suspend fun clearUpdateCheckEtagCache() {
        context.settingsDataStore.edit {
            it.remove(Keys.UPDATE_CHECK_ETAG)
            it.remove(Keys.UPDATE_CHECK_CACHED_VERSION)
        }
    }

    private fun normalizeTargetNetworkId(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    private fun decodeWifiSsidNetworkMappings(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val decoded =
            runCatching { Json.decodeFromString<Map<String, String>>(raw) }
                .getOrNull()
                ?: return emptyMap()
        val sanitized = LinkedHashMap<String, String>(decoded.size)
        for ((rawSsid, rawNetworkId) in decoded) {
            val ssid = normalizeWifiSsid(rawSsid) ?: continue
            val networkId = normalizeTargetNetworkId(rawNetworkId) ?: continue
            sanitized[ssid] = networkId
        }
        return sanitized
    }

    private fun encodeWifiSsidNetworkMappings(mappings: Map<String, String>): String = Json.encodeToString(mappings)

    companion object {
        internal const val BOOT_PREFS_NAME = "settings_boot_cache"
        internal const val BOOT_THEME_KEY = "theme_mode"
        internal const val BOOT_APP_LOCK_ENABLED_KEY = "app_lock_enabled"
        internal const val BOOT_SCREEN_PROTECTION_KEY = "screen_protection_enabled"
        private const val DEFAULT_THEME_MODE = "system"

        private val bootCacheLock = Any()

        @Volatile
        private var cachedBootThemeMode: String? = null

        @Volatile
        private var cachedBootAppLockEnabled: Boolean? = null

        @Volatile
        private var cachedBootScreenProtectionEnabled: Boolean? = null

        @Volatile
        internal var disableBootCacheSyncForTest: Boolean = false

        /**
         * 在 IO 线程预热主题模式与安全锁首帧缓存，避免主线程首帧读取 SharedPreferences 触发磁盘 I/O。
         */
        fun preloadBootTheme(context: Context) {
            if (disableBootCacheSyncForTest) return
            val prefs =
                context.applicationContext
                    .getSharedPreferences(BOOT_PREFS_NAME, Context.MODE_PRIVATE)
            val theme = prefs.getString(BOOT_THEME_KEY, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
            val appLock = prefs.getBoolean(BOOT_APP_LOCK_ENABLED_KEY, false)
            val screenProtection = prefs.getBoolean(BOOT_SCREEN_PROTECTION_KEY, false)
            synchronized(bootCacheLock) {
                if (!disableBootCacheSyncForTest) {
                    if (cachedBootThemeMode == null) {
                        cachedBootThemeMode = theme
                    }
                    if (cachedBootAppLockEnabled == null) {
                        cachedBootAppLockEnabled = appLock
                    }
                    if (cachedBootScreenProtectionEnabled == null) {
                        cachedBootScreenProtectionEnabled = screenProtection
                    }
                }
            }
        }

        internal fun preloadBootThemeForTest(context: Context) {
            val prefs =
                context.applicationContext
                    .getSharedPreferences(BOOT_PREFS_NAME, Context.MODE_PRIVATE)
            val theme = prefs.getString(BOOT_THEME_KEY, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
            val appLock = prefs.getBoolean(BOOT_APP_LOCK_ENABLED_KEY, false)
            val screenProtection = prefs.getBoolean(BOOT_SCREEN_PROTECTION_KEY, false)
            synchronized(bootCacheLock) {
                if (cachedBootThemeMode == null) {
                    cachedBootThemeMode = theme
                }
                if (cachedBootAppLockEnabled == null) {
                    cachedBootAppLockEnabled = appLock
                }
                if (cachedBootScreenProtectionEnabled == null) {
                    cachedBootScreenProtectionEnabled = screenProtection
                }
            }
        }

        internal fun clearBootThemeCacheForTest() {
            synchronized(bootCacheLock) {
                cachedBootThemeMode = null
                cachedBootAppLockEnabled = null
                cachedBootScreenProtectionEnabled = null
            }
        }
    }
}
