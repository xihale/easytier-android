package com.easytier.android.ui.screens.settings

import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.service.quicksettings.TileService
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.BuildConfig
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.backup.BackupInspection
import com.easytier.android.core.backup.BackupRestoreManager
import com.easytier.android.core.backup.BackupSummary
import com.easytier.android.core.backup.PreparedBackupRestore
import com.easytier.android.core.vpn.AlwaysOnVpnStatus
import com.easytier.android.core.vpn.AutoTunnelReadiness
import com.easytier.android.core.vpn.AutoTunnelService
import com.easytier.android.core.vpn.AutomationComponents
import com.easytier.android.core.vpn.BootCompletedReceiver
import com.easytier.android.core.vpn.EasyTierVpnService
import com.easytier.android.core.vpn.QuickSettingsTileService
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.core.vpn.WifiSsidHelper
import com.easytier.android.core.vpn.formatMinutesOfDay
import com.easytier.android.core.vpn.hasEffectiveAutoTunnelTarget
import com.easytier.android.core.vpn.resolveAutoTunnelReadiness
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.data.store.SplitTunnelMode
import com.easytier.android.data.update.ApkDownloadState
import com.easytier.android.data.update.ApkUpdateError
import com.easytier.android.data.update.ApkUpdater
import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.data.update.UpdateCheckResult
import com.easytier.android.data.update.UpdateUrlValidator
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.ChoiceRow
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.OssLicensesDialog
import com.easytier.android.ui.components.PillBadge
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.SearchableTopBar
import com.easytier.android.ui.components.SectionHeader
import com.easytier.android.ui.components.SettingRow
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.TextInputDialog
import com.easytier.android.ui.components.dpadFocusRing
import com.easytier.android.ui.components.openVpnSettings
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.components.rememberWithVpnPermission
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.BackgroundPermission
import com.easytier.android.util.BatteryExemptionStatus
import com.easytier.android.util.Format
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.SettingsLaunchResult
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val WHITESPACE_REGEX = Regex("\\s+")

class SettingsViewModel internal constructor(
    private val repoProvider: () -> SettingsRepository,
    private val apkUpdaterProvider: () -> ApkUpdater,
    private val checkUpdateAction: suspend () -> UpdateCheckResult,
    private val recordUpdateCheckAction: suspend (
        checkedAt: Long,
        pendingUpdate: ReleaseInfo?,
        clearPending: Boolean,
    ) -> Unit,
    private val nowMillisProvider: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val serviceRunningProvider: () -> StateFlow<Boolean> = {
        EasyTierApp
            .get()
            .container.vpnController.serviceRunning
    },
    private val resetDnsServersAction: (suspend () -> Unit)? = null,
    private val networksFlowProvider: () -> Flow<List<SavedNetwork>> = {
        EasyTierApp
            .get()
            .container.networksRepository.networks
    },
    private val backupRestoreManagerProvider: () -> BackupRestoreManager = {
        EasyTierApp
            .get()
            .container.backupRestoreManager
    },
) : ViewModel() {
    constructor() : this(
        repoProvider = { EasyTierApp.get().container.settingsRepository },
        apkUpdaterProvider = { EasyTierApp.get().container.apkUpdater },
        checkUpdateAction = {
            EasyTierApp
                .get()
                .container.updateChecker
                .checkNow()
        },
        recordUpdateCheckAction = { checkedAt, pendingUpdate, clearPending ->
            EasyTierApp.get().container.settingsRepository.recordUpdateCheck(
                checkedAt = checkedAt,
                pendingUpdate = pendingUpdate,
                clearPending = clearPending,
            )
        },
    )

    private val repo: SettingsRepository by lazy(repoProvider)

    val settings: StateFlow<AppSettings> by lazy {
        repo.settings.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            repo.initialSettings(),
        )
    }

    val serviceRunning: StateFlow<Boolean> by lazy(serviceRunningProvider)

    val networks: StateFlow<List<SavedNetwork>> by lazy {
        networksFlowProvider()
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                emptyList(),
            )
    }

    val enabledNetworkCount: StateFlow<Int?> by lazy {
        networksFlowProvider()
            .map<List<SavedNetwork>, Int?> { networks -> networks.count { it.enabled } }
            .distinctUntilChanged()
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                null,
            )
    }

    fun setTheme(mode: String) = launchIO { repo.setThemeMode(mode) }

    fun setAutoStart(
        context: Context,
        enabled: Boolean,
    ) {
        val appContext = context.applicationContext
        launchIO {
            repo.setAutoStart(enabled)
            // 同步启用/禁用开机广播接收器组件（开机自启与自动隧道任一开启均需保留）
            BootCompletedReceiver.syncEnabled(
                context = appContext,
                autoStartOnBoot = enabled,
                autoTunnelEnabled = settings.value.autoTunnelEnabled,
            )
        }
    }

    fun setAutoTunnelEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        val appContext = context.applicationContext
        launchIO {
            repo.setAutoTunnelEnabled(enabled)
            BootCompletedReceiver.syncEnabled(
                context = appContext,
                autoStartOnBoot = settings.value.autoStartOnBoot,
                autoTunnelEnabled = enabled,
            )
            AutoTunnelService.syncServiceState(appContext, enabled)
        }
    }

    fun addTrustedWifiSsid(ssid: String) = launchIO { repo.addTrustedWifiSsid(ssid) }

    fun removeTrustedWifiSsid(ssid: String) = launchIO { repo.removeTrustedWifiSsid(ssid) }

    fun setWifiSsidNetworkMapping(
        ssid: String,
        networkId: String,
    ) = launchIO { repo.setWifiSsidNetworkMapping(ssid, networkId) }

    fun removeWifiSsidNetworkMapping(ssid: String) = launchIO { repo.removeWifiSsidNetworkMapping(ssid) }

    fun setAutoTunnelUseWildcards(enabled: Boolean) = launchIO { repo.setAutoTunnelUseWildcards(enabled) }

    fun setAutoTunnelOnUntrustedWifi(enabled: Boolean) = launchIO { repo.setAutoTunnelOnUntrustedWifi(enabled) }

    fun setAutoTunnelUntrustedWifiNetworkId(networkId: String?) = launchIO { repo.setAutoTunnelUntrustedWifiNetworkId(networkId) }

    fun setAutoTunnelOnMobileData(enabled: Boolean) = launchIO { repo.setAutoTunnelOnMobileData(enabled) }

    fun setAutoTunnelMobileDataNetworkId(networkId: String?) = launchIO { repo.setAutoTunnelMobileDataNetworkId(networkId) }

    fun setAutoTunnelOnEthernet(enabled: Boolean) = launchIO { repo.setAutoTunnelOnEthernet(enabled) }

    fun setAutoTunnelEthernetNetworkId(networkId: String?) = launchIO { repo.setAutoTunnelEthernetNetworkId(networkId) }

    fun setAutoTunnelStopOnNoInternet(enabled: Boolean) = launchIO { repo.setAutoTunnelStopOnNoInternet(enabled) }

    fun setAutoTunnelPauseOnCaptivePortal(enabled: Boolean) = launchIO { repo.setAutoTunnelPauseOnCaptivePortal(enabled) }

    fun setAutoTunnelWifiStopDelaySec(seconds: Int) = launchIO { repo.setAutoTunnelWifiStopDelaySec(seconds) }

    fun setAutoTunnelTileAdded(added: Boolean) = launchIO { repo.setAutoTunnelTileAdded(added) }

    fun setAllowAutomationIntents(
        context: Context,
        enabled: Boolean,
    ) {
        val appContext = context.applicationContext
        launchIO {
            repo.setAllowAutomationIntents(enabled)
            // 同步启用/禁用外部自动化广播接收器与透明跳板组件
            AutomationComponents.setEnabled(appContext, enabled)
        }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        val container = runCatching { EasyTierApp.get().container }.getOrNull()
        if (enabled) {
            container?.appLockManager?.onAppLockEnabledInSession()
        } else {
            container?.appLockManager?.onAppLockDisabled()
        }
        launchIO { repo.setAppLockEnabled(enabled) }
    }

    fun setAppLockTimeoutSec(seconds: Int) = launchIO { repo.setAppLockTimeoutSec(seconds) }

    fun setLockQuickControls(enabled: Boolean) = launchIO { repo.setLockQuickControls(enabled) }

    fun setScreenProtectionEnabled(enabled: Boolean) = launchIO { repo.setScreenProtectionEnabled(enabled) }

    fun setIdleSleepMinutes(minutes: Int) = launchIO { repo.setIdleSleepMinutes(minutes) }

    fun setSleepScheduleEnabled(enabled: Boolean) = launchIO { repo.setSleepScheduleEnabled(enabled) }

    fun setSleepScheduleWindow(
        startMinutes: Int,
        endMinutes: Int,
    ) = launchIO { repo.setSleepScheduleWindow(startMinutes, endMinutes) }

    fun setKeepAwakeWhileCharging(enabled: Boolean) = launchIO { repo.setKeepAwakeWhileCharging(enabled) }

    fun setKeepAwakeOnWirelessDebugging(enabled: Boolean) = launchIO { repo.setKeepAwakeOnWirelessDebugging(enabled) }

    fun setSocks5(
        enabled: Boolean,
        port: Int,
    ) = launchIO { repo.setSocks5(enabled, port) }

    fun setDnsServers(servers: List<String>) = launchIO { repo.setDnsServers(servers) }

    fun resetDnsServers() = launchIO { resetDnsServersAction?.invoke() ?: repo.resetDnsServers() }

    fun setCustomHosts(entries: List<String>) = launchIO { repo.setCustomHosts(entries) }

    fun setVpnEnabled(enabled: Boolean) = launchIO { repo.setVpnEnabled(enabled) }

    fun disableVpnWithSocks5() = launchIO { repo.disableVpnWithSocks5() }

    fun setBatteryOptimizationPrompted(prompted: Boolean) = launchIO { repo.setBatteryOptimizationPrompted(prompted) }

    fun setQuickTileAdded(added: Boolean) = launchIO { repo.setQuickTileAdded(added) }

    fun setSplitTunnelMode(mode: SplitTunnelMode) = launchIO { repo.setSplitTunnelMode(mode) }

    fun setSplitTunnelApps(packages: Set<String>) = launchIO { repo.setSplitTunnelApps(packages) }

    fun toggleSplitTunnelApp(packageName: String) {
        val current = settings.value.splitTunnelApps
        val next = if (packageName in current) current - packageName else current + packageName
        setSplitTunnelApps(next)
    }

    fun setUpdateInterval(mode: String) = launchIO { repo.setUpdateInterval(mode) }

    private val apkUpdater: ApkUpdater by lazy(apkUpdaterProvider)

    private val backupRestoreManager: BackupRestoreManager by lazy(backupRestoreManagerProvider)

    suspend fun createBackupArchive(passphrase: CharArray?): Result<ByteArray> = backupRestoreManager.createBackup(passphrase)

    suspend fun inspectBackupUri(
        context: Context,
        uri: Uri,
    ): Result<BackupInspection> =
        withContext(ioDispatcher) {
            runCatching {
                val inputStream =
                    context.contentResolver.openInputStream(uri)
                        ?: error("Unable to open backup file")
                inputStream.use { backupRestoreManager.inspectBackup(it).getOrThrow() }
            }
        }

    suspend fun prepareBackupRestore(
        archiveBytes: ByteArray,
        passphrase: CharArray?,
    ): Result<PreparedBackupRestore> = backupRestoreManager.prepareRestore(archiveBytes, passphrase)

    suspend fun commitBackupRestore(prepared: PreparedBackupRestore): Result<BackupSummary> = backupRestoreManager.commitRestore(prepared)

    val apkDownloadState: StateFlow<ApkDownloadState> by lazy { apkUpdater.state }

    fun startApkDownload(info: ReleaseInfo) = apkUpdater.startDownload(info)

    fun cancelApkDownload() = apkUpdater.cancel()

    fun cachedApk(
        version: String,
        expectedSize: Long,
        expectedSha256: String? = null,
    ): File? = apkUpdater.cachedApk(version, expectedSize, expectedSha256)

    private val _updateCheckResult = MutableStateFlow<UpdateCheckResult>(UpdateCheckResult.Idle)
    val updateCheckResult: StateFlow<UpdateCheckResult> = _updateCheckResult.asStateFlow()

    /**
     * 检查更新的一次性 UI 事件。与上面常驻的 updateCheckResult 状态分离：
     * 状态会在离开页面（进子页/切底栏）后保留，回来时 LaunchedEffect 会重放旧值，
     * 造成反复弹「已是最新」；事件只在检查真正发生时发送一次，收过即没了。
     */
    sealed interface UpdateUiEvent {
        data object UpToDate : UpdateUiEvent

        data object Failed : UpdateUiEvent

        data class Newer(
            val info: ReleaseInfo,
        ) : UpdateUiEvent
    }

    private val _updateEvents = Channel<UpdateUiEvent>(Channel.BUFFERED)
    val updateEvents: Flow<UpdateUiEvent> = _updateEvents.receiveAsFlow()

    // 手动「检查更新」：发一次性事件（轻提示/弹窗），同时落库（用于自动检查触发与关于卡展示）
    fun checkUpdate() {
        while (true) {
            val current = _updateCheckResult.value
            if (current is UpdateCheckResult.Checking) return
            if (_updateCheckResult.compareAndSet(current, UpdateCheckResult.Checking)) break
        }
        viewModelScope.launch {
            try {
                val result = checkUpdateAction()
                _updateCheckResult.value = result
                val now = nowMillisProvider()
                when (result) {
                    is UpdateCheckResult.Newer -> {
                        recordUpdateCheckAction(now, result.info, false)
                        _updateEvents.trySend(UpdateUiEvent.Newer(result.info))
                    }

                    is UpdateCheckResult.UpToDate -> {
                        recordUpdateCheckAction(now, null, true)
                        _updateEvents.trySend(UpdateUiEvent.UpToDate)
                    }

                    UpdateCheckResult.Error -> {
                        recordUpdateCheckAction(now, null, false)
                        _updateEvents.trySend(UpdateUiEvent.Failed)
                    }

                    UpdateCheckResult.Checking, UpdateCheckResult.Idle -> {
                        recordUpdateCheckAction(now, null, false)
                    }
                }
            } catch (e: CancellationException) {
                if (_updateCheckResult.value is UpdateCheckResult.Checking) {
                    _updateCheckResult.value = UpdateCheckResult.Idle
                }
                throw e
            }
        }
    }

    private fun launchIO(block: suspend () -> Unit) {
        viewModelScope.launch(ioDispatcher) { block() }
    }
}

private val THEME_OPTIONS =
    listOf(
        "system" to R.string.theme_system,
        "light" to R.string.theme_light,
        "dark" to R.string.theme_dark,
    )

private val UPDATE_INTERVAL_OPTIONS =
    listOf(
        "off" to R.string.update_freq_off,
        "startup" to R.string.update_freq_startup,
        "daily" to R.string.update_freq_daily,
        "weekly" to R.string.update_freq_weekly,
    )

internal enum class AppSettingSection(
    @StringRes val titleRes: Int,
) {
    Connection(R.string.settings_section_connection),
    General(R.string.settings_section_general),
    About(R.string.settings_section_about),
}

internal enum class AppSettingId {
    VpnMode,
    AlwaysOnVpn,
    AutoTunnel,
    SplitTunnel,
    Socks5Toggle,
    Socks5Port,
    DnsUpstream,
    ClashHelp,
    TomlIo,
    BackupRestore,
    AutoStart,
    ExternalAutomation,
    Sleep,
    Security,
    Permissions,
    QuickSettingsTile,
    Theme,
    DiagnosticLogs,
    CheckUpdate,
    AutoCheckInterval,
    ProjectHome,
    ReportBug,
    Licenses,
}

internal const val REPORT_BUG_URL = "https://github.com/xihale/easytier-android/issues/new"

internal fun formatAboutVersionCopyText(
    appVersion: String = BuildConfig.VERSION_NAME,
    coreVersion: String = BuildConfig.EASYTIER_CORE_VERSION,
    androidSdk: Int = Build.VERSION.SDK_INT,
): String = "EasyTier v$appVersion (Native)\nCore: $coreVersion\nAndroid SDK: $androidSdk"

internal fun buildReportBugUri(
    appVersion: String = BuildConfig.VERSION_NAME,
    coreVersion: String = BuildConfig.EASYTIER_CORE_VERSION,
    androidSdk: Int = Build.VERSION.SDK_INT,
): Uri =
    REPORT_BUG_URL
        .toUri()
        .buildUpon()
        .appendQueryParameter(
            "body",
            formatAboutVersionCopyText(
                appVersion = appVersion,
                coreVersion = coreVersion,
                androidSdk = androidSdk,
            ),
        ).build()

internal data class AppSettingMeta(
    val id: AppSettingId,
    val section: AppSettingSection,
    @StringRes val titleRes: Int,
    @StringRes val keywordsRes: Int,
)

internal val APP_SETTINGS_META =
    listOf(
        AppSettingMeta(
            AppSettingId.VpnMode,
            AppSettingSection.Connection,
            R.string.settings_vpn_mode,
            R.string.settings_keywords_vpn_mode,
        ),
        AppSettingMeta(
            AppSettingId.AlwaysOnVpn,
            AppSettingSection.Connection,
            R.string.settings_always_on_vpn,
            R.string.settings_keywords_always_on_vpn,
        ),
        AppSettingMeta(
            AppSettingId.AutoTunnel,
            AppSettingSection.Connection,
            R.string.settings_auto_tunnel,
            R.string.settings_keywords_auto_tunnel,
        ),
        AppSettingMeta(
            AppSettingId.SplitTunnel,
            AppSettingSection.Connection,
            R.string.settings_split_tunnel,
            R.string.settings_keywords_split_tunnel,
        ),
        AppSettingMeta(
            AppSettingId.Socks5Toggle,
            AppSettingSection.Connection,
            R.string.settings_socks5,
            R.string.settings_keywords_socks5,
        ),
        AppSettingMeta(
            AppSettingId.Socks5Port,
            AppSettingSection.Connection,
            R.string.settings_socks5_port,
            R.string.settings_keywords_socks5_port,
        ),
        AppSettingMeta(
            AppSettingId.DnsUpstream,
            AppSettingSection.Connection,
            R.string.settings_dns_upstream,
            R.string.settings_keywords_dns_upstream,
        ),
        AppSettingMeta(
            AppSettingId.ClashHelp,
            AppSettingSection.Connection,
            R.string.settings_clash_help,
            R.string.settings_keywords_clash_help,
        ),
        AppSettingMeta(
            AppSettingId.TomlIo,
            AppSettingSection.Connection,
            R.string.toml_io_title,
            R.string.settings_keywords_toml_io,
        ),
        AppSettingMeta(
            AppSettingId.BackupRestore,
            AppSettingSection.Connection,
            R.string.settings_backup_restore,
            R.string.settings_keywords_backup_restore,
        ),
        AppSettingMeta(
            AppSettingId.AutoStart,
            AppSettingSection.General,
            R.string.settings_start_on_boot,
            R.string.settings_keywords_auto_start,
        ),
        AppSettingMeta(
            AppSettingId.ExternalAutomation,
            AppSettingSection.General,
            R.string.settings_automation,
            R.string.settings_keywords_automation,
        ),
        AppSettingMeta(
            AppSettingId.Sleep,
            AppSettingSection.General,
            R.string.settings_sleep_entry,
            R.string.settings_keywords_sleep,
        ),
        AppSettingMeta(
            AppSettingId.Security,
            AppSettingSection.General,
            R.string.settings_security,
            R.string.settings_keywords_security,
        ),
        AppSettingMeta(
            AppSettingId.Permissions,
            AppSettingSection.General,
            R.string.settings_permissions,
            R.string.settings_keywords_permissions,
        ),
        AppSettingMeta(
            AppSettingId.QuickSettingsTile,
            AppSettingSection.General,
            R.string.settings_quick_tile,
            R.string.settings_keywords_quick_tile,
        ),
        AppSettingMeta(
            AppSettingId.Theme,
            AppSettingSection.General,
            R.string.settings_theme,
            R.string.settings_keywords_theme,
        ),
        AppSettingMeta(
            AppSettingId.DiagnosticLogs,
            AppSettingSection.General,
            R.string.settings_diagnostic_logs,
            R.string.settings_keywords_diagnostic_logs,
        ),
        AppSettingMeta(
            AppSettingId.CheckUpdate,
            AppSettingSection.About,
            R.string.settings_check_update,
            R.string.settings_keywords_check_update,
        ),
        AppSettingMeta(
            AppSettingId.AutoCheckInterval,
            AppSettingSection.About,
            R.string.settings_auto_check,
            R.string.settings_keywords_auto_check,
        ),
        AppSettingMeta(
            AppSettingId.ProjectHome,
            AppSettingSection.About,
            R.string.settings_project_home,
            R.string.settings_keywords_project_home,
        ),
        AppSettingMeta(
            AppSettingId.ReportBug,
            AppSettingSection.About,
            R.string.settings_report_bug,
            R.string.settings_keywords_report_bug,
        ),
        AppSettingMeta(
            AppSettingId.Licenses,
            AppSettingSection.About,
            R.string.settings_licenses,
            R.string.settings_keywords_licenses,
        ),
    )

internal fun formatDnsSummary(
    resources: Resources,
    dnsServers: List<String>,
    customHostsCount: Int,
): String {
    val upstreamSummary =
        when {
            dnsServers.isEmpty() -> resources.getString(R.string.settings_dns_default_subtitle)
            dnsServers.size == 1 -> dnsServers.first()
            else -> resources.getQuantityString(R.plurals.settings_dns_count_subtitle, dnsServers.size, dnsServers.size)
        }
    return if (customHostsCount <= 0) {
        upstreamSummary
    } else {
        resources.getQuantityString(
            R.plurals.settings_dns_with_hosts_subtitle,
            customHostsCount,
            upstreamSummary,
            customHostsCount,
        )
    }
}

internal fun buildAppSettingHaystacks(resources: Resources): Map<AppSettingId, String> =
    APP_SETTINGS_META.associate { meta ->
        meta.id to "${resources.getString(meta.titleRes)} ${resources.getString(meta.keywordsRes)}".lowercase()
    }

internal fun shouldShowQuickSettingsTilePrompt(
    sdkInt: Int = Build.VERSION.SDK_INT,
    quickTileAdded: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !quickTileAdded

internal data class QuickTileAddOutcome(
    val markTileAdded: Boolean,
    @StringRes val messageRes: Int,
)

@SuppressLint("InlinedApi")
internal fun resolveQuickTileAddResult(resultCode: Int): QuickTileAddOutcome =
    when (resultCode) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> {
            QuickTileAddOutcome(
                markTileAdded = true,
                messageRes = R.string.settings_quick_tile_added,
            )
        }

        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
            QuickTileAddOutcome(
                markTileAdded = true,
                messageRes = R.string.settings_quick_tile_already_added,
            )
        }

        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {
            QuickTileAddOutcome(
                markTileAdded = false,
                messageRes = R.string.settings_quick_tile_not_added,
            )
        }

        else -> {
            QuickTileAddOutcome(
                markTileAdded = false,
                messageRes = R.string.settings_quick_tile_failed,
            )
        }
    }

internal fun requestAddQuickSettingsTile(
    context: Context,
    tileServiceClass: Class<out TileService>,
    @StringRes labelRes: Int,
    onMarkTileAdded: () -> Unit,
    onShowMessage: (Int) -> Unit,
    @StringRes legacyMessageRes: Int? = null,
    sdkInt: Int = Build.VERSION.SDK_INT,
    requestTileAdd: ((Context, Class<out TileService>, Int, (Int) -> Unit, () -> Unit) -> Unit)? = null,
) {
    if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
        legacyMessageRes?.let(onShowMessage)
        return
    }
    val onResult: (Int) -> Unit = { resultCode ->
        val outcome = resolveQuickTileAddResult(resultCode)
        if (outcome.markTileAdded) {
            onMarkTileAdded()
        }
        onShowMessage(outcome.messageRes)
    }
    val onUnavailable: () -> Unit = {
        onShowMessage(R.string.settings_quick_tile_failed)
    }
    if (requestTileAdd != null) {
        requestTileAdd(context, tileServiceClass, labelRes, onResult, onUnavailable)
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        requestAddTileServiceApi33(
            context = context,
            tileServiceClass = tileServiceClass,
            labelRes = labelRes,
            onResult = onResult,
            onUnavailable = onUnavailable,
        )
    } else {
        onUnavailable()
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun requestAddTileServiceApi33(
    context: Context,
    tileServiceClass: Class<out TileService>,
    @StringRes labelRes: Int,
    onResult: (Int) -> Unit,
    onUnavailable: () -> Unit,
) {
    val statusBarManager = context.getSystemService(StatusBarManager::class.java)
    if (statusBarManager == null) {
        onUnavailable()
        return
    }
    runCatching {
        statusBarManager.requestAddTileService(
            ComponentName(context, tileServiceClass),
            context.getString(labelRes),
            Icon.createWithResource(context, R.drawable.ic_tile_easytier),
            context.mainExecutor,
        ) { resultCode ->
            onResult(resultCode)
        }
    }.onFailure {
        onUnavailable()
    }
}

internal fun filterAppSettings(
    query: String,
    enableSocks5: Boolean,
    staticHaystacks: Map<AppSettingId, String>,
    dynamicExtras: Map<AppSettingId, String> = emptyMap(),
    showQuickSettingsTile: Boolean = false,
): List<AppSettingMeta> {
    val tokens =
        query
            .trim()
            .lowercase()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotEmpty() }
    val visibleMetas =
        APP_SETTINGS_META.filter { meta ->
            if (meta.id == AppSettingId.QuickSettingsTile && !showQuickSettingsTile) return@filter false
            true
        }
    if (tokens.isEmpty()) return visibleMetas
    return visibleMetas.filter { meta ->
        if (meta.id == AppSettingId.Socks5Port && !enableSocks5) return@filter false
        val extra = dynamicExtras[meta.id].orEmpty()
        val base = staticHaystacks[meta.id].orEmpty()
        val haystack = if (extra.isEmpty()) base else "$base ${extra.lowercase()}"
        tokens.all { it in haystack }
    }
}

@Composable
fun SettingsScreen(
    onOpenAutoTunnel: () -> Unit = {},
    onOpenSplitTunnel: () -> Unit = {},
    onOpenDns: () -> Unit = {},
    onOpenClashHelp: () -> Unit = {},
    onOpenAutomation: () -> Unit = {},
    onOpenSleep: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    onOpenTomlIo: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
) {
    SettingsScreen(
        onOpenAutoTunnel = onOpenAutoTunnel,
        onOpenSplitTunnel = onOpenSplitTunnel,
        onOpenDns = onOpenDns,
        onOpenClashHelp = onOpenClashHelp,
        onOpenAutomation = onOpenAutomation,
        onOpenSleep = onOpenSleep,
        onOpenSecurity = onOpenSecurity,
        onOpenTomlIo = onOpenTomlIo,
        onOpenLogs = onOpenLogs,
        vm = vm,
        readWifiReadinessState = WifiSsidHelper::permissionState,
        readAlwaysOnStatus = EasyTierVpnService::queryAlwaysOnStatus,
    )
}

@Composable
internal fun SettingsScreen(
    onOpenAutoTunnel: () -> Unit = {},
    onOpenSplitTunnel: () -> Unit = {},
    onOpenDns: () -> Unit = {},
    onOpenClashHelp: () -> Unit = {},
    onOpenAutomation: () -> Unit = {},
    onOpenSleep: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    onOpenTomlIo: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
    readWifiReadinessState: (Context) -> WifiLocationPermissionState,
    readAlwaysOnStatus: () -> AlwaysOnVpnStatus = EasyTierVpnService::queryAlwaysOnStatus,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    val serviceRunning by vm.serviceRunning.collectAsStateWithLifecycle()
    val enabledNetworkCount by vm.enabledNetworkCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val snackbar = remember { SnackbarHostState() }

    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showSocks5Dialog by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var showUpdateIntervalDialog by remember { mutableStateOf(false) }
    var showBackupRestoreSheet by rememberSaveable { mutableStateOf(false) }
    var showPermissionsSheet by rememberSaveable { mutableStateOf(false) }
    var showAlwaysOnSheet by rememberSaveable { mutableStateOf(false) }
    var permissionsSheetError by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionsStatus by remember { mutableStateOf<PermissionsStatus?>(null) }
    var alwaysOnStatus by remember { mutableStateOf(readAlwaysOnStatus()) }
    var wifiReadinessState by remember { mutableStateOf(readWifiReadinessState(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(serviceRunning, readAlwaysOnStatus) {
        alwaysOnStatus = readAlwaysOnStatus()
    }

    fun openExternalUrl(uri: Uri) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure {
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(
                    message = resources.getString(R.string.settings_open_link_failed),
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    DisposableEffect(lifecycleOwner, context, readWifiReadinessState, readAlwaysOnStatus) {
        var refreshJob: Job? = null
        val appContext = context.applicationContext
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    wifiReadinessState = readWifiReadinessState(context)
                    alwaysOnStatus = readAlwaysOnStatus()
                    refreshJob?.cancel()
                    refreshJob =
                        scope.launch {
                            val notificationsEnabled =
                                BackgroundPermission.areNotificationsEnabledAsync(appContext)
                            val batteryStatus =
                                BackgroundPermission.batteryExemptionStatusAsync(appContext)
                            permissionsStatus =
                                PermissionsStatus(
                                    notificationsEnabled = notificationsEnabled,
                                    batteryStatus = batteryStatus,
                                )
                        }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            refreshJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    var updateDialogInfo by remember { mutableStateOf<ReleaseInfo?>(null) }
    var isBackgrounded by rememberSaveable { mutableStateOf(false) }
    val checkState by vm.updateCheckResult.collectAsStateWithLifecycle()
    var pendingInstallFile by remember { mutableStateOf<File?>(null) }
    var installJob by remember { mutableStateOf<Job?>(null) }
    var autoInstalledVersion by rememberSaveable { mutableStateOf<String?>(null) }

    lateinit var launchInstall: (File) -> Unit

    fun runInstallJob(block: suspend () -> Unit) {
        if (installJob?.isActive != true) {
            installJob =
                scope.launch {
                    try {
                        block()
                    } finally {
                        if (installJob === coroutineContext[Job]) {
                            installJob = null
                        }
                    }
                }
        }
    }

    fun showInstallFailedSnackbar(err: Throwable) {
        scope.launch {
            snackbar.showSnackbar(
                resources.getString(
                    R.string.update_install_failed,
                    err.message ?: err.javaClass.simpleName,
                ),
            )
        }
    }

    suspend fun installApkWithFeedback(file: File) {
        ApkUpdater.installApkAsync(context, file).onFailure(::showInstallFailedSnackbar)
    }

    val installPermLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            val file = pendingInstallFile
            pendingInstallFile = null
            if (file != null) {
                runInstallJob {
                    if (ApkUpdater.canInstallPackagesAsync(context)) {
                        installApkWithFeedback(file)
                    } else {
                        scope.launch {
                            val result =
                                snackbar.showSnackbar(
                                    message = resources.getString(R.string.update_install_permission_denied),
                                    actionLabel = resources.getString(R.string.update_retry),
                                    withDismissAction = true,
                                    duration = SnackbarDuration.Long,
                                )
                            if (result == SnackbarResult.ActionPerformed) {
                                launchInstall(file)
                            }
                        }
                    }
                }
            }
        }

    launchInstall = { file ->
        runInstallJob {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ApkUpdater.canInstallPackagesAsync(context)) {
                pendingInstallFile = file
                scope.launch {
                    snackbar.showSnackbar(resources.getString(R.string.update_install_permission_hint))
                }
                runCatching {
                    installPermLauncher.launch(ApkUpdater.manageInstallPermissionIntent(context))
                }.onFailure { err ->
                    pendingInstallFile = null
                    showInstallFailedSnackbar(err)
                }
            } else {
                installApkWithFeedback(file)
            }
        }
    }

    var showBatteryDialog by remember { mutableStateOf(false) }
    var vpnToggleJob by remember { mutableStateOf<Job?>(null) }

    fun disableVpnFromBatteryPrompt() {
        if (BackgroundPermission.hasCustomBatteryPolicy()) {
            vm.setBatteryOptimizationPrompted(true)
        }
        vm.disableVpnWithSocks5()
    }

    suspend fun showBatteryFallbackSnackbar(
        @StringRes messageRes: Int,
        onContinueAnyway: () -> Unit,
    ) {
        snackbar.currentSnackbarData?.dismiss()
        val res =
            snackbar.showSnackbar(
                message = resources.getString(messageRes),
                actionLabel = resources.getString(R.string.settings_battery_continue_anyway),
                duration = SnackbarDuration.Long,
            )
        if (res == SnackbarResult.ActionPerformed) {
            onContinueAnyway()
        }
    }

    val batteryLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            if (BackgroundPermission.hasCustomBatteryPolicy()) {
                disableVpnFromBatteryPrompt()
            } else {
                val appContext = context.applicationContext
                scope.launch {
                    val whitelisted = BackgroundPermission.isIgnoringBatteryOptimizationsAsync(appContext)
                    if (whitelisted) {
                        vm.disableVpnWithSocks5()
                    } else {
                        showBatteryFallbackSnackbar(
                            messageRes = R.string.settings_battery_not_whitelisted_snackbar,
                            onContinueAnyway = { vm.disableVpnWithSocks5() },
                        )
                    }
                }
            }
        }

    val haptics = rememberHaptics()
    val enableVpnWithPermission =
        rememberWithVpnPermission(
            enabled = true,
            onDenied = { haptics.reject() },
            onUseProxyMode = {
                vm.disableVpnWithSocks5()
                onOpenClashHelp()
            },
        ) {
            vm.setVpnEnabled(true)
        }

    BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
    }

    val s = settings
    val dnsSummary =
        remember(resources, resources.configuration.locales.toLanguageTags(), s.dnsServers, s.customHosts.size) {
            formatDnsSummary(resources, s.dnsServers, s.customHosts.size)
        }
    val themeLabel =
        THEME_OPTIONS
            .firstOrNull { it.first == s.themeMode }
            ?.let { stringResource(it.second) } ?: s.themeMode
    val updateIntervalLabel =
        UPDATE_INTERVAL_OPTIONS
            .firstOrNull { it.first == s.updateCheckInterval }
            ?.let { stringResource(it.second) }
            ?: stringResource(R.string.update_freq_off)

    val vpnSubtitle = vpnModeSubtitle(s)
    val alwaysOnSubtitle =
        stringResource(
            alwaysOnVpnRowSubtitleRes(
                status = alwaysOnStatus,
                enableVpn = s.enableVpn,
            ),
        )
    val splitTunnelSubtitle = splitTunnelSummarySubtitle(s)
    val socksSubtitle =
        if (s.enableSocks5) {
            stringResource(R.string.settings_socks5_on_subtitle, s.socks5Port)
        } else {
            stringResource(R.string.settings_socks5_off_subtitle)
        }
    val clashSubtitle = stringResource(R.string.settings_clash_help_subtitle)
    val tomlIoSubtitle = stringResource(R.string.settings_toml_io_subtitle)
    val backupRestoreSubtitle = stringResource(R.string.settings_backup_restore_subtitle)
    val bootSubtitle = stringResource(R.string.settings_start_on_boot_subtitle)
    val quickTileSubtitle = stringResource(R.string.settings_quick_tile_subtitle)
    val logsSubtitle = stringResource(R.string.settings_diagnostic_logs_subtitle)
    val showQuickTilePrompt =
        shouldShowQuickSettingsTilePrompt(
            quickTileAdded = s.quickTileAdded,
        )
    val sleepEntrySubtitle =
        when {
            s.idleSleepMinutes <= 0 -> {
                stringResource(R.string.settings_sleep_summary_off)
            }

            s.sleepScheduleEnabled -> {
                stringResource(
                    R.string.settings_sleep_summary_window,
                    formatMinutesOfDay(s.sleepScheduleStartMinutes),
                    formatMinutesOfDay(s.sleepScheduleEndMinutes),
                )
            }

            else -> {
                stringResource(R.string.settings_sleep_summary_always)
            }
        }

    val automationSubtitle =
        stringResource(
            if (s.allowAutomationIntents) {
                R.string.settings_automation_summary_on
            } else {
                R.string.settings_automation_summary_off
            },
        )
    val autoTunnelReadiness =
        resolveAutoTunnelReadiness(
            settings = s,
            hasTargetNetwork =
                if (enabledNetworkCount == null) {
                    true
                } else {
                    hasEffectiveAutoTunnelTarget(s, networks)
                },
            permissionState = wifiReadinessState,
        )
    val autoTunnelSubtitle =
        when (autoTunnelReadiness) {
            AutoTunnelReadiness.OFF -> {
                stringResource(R.string.settings_auto_tunnel_summary_off)
            }

            AutoTunnelReadiness.NO_ENABLED_NETWORK -> {
                stringResource(R.string.settings_auto_tunnel_summary_on_no_network)
            }

            AutoTunnelReadiness.NO_TRIGGERS_ENABLED -> {
                stringResource(R.string.settings_auto_tunnel_summary_on_no_triggers)
            }

            AutoTunnelReadiness.LOCATION_SERVICES_OFF -> {
                stringResource(R.string.settings_auto_tunnel_summary_on_location_off)
            }

            AutoTunnelReadiness.FOREGROUND_ONLY -> {
                stringResource(R.string.settings_auto_tunnel_summary_on_fg_only)
            }

            AutoTunnelReadiness.DENIED -> {
                stringResource(R.string.settings_auto_tunnel_summary_on_transport_only)
            }

            AutoTunnelReadiness.WATCHING -> {
                if (s.trustedWifiSsids.isNotEmpty()) {
                    stringResource(R.string.settings_auto_tunnel_summary_on, s.trustedWifiSsids.size)
                } else {
                    stringResource(R.string.settings_auto_tunnel_summary_on_no_wifi)
                }
            }
        }
    val securitySubtitle =
        stringResource(
            when {
                s.appLockEnabled && s.screenProtectionEnabled -> R.string.settings_security_summary_both
                s.appLockEnabled -> R.string.settings_security_summary_app_lock
                s.screenProtectionEnabled -> R.string.settings_security_summary_screen_protection
                else -> R.string.settings_security_summary_off
            },
        )
    val permissionsSubtitle =
        permissionsStatus?.let { status ->
            stringResource(
                permissionsSummarySubtitleRes(
                    notificationsEnabled = status.notificationsEnabled,
                    batteryStatus = status.batteryStatus,
                ),
            )
        }
    val staticHaystacks =
        remember(resources, resources.configuration.locales.toLanguageTags()) {
            buildAppSettingHaystacks(resources)
        }
    val customHostsSearchText =
        remember(s.customHosts) {
            s.customHosts.joinToString(" ").lowercase()
        }
    val isSearching = searchActive && searchQuery.isNotBlank()
    val filteredMetas =
        remember(
            searchQuery,
            isSearching,
            staticHaystacks,
            s.enableSocks5,
            s.socks5Port,
            s.dnsServers,
            s.customHosts,
            customHostsSearchText,
            vpnSubtitle,
            alwaysOnSubtitle,
            autoTunnelSubtitle,
            splitTunnelSubtitle,
            socksSubtitle,
            dnsSummary,
            clashSubtitle,
            tomlIoSubtitle,
            backupRestoreSubtitle,
            bootSubtitle,
            automationSubtitle,
            sleepEntrySubtitle,
            securitySubtitle,
            permissionsSubtitle,
            quickTileSubtitle,
            showQuickTilePrompt,
            themeLabel,
            logsSubtitle,
            updateIntervalLabel,
        ) {
            if (!isSearching) {
                APP_SETTINGS_META
            } else {
                filterAppSettings(
                    query = searchQuery,
                    enableSocks5 = s.enableSocks5,
                    staticHaystacks = staticHaystacks,
                    dynamicExtras =
                        mapOf(
                            AppSettingId.VpnMode to vpnSubtitle,
                            AppSettingId.AlwaysOnVpn to alwaysOnSubtitle,
                            AppSettingId.AutoTunnel to autoTunnelSubtitle,
                            AppSettingId.SplitTunnel to splitTunnelSubtitle,
                            AppSettingId.Socks5Toggle to socksSubtitle,
                            AppSettingId.Socks5Port to s.socks5Port.toString(),
                            AppSettingId.DnsUpstream to "$dnsSummary ${s.dnsServers.joinToString(" ")} $customHostsSearchText",
                            AppSettingId.ClashHelp to clashSubtitle,
                            AppSettingId.TomlIo to tomlIoSubtitle,
                            AppSettingId.BackupRestore to backupRestoreSubtitle,
                            AppSettingId.AutoStart to bootSubtitle,
                            AppSettingId.ExternalAutomation to automationSubtitle,
                            AppSettingId.Sleep to sleepEntrySubtitle,
                            AppSettingId.Security to securitySubtitle,
                            AppSettingId.Permissions to permissionsSubtitle.orEmpty(),
                            AppSettingId.QuickSettingsTile to quickTileSubtitle,
                            AppSettingId.Theme to themeLabel,
                            AppSettingId.DiagnosticLogs to logsSubtitle,
                            AppSettingId.AutoCheckInterval to updateIntervalLabel,
                        ),
                    showQuickSettingsTile = showQuickTilePrompt,
                )
            }
        }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            SearchableTopBar(
                searchActive = searchActive,
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onCloseSearch = { searchActive = false },
                placeholder = stringResource(R.string.settings_search_placeholder),
                label = "settingsTopBarMode",
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { searchActive = true },
                        modifier = Modifier.dpadFocusRing(shape = CircleShape),
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            stringResource(R.string.common_search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    ) { padding ->
        @Composable
        fun RenderSettingRow(id: AppSettingId) {
            when (id) {
                AppSettingId.VpnMode -> {
                    SwitchRow(
                        title = stringResource(R.string.settings_vpn_mode),
                        subtitle = vpnSubtitle,
                        icon = AppIcons.Shield,
                        checked = s.enableVpn,
                        onCheckedChange = { want ->
                            if (want) {
                                enableVpnWithPermission()
                            } else if (vpnToggleJob?.isActive != true) {
                                val appContext = context.applicationContext
                                vpnToggleJob =
                                    scope.launch {
                                        try {
                                            handleVpnModeToggle(
                                                want = false,
                                                isIgnoringBatteryOptimizations = {
                                                    BackgroundPermission.isIgnoringBatteryOptimizationsAsync(appContext)
                                                },
                                                isCustomBatteryPolicyRom = BackgroundPermission.hasCustomBatteryPolicy(),
                                                batteryOptimizationPrompted = s.batteryOptimizationPrompted,
                                                prepareVpn = { null },
                                                onEnableVpn = { vm.setVpnEnabled(true) },
                                                onRequestVpnPermission = {},
                                                onDisableVpnWithSocks5 = { vm.disableVpnWithSocks5() },
                                                onShowBatteryDialog = {
                                                    showBatteryDialog = true
                                                },
                                            )
                                        } finally {
                                            if (vpnToggleJob === coroutineContext[Job]) {
                                                vpnToggleJob = null
                                            }
                                        }
                                    }
                            }
                        },
                    )
                }

                AppSettingId.AlwaysOnVpn -> {
                    SettingRow(
                        title = stringResource(R.string.settings_always_on_vpn),
                        subtitle = alwaysOnSubtitle,
                        icon = AppIcons.VerifiedUser,
                        onClick = { showAlwaysOnSheet = true },
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.AutoTunnel -> {
                    SettingRow(
                        title = stringResource(R.string.settings_auto_tunnel),
                        subtitle = autoTunnelSubtitle,
                        icon = AppIcons.WifiLock,
                        onClick = onOpenAutoTunnel,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.SplitTunnel -> {
                    SettingRow(
                        title = stringResource(R.string.settings_split_tunnel),
                        subtitle = splitTunnelSubtitle,
                        icon = AppIcons.Tune,
                        onClick = onOpenSplitTunnel,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.Socks5Toggle -> {
                    SwitchRow(
                        title = stringResource(R.string.settings_socks5),
                        subtitle = socksSubtitle,
                        icon = AppIcons.Language,
                        checked = s.enableSocks5,
                        onCheckedChange = { vm.setSocks5(it, s.socks5Port) },
                    )
                }

                AppSettingId.Socks5Port -> {
                    SettingRow(
                        title = stringResource(R.string.settings_socks5_port),
                        icon = AppIcons.Tune,
                        onClick = { showSocks5Dialog = true },
                        trailing = {
                            Text(
                                s.socks5Port.toString(),
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum",
                                    ),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }

                AppSettingId.DnsUpstream -> {
                    SettingRow(
                        title = stringResource(R.string.settings_dns_upstream),
                        subtitle = dnsSummary,
                        icon = AppIcons.Dns,
                        onClick = onOpenDns,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.ClashHelp -> {
                    SettingRow(
                        title = stringResource(R.string.settings_clash_help),
                        subtitle = clashSubtitle,
                        icon = AppIcons.Description,
                        onClick = onOpenClashHelp,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.TomlIo -> {
                    SettingRow(
                        title = stringResource(R.string.toml_io_title),
                        subtitle = tomlIoSubtitle,
                        icon = AppIcons.Upload,
                        onClick = onOpenTomlIo,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.BackupRestore -> {
                    SettingRow(
                        title = stringResource(R.string.settings_backup_restore),
                        subtitle = backupRestoreSubtitle,
                        icon = AppIcons.SettingsBackupRestore,
                        onClick = { showBackupRestoreSheet = true },
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.AutoStart -> {
                    SwitchRow(
                        title = stringResource(R.string.settings_start_on_boot),
                        subtitle = bootSubtitle,
                        icon = AppIcons.PowerSettingsNew,
                        checked = s.autoStartOnBoot,
                        onCheckedChange = { vm.setAutoStart(context, it) },
                    )
                }

                AppSettingId.ExternalAutomation -> {
                    SettingRow(
                        title = stringResource(R.string.settings_automation),
                        subtitle = automationSubtitle,
                        icon = AppIcons.Bolt,
                        onClick = onOpenAutomation,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.Sleep -> {
                    SettingRow(
                        title = stringResource(R.string.settings_sleep_entry),
                        subtitle = sleepEntrySubtitle,
                        icon = AppIcons.DarkMode,
                        onClick = onOpenSleep,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.Security -> {
                    SettingRow(
                        title = stringResource(R.string.settings_security),
                        subtitle = securitySubtitle,
                        icon = AppIcons.Lock,
                        onClick = onOpenSecurity,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.Permissions -> {
                    SettingRow(
                        title = stringResource(R.string.settings_permissions),
                        subtitle = permissionsSubtitle,
                        icon = AppIcons.GppMaybe,
                        onClick = {
                            permissionsSheetError = null
                            showPermissionsSheet = true
                        },
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.QuickSettingsTile -> {
                    SettingRow(
                        title = stringResource(R.string.settings_quick_tile),
                        subtitle = quickTileSubtitle,
                        icon = AppIcons.DashboardCustomize,
                        onClick = {
                            requestAddQuickSettingsTile(
                                context = context,
                                tileServiceClass = QuickSettingsTileService::class.java,
                                labelRes = R.string.tile_label,
                                onMarkTileAdded = { vm.setQuickTileAdded(true) },
                                onShowMessage = { messageRes ->
                                    scope.launch {
                                        snackbar.currentSnackbarData?.dismiss()
                                        snackbar.showSnackbar(resources.getString(messageRes))
                                    }
                                },
                                legacyMessageRes = null,
                            )
                        },
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.Theme -> {
                    ChoiceRow(
                        title = stringResource(R.string.settings_theme),
                        value = themeLabel,
                        icon = AppIcons.DarkMode,
                        onClick = { showThemeDialog = true },
                    )
                }

                AppSettingId.DiagnosticLogs -> {
                    SettingRow(
                        title = stringResource(R.string.settings_diagnostic_logs),
                        subtitle = logsSubtitle,
                        icon = AppIcons.Terminal,
                        onClick = onOpenLogs,
                        trailing = { Chevron() },
                    )
                }

                AppSettingId.CheckUpdate -> {
                    val isChecking = checkState is UpdateCheckResult.Checking
                    SettingRow(
                        title = stringResource(R.string.settings_check_update),
                        icon = AppIcons.Download,
                        onClick = if (isChecking) null else ({ vm.checkUpdate() }),
                        trailing = {
                            if (isChecking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Chevron()
                            }
                        },
                    )
                }

                AppSettingId.AutoCheckInterval -> {
                    ChoiceRow(
                        title = stringResource(R.string.settings_auto_check),
                        value = updateIntervalLabel,
                        icon = AppIcons.Schedule,
                        onClick = { showUpdateIntervalDialog = true },
                    )
                }

                AppSettingId.ProjectHome -> {
                    SettingRow(
                        title = stringResource(R.string.settings_project_home),
                        icon = AppIcons.Language,
                        onClick = {
                            openExternalUrl("https://github.com/xihale/easytier-android".toUri())
                        },
                        trailing = {
                            Icon(
                                AppIcons.OpenInNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                }

                AppSettingId.ReportBug -> {
                    SettingRow(
                        title = stringResource(R.string.settings_report_bug),
                        icon = AppIcons.BugReport,
                        onClick = {
                            openExternalUrl(buildReportBugUri())
                        },
                        trailing = {
                            Icon(
                                AppIcons.OpenInNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                }

                AppSettingId.Licenses -> {
                    SettingRow(
                        title = stringResource(R.string.settings_licenses),
                        icon = AppIcons.Description,
                        onClick = { showLicenseDialog = true },
                        trailing = { Chevron() },
                    )
                }
            }
        }

        if (isSearching && filteredMetas.isEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = Icons.Filled.Search,
                    title = stringResource(R.string.settings_search_empty_title),
                    hint = stringResource(R.string.settings_search_empty_hint),
                )
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                if (isSearching) {
                    val grouped = filteredMetas.groupBy { it.section }
                    grouped.forEach { (section, items) ->
                        SectionHeader(
                            title = stringResource(section.titleRes),
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        GroupedSection {
                            items.forEach { meta ->
                                RenderSettingRow(meta.id)
                            }
                        }
                    }
                } else {
                    SectionHeader(
                        title = stringResource(R.string.settings_section_connection),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    GroupedSection {
                        RenderSettingRow(AppSettingId.VpnMode)
                        RenderSettingRow(AppSettingId.AlwaysOnVpn)
                        RenderSettingRow(AppSettingId.AutoTunnel)
                        RenderSettingRow(AppSettingId.SplitTunnel)
                        RenderSettingRow(AppSettingId.Socks5Toggle)
                        AnimatedVisibility(
                            visible = s.enableSocks5,
                            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                        ) {
                            RenderSettingRow(AppSettingId.Socks5Port)
                        }
                        RenderSettingRow(AppSettingId.DnsUpstream)
                        RenderSettingRow(AppSettingId.ClashHelp)
                        RenderSettingRow(AppSettingId.TomlIo)
                        RenderSettingRow(AppSettingId.BackupRestore)
                    }

                    SectionHeader(
                        title = stringResource(R.string.settings_section_general),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    GroupedSection {
                        RenderSettingRow(AppSettingId.AutoStart)
                        RenderSettingRow(AppSettingId.ExternalAutomation)
                        RenderSettingRow(AppSettingId.Sleep)
                        RenderSettingRow(AppSettingId.Security)
                        RenderSettingRow(AppSettingId.Permissions)
                        AnimatedVisibility(
                            visible = showQuickTilePrompt,
                            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                        ) {
                            RenderSettingRow(AppSettingId.QuickSettingsTile)
                        }
                        RenderSettingRow(AppSettingId.Theme)
                        RenderSettingRow(AppSettingId.DiagnosticLogs)
                    }

                    SectionHeader(
                        title = stringResource(R.string.settings_section_about),
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    GroupedSection {
                        AboutHeader(
                            themeMode = s.themeMode,
                            onCopyVersion = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(
                                            ClipData.newPlainText(
                                                "easytier_version",
                                                formatAboutVersionCopyText(),
                                            ),
                                        ),
                                    )
                                    snackbar.currentSnackbarData?.dismiss()
                                    snackbar.showSnackbar(
                                        message = resources.getString(R.string.about_version_copied_snackbar),
                                        duration = SnackbarDuration.Short,
                                    )
                                }
                            },
                        )
                        AnimatedVisibility(
                            visible = s.pendingUpdateVersion.isNotEmpty(),
                            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
                        ) {
                            SettingRow(
                                title = stringResource(R.string.update_new_version_title, s.pendingUpdateVersion),
                                icon = AppIcons.Download,
                                onClick = {
                                    isBackgrounded = false
                                    updateDialogInfo =
                                        ReleaseInfo(
                                            version = s.pendingUpdateVersion,
                                            url = s.pendingUpdateUrl,
                                            notes = s.pendingUpdateNotes.ifBlank { null },
                                            apkUrl = s.pendingUpdateApkUrl.ifBlank { null },
                                            apkSize = s.pendingUpdateApkSize,
                                            apkSha256 = s.pendingUpdateApkSha256.ifBlank { null },
                                            apkChecksumUrl = s.pendingUpdateApkChecksumUrl.ifBlank { null },
                                        )
                                },
                                trailing = {
                                    PendingUpdateBadge(
                                        downloadStateFlow = vm.apkDownloadState,
                                        pendingVersion = s.pendingUpdateVersion,
                                    )
                                },
                            )
                        }
                        RenderSettingRow(AppSettingId.CheckUpdate)
                        RenderSettingRow(AppSettingId.AutoCheckInterval)
                        RenderSettingRow(AppSettingId.ProjectHome)
                        RenderSettingRow(AppSettingId.ReportBug)
                        RenderSettingRow(AppSettingId.Licenses)
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }

    if (showThemeDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = THEME_OPTIONS,
            selected = s.themeMode,
            onSelect = {
                vm.setTheme(it)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false },
        )
    }
    if (showLicenseDialog) {
        OssLicensesDialog(onDismiss = { showLicenseDialog = false })
    }
    if (showBackupRestoreSheet) {
        val currentBackupSummary =
            remember(networks, s) {
                BackupSummary.from(networks, s)
            }
        BackupRestoreSheet(
            currentSummary = currentBackupSummary,
            serviceActive = serviceRunning || s.autoTunnelEnabled,
            hostLifecycleOwner = lifecycleOwner,
            onCreateBackupBytes = { chars -> vm.createBackupArchive(chars) },
            onInspectBackupUri = { uri -> vm.inspectBackupUri(context, uri) },
            onPrepareRestore = { bytes, chars -> vm.prepareBackupRestore(bytes, chars) },
            onCommitRestore = { prepared -> vm.commitBackupRestore(prepared) },
            onBackupSaved = {
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(
                        message = resources.getString(R.string.backup_saved_snackbar),
                        duration = SnackbarDuration.Short,
                    )
                }
            },
            onDismiss = { showBackupRestoreSheet = false },
        )
    }
    if (showPermissionsSheet) {
        PermissionsBottomSheet(
            status = permissionsStatus,
            alwaysOnStatus = alwaysOnStatus,
            enableVpn = s.enableVpn,
            autoTunnelEnabled = s.autoTunnelEnabled,
            idleSleepEnabled = s.idleSleepMinutes > 0,
            errorMessage = permissionsSheetError,
            onOpenNotificationSettings = {
                if (permissionsStatus == null) return@PermissionsBottomSheet
                permissionsSheetError = null
                val result = BackgroundPermission.launchNotificationSettings(context)
                if (result == SettingsLaunchResult.Failed) {
                    permissionsSheetError =
                        resources.getString(R.string.settings_permissions_open_failed_snackbar)
                }
            },
            onOpenBatterySettings = {
                val currentStatus = permissionsStatus ?: return@PermissionsBottomSheet
                permissionsSheetError = null
                val result =
                    BackgroundPermission.launchBatterySettingsForStatus(
                        context = context,
                        status = currentStatus.batteryStatus,
                    )
                if (result == SettingsLaunchResult.Failed) {
                    permissionsSheetError =
                        resources.getString(R.string.settings_permissions_open_failed_snackbar)
                }
            },
            onOpenAlwaysOnGuide = {
                permissionsSheetError = null
                showPermissionsSheet = false
                showAlwaysOnSheet = true
            },
            onDismiss = {
                permissionsSheetError = null
                showPermissionsSheet = false
            },
        )
    }
    if (showAlwaysOnSheet) {
        AlwaysOnVpnBottomSheet(
            status = alwaysOnStatus,
            enableVpn = s.enableVpn,
            autoTunnelEnabled = s.autoTunnelEnabled,
            idleSleepEnabled = s.idleSleepMinutes > 0,
            onOpenVpnSettings = { openVpnSettings(context) },
            onDismiss = { showAlwaysOnSheet = false },
        )
    }
    if (showBatteryDialog) {
        BatteryOptimizationDialog(
            onTurnOn = {
                showBatteryDialog = false
                val launchResult =
                    BackgroundPermission.launchBatteryOptimizationSettings(context) { intent ->
                        batteryLauncher.launch(intent)
                    }
                if (launchResult == SettingsLaunchResult.Failed) {
                    scope.launch {
                        showBatteryFallbackSnackbar(
                            messageRes = R.string.settings_battery_open_failed_snackbar,
                            onContinueAnyway = { disableVpnFromBatteryPrompt() },
                        )
                    }
                }
            },
            onContinueAnyway = {
                showBatteryDialog = false
                disableVpnFromBatteryPrompt()
            },
            onDismiss = { showBatteryDialog = false },
        )
    }
    if (showSocks5Dialog) {
        TextInputDialog(
            title = stringResource(R.string.settings_socks5_port),
            initialValue = s.socks5Port.toString(),
            label = stringResource(R.string.settings_port_dialog_label),
            keyboardType = KeyboardType.Number,
            monospace = true,
            validator = { raw ->
                val port = raw.toIntOrNull()
                if (port == null || port !in 1024..65535) {
                    resources.getString(R.string.settings_port_invalid, 1024, 65535)
                } else {
                    null
                }
            },
            onDismiss = { showSocks5Dialog = false },
            onConfirm = { text ->
                text.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { port ->
                    vm.setSocks5(s.enableSocks5, port)
                }
            },
        )
    }

    LaunchedEffect(Unit) {
        vm.updateEvents.collect { event ->
            when (event) {
                SettingsViewModel.UpdateUiEvent.UpToDate -> {
                    snackbar.showSnackbar(resources.getString(R.string.settings_uptodate))
                }

                SettingsViewModel.UpdateUiEvent.Failed -> {
                    snackbar.showSnackbar(resources.getString(R.string.settings_check_failed))
                }

                is SettingsViewModel.UpdateUiEvent.Newer -> {
                    isBackgrounded = false
                    updateDialogInfo = event.info
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        EasyTierApp.get().container.vpnController.serviceErrors.collect { message ->
            snackbar.showSnackbar(message)
        }
    }
    if (showUpdateIntervalDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.settings_auto_check_dialog_title),
            options = UPDATE_INTERVAL_OPTIONS,
            selected = s.updateCheckInterval,
            onSelect = {
                vm.setUpdateInterval(it)
                showUpdateIntervalDialog = false
            },
            onDismiss = { showUpdateIntervalDialog = false },
        )
    }
    LaunchedEffect(vm) {
        vm.apkDownloadState.collect { state ->
            val ready = state as? ApkDownloadState.Ready ?: return@collect
            if (autoInstalledVersion == ready.version) return@collect
            autoInstalledVersion = ready.version
            if (!isBackgrounded && updateDialogInfo?.version == ready.version) {
                launchInstall(ready.file)
            } else {
                launch {
                    val result =
                        snackbar.showSnackbar(
                            message = resources.getString(R.string.update_ready_snackbar, ready.version),
                            actionLabel = resources.getString(R.string.update_install_now),
                            withDismissAction = true,
                            duration = SnackbarDuration.Long,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        launchInstall(ready.file)
                    }
                }
            }
        }
    }
    updateDialogInfo?.let { info ->
        val cachedFile by produceState<File?>(
            initialValue = null,
            key1 = info.version,
            key2 = info.apkSize,
            key3 = info.apkSha256,
        ) {
            value =
                withContext(Dispatchers.IO) {
                    vm.cachedApk(info.version, info.apkSize, info.apkSha256)
                }
        }
        InAppUpdateDialog(
            info = info,
            downloadStateFlow = vm.apkDownloadState,
            cachedApk = cachedFile,
            onStartDownload = {
                autoInstalledVersion = null
                isBackgrounded = false
                vm.startApkDownload(info)
            },
            onCancelDownload = {
                isBackgrounded = false
                vm.cancelApkDownload()
            },
            onBackground = {
                isBackgrounded = true
                updateDialogInfo = null
            },
            onInstall = { file -> launchInstall(file) },
            onOpenBrowser = {
                if (UpdateUrlValidator.isValidReleasePageUrl(info.url)) {
                    openExternalUrl(info.url.toUri())
                }
                isBackgrounded = false
                updateDialogInfo = null
            },
            onDismiss = {
                isBackgrounded = false
                updateDialogInfo = null
            },
        )
    }
}

@Composable
internal fun vpnModeSubtitle(settings: AppSettings): String =
    when {
        settings.enableVpn -> stringResource(R.string.settings_vpn_mode_on_subtitle)
        settings.enableSocks5 -> stringResource(R.string.settings_vpn_mode_off_subtitle, settings.socks5Port)
        else -> stringResource(R.string.settings_vpn_mode_off_no_socks5_subtitle)
    }

@Composable
internal fun splitTunnelSummarySubtitle(settings: AppSettings): String {
    if (settings.enableVpn) {
        return formatSplitTunnelSummary(settings.splitTunnelMode, settings.splitTunnelApps.size)
    }
    return when {
        settings.splitTunnelMode == SplitTunnelMode.Off ||
            (settings.splitTunnelMode == SplitTunnelMode.Include && settings.splitTunnelApps.isEmpty()) -> {
            stringResource(R.string.settings_split_tunnel_summary_vpn_off)
        }

        else -> {
            val baseSummary = formatSplitTunnelSummary(settings.splitTunnelMode, settings.splitTunnelApps.size)
            stringResource(R.string.settings_split_tunnel_summary_vpn_off_with_rule, baseSummary)
        }
    }
}

internal suspend fun handleVpnModeToggle(
    want: Boolean,
    isIgnoringBatteryOptimizations: suspend () -> Boolean,
    prepareVpn: suspend () -> Intent?,
    onEnableVpn: () -> Unit,
    onRequestVpnPermission: (Intent) -> Unit,
    onDisableVpnWithSocks5: () -> Unit,
    onShowBatteryDialog: () -> Unit,
    isCustomBatteryPolicyRom: Boolean = false,
    batteryOptimizationPrompted: Boolean = false,
) {
    if (want) {
        val prepareIntent = prepareVpn()
        if (prepareIntent == null) {
            onEnableVpn()
        } else {
            onRequestVpnPermission(prepareIntent)
        }
    } else if ((isCustomBatteryPolicyRom && batteryOptimizationPrompted) || isIgnoringBatteryOptimizations()) {
        onDisableVpnWithSocks5()
    } else {
        onShowBatteryDialog()
    }
}

@Composable
internal fun BatteryOptimizationDialog(
    onTurnOn: () -> Unit,
    onContinueAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties().withGlobalSecurePolicy(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        shape = MaterialTheme.shapes.large,
        title = {
            GlobalSecureWindowEffect()
            Text(stringResource(R.string.settings_battery_title))
        },
        text = { Text(stringResource(R.string.settings_battery_body)) },
        confirmButton = {
            TextButton(onClick = onTurnOn) {
                Text(stringResource(R.string.common_turn_on))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
            TextButton(onClick = onContinueAnyway) {
                Text(stringResource(R.string.settings_battery_continue_anyway))
            }
        },
    )
}

@Composable
private fun PendingUpdateBadge(
    downloadStateFlow: StateFlow<ApkDownloadState>,
    pendingVersion: String,
) {
    val downloadState by downloadStateFlow.collectAsStateWithLifecycle()
    val pendingBadgeText =
        when (val ds = downloadState) {
            is ApkDownloadState.Downloading if ds.version == pendingVersion -> {
                val pct = ds.progress?.let { (it * 100).toInt() }
                if (pct != null) {
                    stringResource(R.string.update_badge_downloading, pct)
                } else {
                    Format.bytes(ds.downloadedBytes)
                }
            }

            is ApkDownloadState.Ready if ds.version == pendingVersion -> {
                stringResource(R.string.update_badge_ready)
            }

            else -> {
                stringResource(R.string.settings_new_badge)
            }
        }
    PillBadge(
        text = pendingBadgeText,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        labelColor = MaterialTheme.colorScheme.onErrorContainer,
    )
}

@Composable
private fun apkUpdateErrorMessage(error: ApkUpdateError): String =
    when (error) {
        is ApkUpdateError.HttpError -> stringResource(R.string.update_err_http, error.code)
        ApkUpdateError.NetworkError -> stringResource(R.string.update_err_network)
        ApkUpdateError.TooManyRedirects -> stringResource(R.string.update_err_too_many_redirects)
        ApkUpdateError.UntrustedUrl -> stringResource(R.string.update_err_untrusted_url)
        ApkUpdateError.ChecksumMissing -> stringResource(R.string.update_err_checksum_missing)
        ApkUpdateError.ChecksumMismatch -> stringResource(R.string.update_err_checksum_mismatch)
        ApkUpdateError.EmptyFile -> stringResource(R.string.update_err_empty_file)
        ApkUpdateError.SignatureMismatch -> stringResource(R.string.update_err_signature_mismatch)
        ApkUpdateError.Unknown -> stringResource(R.string.update_err_unknown)
    }

@Composable
private fun InAppUpdateDialog(
    info: ReleaseInfo,
    downloadStateFlow: StateFlow<ApkDownloadState>,
    cachedApk: File?,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onBackground: () -> Unit,
    onInstall: (File) -> Unit,
    onOpenBrowser: () -> Unit,
    onDismiss: () -> Unit,
) {
    val downloadState by downloadStateFlow.collectAsStateWithLifecycle()
    val activeDownload =
        (downloadState as? ApkDownloadState.Downloading)
            ?.takeIf { it.version == info.version }
    val readyFile =
        (downloadState as? ApkDownloadState.Ready)
            ?.takeIf { it.version == info.version }
            ?.file
            ?: cachedApk
    val failedState =
        (downloadState as? ApkDownloadState.Failed)
            ?.takeIf { it.version == info.version }
    val hasDirectApk = !info.apkUrl.isNullOrBlank()

    AlertDialog(
        onDismissRequest = {
            if (activeDownload != null) onBackground() else onDismiss()
        },
        properties = DialogProperties().withGlobalSecurePolicy(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        shape = MaterialTheme.shapes.large,
        title = {
            GlobalSecureWindowEffect()
            Text(stringResource(R.string.update_new_version_title, info.version))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text =
                            info.notes?.ifBlank { null }
                                ?: stringResource(R.string.update_new_version_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                when {
                    activeDownload != null -> {
                        val progress = activeDownload.progress
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text =
                                    stringResource(
                                        R.string.update_downloading_percent,
                                        Format.bytes(activeDownload.downloadedBytes),
                                        Format.bytes(activeDownload.totalBytes),
                                        (progress * 100).toInt(),
                                    ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text =
                                    stringResource(
                                        R.string.update_downloading_bytes,
                                        Format.bytes(activeDownload.downloadedBytes),
                                    ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    readyFile != null -> {
                        Text(
                            text = stringResource(R.string.update_ready_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    failedState != null -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.update_failed_hint,
                                        apkUpdateErrorMessage(failedState.error),
                                    ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (hasDirectApk) {
                                TextButton(
                                    onClick = onOpenBrowser,
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                ) {
                                    Text(stringResource(R.string.update_open_browser))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                activeDownload != null -> {
                    TextButton(onClick = onBackground) {
                        Text(stringResource(R.string.update_download_background))
                    }
                }

                readyFile != null -> {
                    TextButton(onClick = { onInstall(readyFile) }) {
                        Text(stringResource(R.string.update_install_now))
                    }
                }

                failedState != null && hasDirectApk -> {
                    TextButton(onClick = onStartDownload) {
                        Text(stringResource(R.string.update_retry))
                    }
                }

                hasDirectApk -> {
                    TextButton(onClick = onStartDownload) {
                        Text(stringResource(R.string.update_go))
                    }
                }

                else -> {
                    TextButton(onClick = onOpenBrowser) {
                        Text(stringResource(R.string.update_open_release))
                    }
                }
            }
        },
        dismissButton = {
            when {
                activeDownload != null -> {
                    TextButton(onClick = onCancelDownload) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }

                failedState != null -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_close))
                    }
                }

                else -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.update_later))
                    }
                }
            }
        },
    )
}

@Composable
internal fun AboutHeader(
    themeMode: String,
    appVersion: String = BuildConfig.VERSION_NAME,
    coreVersion: String = BuildConfig.EASYTIER_CORE_VERSION,
    onCopyVersion: () -> Unit = {},
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 20.dp, bottom = 16.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val isDarkTheme =
            when (themeMode) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }
        Box(
            modifier =
                Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (isDarkTheme) Color(0xFF131313) else Color(0xFFFAFAFC)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = stringResource(R.string.common_logo_cd),
                modifier = Modifier.size(100.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "EasyTier",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        Surface(
            onClick = onCopyVersion,
            modifier = Modifier.dpadFocusRing(shape = CircleShape),
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(50),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.about_version,
                            appVersion,
                            coreVersion,
                        ),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = AppIcons.ContentCopy,
                    contentDescription = stringResource(R.string.about_copy_version_cd),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.about_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Chevron() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal data class PermissionsStatus(
    val notificationsEnabled: Boolean,
    val batteryStatus: BatteryExemptionStatus,
)

@StringRes
internal fun permissionsSummarySubtitleRes(
    notificationsEnabled: Boolean,
    batteryStatus: BatteryExemptionStatus,
): Int =
    when {
        !notificationsEnabled && batteryStatus == BatteryExemptionStatus.NotWhitelisted -> {
            R.string.settings_permissions_summary_both_off
        }

        !notificationsEnabled -> {
            R.string.settings_permissions_summary_notifications_off
        }

        batteryStatus == BatteryExemptionStatus.NotWhitelisted -> {
            R.string.settings_permissions_summary_battery_restricted
        }

        batteryStatus == BatteryExemptionStatus.CustomRomManualVerify -> {
            R.string.settings_permissions_summary_battery_manual
        }

        else -> {
            R.string.settings_permissions_summary_all_ok
        }
    }

internal enum class AlwaysOnBadgeTone {
    Active,
    Neutral,
}

internal data class AlwaysOnBadgeUi(
    @StringRes val labelRes: Int,
    val tone: AlwaysOnBadgeTone,
)

internal enum class AlwaysOnConflictSeverity {
    Warning,
    Error,
}

internal data class AlwaysOnLockdownConflictUi(
    val severity: AlwaysOnConflictSeverity,
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
)

internal data class AlwaysOnVpnUiState(
    @StringRes val rowSubtitleRes: Int,
    val badge: AlwaysOnBadgeUi,
    @StringRes val permissionsDescriptionRes: Int,
    @StringRes val sheetFallbackDescriptionRes: Int?,
    val showLiveStatusRows: Boolean,
    val isEngineOnly: Boolean,
    val lockdownConflict: AlwaysOnLockdownConflictUi?,
)

internal fun resolveAlwaysOnVpnUiState(
    status: AlwaysOnVpnStatus,
    enableVpn: Boolean = true,
    autoTunnelEnabled: Boolean = false,
    idleSleepEnabled: Boolean = false,
): AlwaysOnVpnUiState {
    val isLockdownActive = status is AlwaysOnVpnStatus.Live && status.isLockdownEnabled
    val lockdownConflict =
        if (autoTunnelEnabled || idleSleepEnabled) {
            val severity =
                if (isLockdownActive) {
                    AlwaysOnConflictSeverity.Error
                } else {
                    AlwaysOnConflictSeverity.Warning
                }
            val titleRes =
                if (isLockdownActive) {
                    R.string.settings_always_on_vpn_lockdown_conflict_active_title
                } else {
                    R.string.settings_always_on_vpn_lockdown_conflict_title
                }
            val messageRes =
                when {
                    isLockdownActive && autoTunnelEnabled && idleSleepEnabled -> {
                        R.string.settings_always_on_vpn_lockdown_conflict_both
                    }

                    isLockdownActive && autoTunnelEnabled -> {
                        R.string.settings_always_on_vpn_lockdown_conflict_auto_tunnel
                    }

                    isLockdownActive -> {
                        R.string.settings_always_on_vpn_lockdown_conflict_idle_sleep
                    }

                    autoTunnelEnabled && idleSleepEnabled -> {
                        R.string.settings_always_on_vpn_lockdown_warning_both
                    }

                    autoTunnelEnabled -> {
                        R.string.settings_always_on_vpn_lockdown_warning_auto_tunnel
                    }

                    else -> {
                        R.string.settings_always_on_vpn_lockdown_warning_idle_sleep
                    }
                }
            AlwaysOnLockdownConflictUi(
                severity = severity,
                titleRes = titleRes,
                messageRes = messageRes,
            )
        } else {
            null
        }

    return when (status) {
        AlwaysOnVpnStatus.UnsupportedApi -> {
            if (!enableVpn) {
                AlwaysOnVpnUiState(
                    rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_vpn_off,
                    badge =
                        AlwaysOnBadgeUi(
                            labelRes = R.string.settings_always_on_vpn_status_vpn_off,
                            tone = AlwaysOnBadgeTone.Neutral,
                        ),
                    permissionsDescriptionRes = R.string.settings_permissions_always_on_desc_vpn_off,
                    sheetFallbackDescriptionRes = R.string.settings_always_on_vpn_fallback_vpn_off,
                    showLiveStatusRows = false,
                    isEngineOnly = true,
                    lockdownConflict = lockdownConflict,
                )
            } else {
                AlwaysOnVpnUiState(
                    rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_unsupported,
                    badge =
                        AlwaysOnBadgeUi(
                            labelRes = R.string.settings_permissions_status_manual_check,
                            tone = AlwaysOnBadgeTone.Neutral,
                        ),
                    permissionsDescriptionRes = R.string.settings_permissions_always_on_desc,
                    sheetFallbackDescriptionRes = R.string.settings_always_on_vpn_fallback_unsupported,
                    showLiveStatusRows = false,
                    isEngineOnly = false,
                    lockdownConflict = lockdownConflict,
                )
            }
        }

        AlwaysOnVpnStatus.ServiceInactive -> {
            if (!enableVpn) {
                AlwaysOnVpnUiState(
                    rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_vpn_off,
                    badge =
                        AlwaysOnBadgeUi(
                            labelRes = R.string.settings_always_on_vpn_status_vpn_off,
                            tone = AlwaysOnBadgeTone.Neutral,
                        ),
                    permissionsDescriptionRes = R.string.settings_permissions_always_on_desc_vpn_off,
                    sheetFallbackDescriptionRes = R.string.settings_always_on_vpn_fallback_vpn_off,
                    showLiveStatusRows = false,
                    isEngineOnly = true,
                    lockdownConflict = lockdownConflict,
                )
            } else {
                AlwaysOnVpnUiState(
                    rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_inactive,
                    badge =
                        AlwaysOnBadgeUi(
                            labelRes = R.string.settings_always_on_vpn_status_vpn_stopped,
                            tone = AlwaysOnBadgeTone.Neutral,
                        ),
                    permissionsDescriptionRes = R.string.settings_permissions_always_on_desc,
                    sheetFallbackDescriptionRes = R.string.settings_always_on_vpn_fallback_inactive,
                    showLiveStatusRows = false,
                    isEngineOnly = false,
                    lockdownConflict = lockdownConflict,
                )
            }
        }

        is AlwaysOnVpnStatus.Live -> {
            when {
                status.isAlwaysOn && status.isLockdownEnabled -> {
                    AlwaysOnVpnUiState(
                        rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_active_lockdown,
                        badge =
                            AlwaysOnBadgeUi(
                                labelRes = R.string.settings_always_on_vpn_status_lockdown,
                                tone = AlwaysOnBadgeTone.Active,
                            ),
                        permissionsDescriptionRes = R.string.settings_permissions_always_on_desc_lockdown,
                        sheetFallbackDescriptionRes = null,
                        showLiveStatusRows = true,
                        isEngineOnly = false,
                        lockdownConflict = lockdownConflict,
                    )
                }

                status.isAlwaysOn -> {
                    AlwaysOnVpnUiState(
                        rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_active,
                        badge =
                            AlwaysOnBadgeUi(
                                labelRes = R.string.settings_always_on_vpn_status_active,
                                tone = AlwaysOnBadgeTone.Active,
                            ),
                        permissionsDescriptionRes = R.string.settings_permissions_always_on_desc_active,
                        sheetFallbackDescriptionRes = null,
                        showLiveStatusRows = true,
                        isEngineOnly = false,
                        lockdownConflict = lockdownConflict,
                    )
                }

                else -> {
                    AlwaysOnVpnUiState(
                        rowSubtitleRes = R.string.settings_always_on_vpn_subtitle_off,
                        badge =
                            AlwaysOnBadgeUi(
                                labelRes = R.string.settings_always_on_vpn_status_off,
                                tone = AlwaysOnBadgeTone.Neutral,
                            ),
                        permissionsDescriptionRes = R.string.settings_permissions_always_on_desc,
                        sheetFallbackDescriptionRes = null,
                        showLiveStatusRows = true,
                        isEngineOnly = false,
                        lockdownConflict = lockdownConflict,
                    )
                }
            }
        }
    }
}

@StringRes
internal fun alwaysOnVpnRowSubtitleRes(
    status: AlwaysOnVpnStatus,
    enableVpn: Boolean = true,
): Int = resolveAlwaysOnVpnUiState(status = status, enableVpn = enableVpn).rowSubtitleRes

internal fun resolveAlwaysOnVpnBadge(
    status: AlwaysOnVpnStatus,
    enableVpn: Boolean = true,
): AlwaysOnBadgeUi = resolveAlwaysOnVpnUiState(status = status, enableVpn = enableVpn).badge

@Composable
internal fun AlwaysOnVpnBottomSheet(
    status: AlwaysOnVpnStatus,
    enableVpn: Boolean = true,
    autoTunnelEnabled: Boolean = false,
    idleSleepEnabled: Boolean = false,
    onOpenVpnSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val uiState =
        resolveAlwaysOnVpnUiState(
            status = status,
            enableVpn = enableVpn,
            autoTunnelEnabled = autoTunnelEnabled,
            idleSleepEnabled = idleSleepEnabled,
        )
    AppModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.settings_always_on_vpn),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_always_on_vpn_sheet_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                tonalElevation = 0.dp,
            ) {
                if (uiState.showLiveStatusRows && status is AlwaysOnVpnStatus.Live) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        AlwaysOnStatusRow(
                            label = stringResource(R.string.settings_always_on_vpn),
                            active = status.isAlwaysOn,
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                        AlwaysOnStatusRow(
                            label = stringResource(R.string.settings_always_on_vpn_lockdown_label),
                            active = status.isLockdownEnabled,
                        )
                    }
                } else {
                    val fallbackTextRes =
                        uiState.sheetFallbackDescriptionRes
                            ?: R.string.settings_always_on_vpn_fallback_inactive
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_always_on_vpn),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            PillBadge(
                                text = stringResource(uiState.badge.labelRes),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = stringResource(fallbackTextRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            uiState.lockdownConflict?.let { conflict ->
                val isError = conflict.severity == AlwaysOnConflictSeverity.Error
                val containerColor =
                    if (isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        statusColors.warningContainer
                    }
                val contentColor =
                    if (isError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        statusColors.onWarningContainer
                    }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = containerColor,
                    tonalElevation = 0.dp,
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = contentColor,
                            modifier =
                                Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(conflict.titleRes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = contentColor,
                            )
                            Text(
                                text = stringResource(conflict.messageRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = contentColor,
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.settings_always_on_vpn_steps_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                AlwaysOnGuideStep(
                    number = 1,
                    text = stringResource(R.string.settings_always_on_vpn_step_1),
                )
                AlwaysOnGuideStep(
                    number = 2,
                    text = stringResource(R.string.settings_always_on_vpn_step_2),
                )
                AlwaysOnGuideStep(
                    number = 3,
                    text = stringResource(R.string.settings_always_on_vpn_step_3),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOpenVpnSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_always_on_vpn_open_settings),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Icon(
                            imageVector = AppIcons.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.common_close),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlwaysOnStatusRow(
    label: String,
    active: Boolean,
) {
    val statusColors = LocalStatusColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        PillBadge(
            text =
                stringResource(
                    if (active) {
                        R.string.settings_always_on_vpn_status_active
                    } else {
                        R.string.settings_always_on_vpn_status_off
                    },
                ),
            containerColor =
                if (active) {
                    statusColors.successContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            labelColor =
                if (active) {
                    statusColors.onSuccessContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
    }
}

@Composable
private fun AlwaysOnGuideStep(
    number: Int,
    text: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            modifier = Modifier.size(24.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = number.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun PermissionsBottomSheet(
    status: PermissionsStatus?,
    alwaysOnStatus: AlwaysOnVpnStatus = AlwaysOnVpnStatus.ServiceInactive,
    enableVpn: Boolean = true,
    autoTunnelEnabled: Boolean = false,
    idleSleepEnabled: Boolean = false,
    errorMessage: String? = null,
    onOpenNotificationSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAlwaysOnGuide: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val isLoading = status == null
    AppModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_permissions),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_permissions_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    tonalElevation = 0.dp,
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val notificationsEnabled = status?.notificationsEnabled
                PermissionStatusCard(
                    icon = Icons.Filled.Notifications,
                    iconTint =
                        when (notificationsEnabled) {
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                            true -> statusColors.success
                            false -> MaterialTheme.colorScheme.primary
                        },
                    title = stringResource(R.string.settings_permissions_notifications_title),
                    description = stringResource(R.string.settings_permissions_notifications_desc),
                    badgeText =
                        stringResource(
                            when (notificationsEnabled) {
                                null -> R.string.settings_permissions_status_checking
                                true -> R.string.settings_permissions_status_granted
                                false -> R.string.settings_permissions_status_off
                            },
                        ),
                    badgeContainerColor =
                        when (notificationsEnabled) {
                            null -> MaterialTheme.colorScheme.surfaceContainerHigh
                            true -> statusColors.successContainer
                            false -> MaterialTheme.colorScheme.errorContainer
                        },
                    badgeLabelColor =
                        when (notificationsEnabled) {
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                            true -> statusColors.onSuccessContainer
                            false -> MaterialTheme.colorScheme.onErrorContainer
                        },
                    actionLabel = stringResource(R.string.settings_permissions_open_settings),
                    actionEnabled = !isLoading,
                    isPrimaryAction = notificationsEnabled == false,
                    onActionClick = onOpenNotificationSettings,
                )

                val batteryStatus = status?.batteryStatus
                val batteryBadgeText =
                    stringResource(
                        when (batteryStatus) {
                            null -> {
                                R.string.settings_permissions_status_checking
                            }

                            BatteryExemptionStatus.Whitelisted -> {
                                R.string.settings_permissions_status_unrestricted
                            }

                            BatteryExemptionStatus.CustomRomManualVerify -> {
                                R.string.settings_permissions_status_manual_check
                            }

                            BatteryExemptionStatus.NotWhitelisted -> {
                                R.string.settings_permissions_status_off
                            }
                        },
                    )
                val batteryBadgeContainer =
                    when (batteryStatus) {
                        null -> MaterialTheme.colorScheme.surfaceContainerHigh
                        BatteryExemptionStatus.Whitelisted -> statusColors.successContainer
                        BatteryExemptionStatus.CustomRomManualVerify -> statusColors.warningContainer
                        BatteryExemptionStatus.NotWhitelisted -> MaterialTheme.colorScheme.errorContainer
                    }
                val batteryBadgeLabel =
                    when (batteryStatus) {
                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                        BatteryExemptionStatus.Whitelisted -> statusColors.onSuccessContainer
                        BatteryExemptionStatus.CustomRomManualVerify -> statusColors.onWarningContainer
                        BatteryExemptionStatus.NotWhitelisted -> MaterialTheme.colorScheme.onErrorContainer
                    }
                val batteryDescription =
                    stringResource(
                        when (batteryStatus) {
                            null,
                            BatteryExemptionStatus.NotWhitelisted,
                            -> {
                                R.string.settings_permissions_battery_desc
                            }

                            BatteryExemptionStatus.CustomRomManualVerify -> {
                                R.string.settings_permissions_battery_desc_custom_rom
                            }

                            BatteryExemptionStatus.Whitelisted -> {
                                R.string.settings_permissions_battery_desc_whitelisted
                            }
                        },
                    )
                val batteryActionLabel =
                    stringResource(
                        when (batteryStatus) {
                            BatteryExemptionStatus.CustomRomManualVerify -> {
                                R.string.settings_permissions_open_app_info
                            }

                            null,
                            BatteryExemptionStatus.Whitelisted,
                            BatteryExemptionStatus.NotWhitelisted,
                            -> {
                                R.string.settings_permissions_open_settings
                            }
                        },
                    )

                PermissionStatusCard(
                    icon = AppIcons.Shield,
                    iconTint =
                        when (batteryStatus) {
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                            BatteryExemptionStatus.Whitelisted -> statusColors.success
                            BatteryExemptionStatus.CustomRomManualVerify -> statusColors.warning
                            BatteryExemptionStatus.NotWhitelisted -> MaterialTheme.colorScheme.primary
                        },
                    title = stringResource(R.string.settings_permissions_battery_title),
                    description = batteryDescription,
                    badgeText = batteryBadgeText,
                    badgeContainerColor = batteryBadgeContainer,
                    badgeLabelColor = batteryBadgeLabel,
                    actionLabel = batteryActionLabel,
                    actionEnabled = !isLoading,
                    isPrimaryAction =
                        batteryStatus == BatteryExemptionStatus.NotWhitelisted ||
                            batteryStatus == BatteryExemptionStatus.CustomRomManualVerify,
                    onActionClick = onOpenBatterySettings,
                )

                val alwaysOnUi =
                    resolveAlwaysOnVpnUiState(
                        status = alwaysOnStatus,
                        enableVpn = enableVpn,
                        autoTunnelEnabled = autoTunnelEnabled,
                        idleSleepEnabled = idleSleepEnabled,
                    )
                val alwaysOnBadge = alwaysOnUi.badge
                val alwaysOnActive = alwaysOnBadge.tone == AlwaysOnBadgeTone.Active
                val alwaysOnDescription = stringResource(alwaysOnUi.permissionsDescriptionRes)
                PermissionStatusCard(
                    icon = AppIcons.VerifiedUser,
                    iconTint =
                        when {
                            alwaysOnActive -> statusColors.success
                            alwaysOnUi.isEngineOnly -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.primary
                        },
                    title = stringResource(R.string.settings_always_on_vpn),
                    description = alwaysOnDescription,
                    badgeText = stringResource(alwaysOnBadge.labelRes),
                    badgeContainerColor =
                        if (alwaysOnActive) {
                            statusColors.successContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    badgeLabelColor =
                        if (alwaysOnActive) {
                            statusColors.onSuccessContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    actionLabel = stringResource(R.string.settings_permissions_always_on_action),
                    actionEnabled = true,
                    isPrimaryAction = !alwaysOnActive && !alwaysOnUi.isEngineOnly,
                    onActionClick = onOpenAlwaysOnGuide,
                )
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    description: String,
    badgeText: String,
    badgeContainerColor: Color,
    badgeLabelColor: Color,
    actionLabel: String,
    actionEnabled: Boolean = true,
    isPrimaryAction: Boolean = true,
    onActionClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        PillBadge(
                            text = badgeText,
                            containerColor = badgeContainerColor,
                            labelColor = badgeLabelColor,
                        )
                    }
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                FilledTonalButton(
                    onClick = onActionClick,
                    enabled = actionEnabled,
                    shape = MaterialTheme.shapes.medium,
                    colors =
                        if (isPrimaryAction) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
