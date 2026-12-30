package com.easytier.android.ui.screens.settings

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.R
import com.easytier.android.core.vpn.AutoTunnelNetworkState
import com.easytier.android.core.vpn.AutoTunnelReadiness
import com.easytier.android.core.vpn.AutoTunnelService
import com.easytier.android.core.vpn.AutoTunnelTileService
import com.easytier.android.core.vpn.NetworkTransport
import com.easytier.android.core.vpn.WifiLocationPermissionState
import com.easytier.android.core.vpn.WifiSsidHelper
import com.easytier.android.core.vpn.hasEffectiveAutoTunnelTarget
import com.easytier.android.core.vpn.isExclusionWifiRule
import com.easytier.android.core.vpn.isTrustedWifiSsid
import com.easytier.android.core.vpn.matchesTrustedWifiRule
import com.easytier.android.core.vpn.matchingTrustedWifiRule
import com.easytier.android.core.vpn.normalizeWifiSsid
import com.easytier.android.core.vpn.resolveAutoTunnelReadiness
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.GroupedSection
import com.easytier.android.ui.components.RadioChoiceDialog
import com.easytier.android.ui.components.SettingsSectionLabel
import com.easytier.android.ui.components.SwitchRow
import com.easytier.android.ui.components.appSwitchColors
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

private val STOP_DELAY_OPTIONS =
    listOf(
        "0" to R.string.auto_tunnel_stop_delay_0,
        "3" to R.string.auto_tunnel_stop_delay_3,
        "5" to R.string.auto_tunnel_stop_delay_5,
        "10" to R.string.auto_tunnel_stop_delay_10,
        "15" to R.string.auto_tunnel_stop_delay_15,
        "30" to R.string.auto_tunnel_stop_delay_30,
    )

/** 自动隧道设置页：管理受信任 Wi-Fi 白名单、定位权限状态、传输触发条件与稳定性选项。 */
@Composable
fun AutoTunnelSettingsScreen(onBack: () -> Unit) {
    val vm: SettingsViewModel = viewModel()
    AutoTunnelSettingsScreen(
        vm = vm,
        onBack = onBack,
    )
}

@Composable
internal fun AutoTunnelSettingsScreen(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    liveNetworkStateFlow: StateFlow<AutoTunnelNetworkState?> = AutoTunnelService.liveNetworkState,
    readPermissionState: (Context) -> WifiLocationPermissionState = WifiSsidHelper::permissionState,
    readCurrentWifiSsid: (Context) -> String? = WifiSsidHelper::readCurrentWifiSsid,
    readCurrentNetworkState: (Context) -> AutoTunnelNetworkState = WifiSsidHelper::readCurrentNetworkState,
    openAppSettings: (Context) -> Boolean = ::openAppDetailsSettings,
    openLocationSettings: (Context) -> Unit = ::openLocationSourceSettings,
    shouldShowPermissionRationale: (Activity, String) -> Boolean = ActivityCompat::shouldShowRequestPermissionRationale,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val savedNetworks by vm.networks.collectAsStateWithLifecycle()
    val enabledNetworkCount by vm.enabledNetworkCount.collectAsStateWithLifecycle()
    val liveNetworkState by liveNetworkStateFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var permissionState by remember { mutableStateOf(readPermissionState(context)) }
    var fallbackNetworkState by remember { mutableStateOf<AutoTunnelNetworkState?>(null) }
    var fallbackWifiSsid by remember { mutableStateOf<String?>(null) }
    var hadLiveNetworkState by remember { mutableStateOf(false) }
    var pendingMapCurrentWifiSsid by remember { mutableStateOf<String?>(null) }
    val refreshJobHolder = remember { AtomicReference<Job?>(null) }
    val addCurrentWifiJobHolder = remember { AtomicReference<Job?>(null) }
    val mapCurrentWifiJobHolder = remember { AtomicReference<Job?>(null) }

    fun refreshWifiAndPermissionState() {
        val latestPermission = readPermissionState(context)
        permissionState = latestPermission
        if (!latestPermission.canReadInForeground) {
            fallbackWifiSsid = null
        }
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val snapshot = withContext(ioDispatcher) { readCurrentNetworkState(context) }
                val ssid =
                    if (latestPermission.canReadInForeground) {
                        withContext(ioDispatcher) { readCurrentWifiSsid(context) }
                    } else {
                        null
                    }
                if (refreshJobHolder.get() === coroutineContext[Job]) {
                    fallbackNetworkState = snapshot
                    fallbackWifiSsid = ssid
                }
            }
        refreshJobHolder.getAndSet(job)?.cancel()
        job.start()
    }

    LaunchedEffect(liveNetworkState) {
        if (liveNetworkState != null) {
            hadLiveNetworkState = true
        } else if (hadLiveNetworkState) {
            refreshWifiAndPermissionState()
        }
    }

    fun showMessage(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    fun showActionSnackbar(
        message: String,
        actionLabel: String,
        onAction: () -> Unit,
    ) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result =
                snackbar.showSnackbar(
                    message = message,
                    actionLabel = actionLabel,
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) {
                onAction()
            }
        }
    }

    fun openAppSettingsOrShowError() {
        if (!openAppSettings(context)) {
            showMessage(resources.getString(R.string.auto_tunnel_snackbar_open_settings_failed))
        }
    }

    fun showPermanentDenialFallback() {
        showActionSnackbar(
            message = resources.getString(R.string.auto_tunnel_snackbar_permission_permanently_denied),
            actionLabel = resources.getString(R.string.auto_tunnel_perm_action_settings),
            onAction = ::openAppSettingsOrShowError,
        )
    }

    val backgroundLocationLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            refreshWifiAndPermissionState()
            if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val activity = context.findActivity()
                val canAskAgain =
                    activity != null &&
                        shouldShowPermissionRationale(
                            activity,
                            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                        )
                if (!canAskAgain) {
                    showPermanentDenialFallback()
                }
            }
        }

    val foregroundLocationLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { results ->
            refreshWifiAndPermissionState()
            val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
            if (!fineGranted) {
                val activity = context.findActivity()
                val canAskAgain =
                    activity != null &&
                        shouldShowPermissionRationale(
                            activity,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        )
                if (!canAskAgain) {
                    showPermanentDenialFallback()
                }
            }
        }

    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshWifiAndPermissionState()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            refreshJobHolder.getAndSet(null)?.cancel()
            addCurrentWifiJobHolder.getAndSet(null)?.cancel()
            mapCurrentWifiJobHolder.getAndSet(null)?.cancel()
        }
    }

    fun requestLocationPermission() {
        when (permissionState) {
            WifiLocationPermissionState.DENIED -> {
                runCatching {
                    foregroundLocationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }.onFailure {
                    openAppSettingsOrShowError()
                }
            }

            WifiLocationPermissionState.LOCATION_SERVICES_OFF -> {
                openLocationSettings(context)
            }

            WifiLocationPermissionState.FOREGROUND_ONLY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }.onFailure {
                        openAppSettingsOrShowError()
                    }
                } else {
                    refreshWifiAndPermissionState()
                }
            }

            WifiLocationPermissionState.GRANTED -> {
                refreshWifiAndPermissionState()
            }
        }
    }

    val baseNetworkState = liveNetworkState ?: fallbackNetworkState
    val effectiveNetworkState =
        when {
            baseNetworkState == null -> {
                if (permissionState.canReadInForeground && fallbackWifiSsid != null) {
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.WIFI,
                        wifiSsid = fallbackWifiSsid,
                        hasInternet = true,
                        hasValidatedInternet = true,
                        locationPermissionGranted = permissionState.isReady,
                    )
                } else {
                    AutoTunnelNetworkState(
                        transport = NetworkTransport.NONE,
                        locationPermissionGranted = permissionState.isReady,
                    )
                }
            }

            baseNetworkState.transport == NetworkTransport.WIFI &&
                baseNetworkState.normalizedSsid == null &&
                permissionState.canReadInForeground &&
                fallbackWifiSsid != null -> {
                baseNetworkState.copy(wifiSsid = fallbackWifiSsid)
            }

            else -> {
                baseNetworkState
            }
        }
    val effectiveCurrentWifiSsid =
        if (!permissionState.canReadInForeground) {
            null
        } else if (liveNetworkState != null) {
            if (effectiveNetworkState.transport == NetworkTransport.WIFI) {
                effectiveNetworkState.normalizedSsid
            } else {
                null
            }
        } else {
            effectiveNetworkState.normalizedSsid ?: fallbackWifiSsid
        }

    AutoTunnelSettingsContent(
        settings = settings,
        savedNetworks = savedNetworks,
        hasTargetNetwork =
            if (enabledNetworkCount == null) {
                true
            } else {
                hasEffectiveAutoTunnelTarget(settings, savedNetworks)
            },
        permissionState = permissionState,
        currentWifiSsid = effectiveCurrentWifiSsid,
        networkState = effectiveNetworkState,
        pendingMapSsid = pendingMapCurrentWifiSsid,
        onConsumePendingMapSsid = { pendingMapCurrentWifiSsid = null },
        snackbarHostState = snackbar,
        onToggleEnabled = { enabled -> vm.setAutoTunnelEnabled(context, enabled) },
        onRequestLocationPermission = ::requestLocationPermission,
        onOpenAppSettings = ::openAppSettingsOrShowError,
        onOpenLocationSettings = { openLocationSettings(context) },
        onCopySsid = { ssid ->
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("wifi_ssid", ssid)))
                showMessage(resources.getString(R.string.auto_tunnel_snackbar_ssid_copied))
            }
        },
        onTrustSsid = { rawSsid ->
            val normalized = normalizeWifiSsid(rawSsid)
            if (normalized != null) {
                val hasSavedMapping = !settings.wifiSsidNetworkMappings[normalized].isNullOrBlank()
                if (
                    !hasSavedMapping &&
                    (
                        isTrustedWifiSsid(normalized, settings.trustedWifiSsids, settings.autoTunnelUseWildcards) ||
                            normalized in settings.trustedWifiSsids
                    )
                ) {
                    showMessage(resources.getString(R.string.auto_tunnel_snackbar_already_trusted, normalized))
                } else {
                    vm.addTrustedWifiSsid(normalized)
                    showMessage(resources.getString(R.string.auto_tunnel_snackbar_added, normalized))
                }
            }
        },
        onAddCurrentWifi = {
            val latestPermission = readPermissionState(context)
            permissionState = latestPermission
            when (latestPermission) {
                WifiLocationPermissionState.DENIED -> {
                    refreshJobHolder.getAndSet(null)?.cancel()
                    addCurrentWifiJobHolder.getAndSet(null)?.cancel()
                    fallbackWifiSsid = null
                    showMessage(resources.getString(R.string.auto_tunnel_snackbar_need_location))
                    requestLocationPermission()
                }

                WifiLocationPermissionState.LOCATION_SERVICES_OFF -> {
                    refreshJobHolder.getAndSet(null)?.cancel()
                    addCurrentWifiJobHolder.getAndSet(null)?.cancel()
                    fallbackWifiSsid = null
                    showActionSnackbar(
                        message = resources.getString(R.string.auto_tunnel_snackbar_location_off),
                        actionLabel = resources.getString(R.string.auto_tunnel_perm_action_location_settings),
                        onAction = { openLocationSettings(context) },
                    )
                }

                WifiLocationPermissionState.FOREGROUND_ONLY,
                WifiLocationPermissionState.GRANTED,
                -> {
                    if (addCurrentWifiJobHolder.get()?.isActive != true) {
                        refreshJobHolder.getAndSet(null)?.cancel()
                        val job =
                            scope.launch(start = CoroutineStart.LAZY) {
                                try {
                                    val ssid = withContext(ioDispatcher) { readCurrentWifiSsid(context) }
                                    fallbackWifiSsid = ssid
                                    when {
                                        ssid == null -> {
                                            showMessage(resources.getString(R.string.auto_tunnel_snackbar_no_wifi))
                                        }

                                        !settings.wifiSsidNetworkMappings[ssid].isNullOrBlank() -> {
                                            vm.addTrustedWifiSsid(ssid)
                                            showMessage(resources.getString(R.string.auto_tunnel_snackbar_added, ssid))
                                        }

                                        isTrustedWifiSsid(ssid, settings.trustedWifiSsids, settings.autoTunnelUseWildcards) ||
                                            ssid in settings.trustedWifiSsids -> {
                                            showMessage(resources.getString(R.string.auto_tunnel_snackbar_already_trusted, ssid))
                                        }

                                        else -> {
                                            vm.addTrustedWifiSsid(ssid)
                                            showMessage(resources.getString(R.string.auto_tunnel_snackbar_added, ssid))
                                        }
                                    }
                                } finally {
                                    addCurrentWifiJobHolder.compareAndSet(coroutineContext[Job], null)
                                }
                            }
                        addCurrentWifiJobHolder.set(job)
                        job.start()
                    }
                }
            }
        },
        onAddManualSsid = { raw ->
            val normalized = normalizeWifiSsid(raw)
            if (normalized != null) {
                vm.addTrustedWifiSsid(normalized)
                showMessage(resources.getString(R.string.auto_tunnel_snackbar_added, normalized))
            }
        },
        onRemoveSsid = { ssid -> vm.removeTrustedWifiSsid(ssid) },
        onMapCurrentWifi = {
            if (savedNetworks.isEmpty()) {
                showMessage(resources.getString(R.string.auto_tunnel_snackbar_no_saved_networks))
            } else {
                val latestPermission = readPermissionState(context)
                permissionState = latestPermission
                when (latestPermission) {
                    WifiLocationPermissionState.DENIED -> {
                        refreshJobHolder.getAndSet(null)?.cancel()
                        mapCurrentWifiJobHolder.getAndSet(null)?.cancel()
                        fallbackWifiSsid = null
                        showMessage(resources.getString(R.string.auto_tunnel_snackbar_need_location))
                        requestLocationPermission()
                    }

                    WifiLocationPermissionState.LOCATION_SERVICES_OFF -> {
                        refreshJobHolder.getAndSet(null)?.cancel()
                        mapCurrentWifiJobHolder.getAndSet(null)?.cancel()
                        fallbackWifiSsid = null
                        showActionSnackbar(
                            message = resources.getString(R.string.auto_tunnel_snackbar_location_off),
                            actionLabel = resources.getString(R.string.auto_tunnel_perm_action_location_settings),
                            onAction = { openLocationSettings(context) },
                        )
                    }

                    WifiLocationPermissionState.FOREGROUND_ONLY,
                    WifiLocationPermissionState.GRANTED,
                    -> {
                        if (mapCurrentWifiJobHolder.get()?.isActive != true) {
                            refreshJobHolder.getAndSet(null)?.cancel()
                            val job =
                                scope.launch(start = CoroutineStart.LAZY) {
                                    try {
                                        val ssid = withContext(ioDispatcher) { readCurrentWifiSsid(context) }
                                        fallbackWifiSsid = ssid
                                        if (ssid == null) {
                                            showMessage(resources.getString(R.string.auto_tunnel_snackbar_no_wifi))
                                        } else {
                                            pendingMapCurrentWifiSsid = ssid
                                        }
                                    } finally {
                                        mapCurrentWifiJobHolder.compareAndSet(coroutineContext[Job], null)
                                    }
                                }
                            mapCurrentWifiJobHolder.set(job)
                            job.start()
                        }
                    }
                }
            }
        },
        onSaveWifiMapping = { rawSsid, networkId ->
            val normalized = normalizeWifiSsid(rawSsid)
            if (normalized != null) {
                val wasTrusted = normalized in settings.trustedWifiSsids
                val targetName =
                    savedNetworks.firstOrNull { it.id == networkId }?.config?.networkName ?: networkId
                vm.setWifiSsidNetworkMapping(normalized, networkId)
                val msgRes =
                    if (wasTrusted) {
                        R.string.auto_tunnel_snackbar_mapping_saved_moved
                    } else {
                        R.string.auto_tunnel_snackbar_mapping_saved
                    }
                showMessage(resources.getString(msgRes, normalized, targetName))
            }
        },
        onRemoveWifiMapping = { ssid -> vm.removeWifiSsidNetworkMapping(ssid) },
        onToggleUseWildcards = { vm.setAutoTunnelUseWildcards(it) },
        onToggleUntrustedWifi = { vm.setAutoTunnelOnUntrustedWifi(it) },
        onSelectUntrustedWifiNetwork = { vm.setAutoTunnelUntrustedWifiNetworkId(it) },
        onToggleMobileData = { vm.setAutoTunnelOnMobileData(it) },
        onSelectMobileDataNetwork = { vm.setAutoTunnelMobileDataNetworkId(it) },
        onToggleEthernet = { vm.setAutoTunnelOnEthernet(it) },
        onSelectEthernetNetwork = { vm.setAutoTunnelEthernetNetworkId(it) },
        onSelectWifiStopDelay = { seconds -> vm.setAutoTunnelWifiStopDelaySec(seconds) },
        onToggleStopOnNoInternet = { vm.setAutoTunnelStopOnNoInternet(it) },
        onTogglePauseOnCaptivePortal = { vm.setAutoTunnelPauseOnCaptivePortal(it) },
        onAddQuickSettingsTile = {
            requestAddQuickSettingsTile(
                context = context,
                tileServiceClass = AutoTunnelTileService::class.java,
                labelRes = R.string.auto_tunnel_tile_label,
                onMarkTileAdded = { vm.setAutoTunnelTileAdded(true) },
                onShowMessage = { messageRes -> showMessage(resources.getString(messageRes)) },
                legacyMessageRes = R.string.auto_tunnel_add_tile_legacy_hint,
            )
        },
        onBack = onBack,
    )
}

private enum class TransportTargetPickerKind {
    UNTRUSTED_WIFI,
    MOBILE_DATA,
    ETHERNET,
}

private data class WifiMappingDialogState(
    val initialSsid: String = "",
    val initialNetworkId: String? = null,
    val isEditing: Boolean = false,
)

@Composable
internal fun AutoTunnelSettingsContent(
    settings: AppSettings,
    permissionState: WifiLocationPermissionState,
    currentWifiSsid: String?,
    savedNetworks: List<SavedNetwork> = emptyList(),
    networkState: AutoTunnelNetworkState =
        AutoTunnelNetworkState(
            transport = if (currentWifiSsid != null) NetworkTransport.WIFI else NetworkTransport.NONE,
            wifiSsid = currentWifiSsid,
            hasInternet = currentWifiSsid != null,
            hasValidatedInternet = currentWifiSsid != null,
            locationPermissionGranted = permissionState.isReady,
        ),
    hasTargetNetwork: Boolean = hasEffectiveAutoTunnelTarget(settings, savedNetworks),
    pendingMapSsid: String? = null,
    onConsumePendingMapSsid: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onToggleEnabled: (Boolean) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit = {},
    onCopySsid: (String) -> Unit = {},
    onTrustSsid: (String) -> Unit = {},
    onAddCurrentWifi: () -> Unit,
    onAddManualSsid: (String) -> Unit,
    onRemoveSsid: (String) -> Unit,
    onMapCurrentWifi: () -> Unit = {},
    onSaveWifiMapping: (ssid: String, networkId: String) -> Unit = { _, _ -> },
    onRemoveWifiMapping: (String) -> Unit = {},
    onToggleUseWildcards: (Boolean) -> Unit = {},
    onToggleUntrustedWifi: (Boolean) -> Unit,
    onSelectUntrustedWifiNetwork: (String?) -> Unit = {},
    onToggleMobileData: (Boolean) -> Unit,
    onSelectMobileDataNetwork: (String?) -> Unit = {},
    onToggleEthernet: (Boolean) -> Unit,
    onSelectEthernetNetwork: (String?) -> Unit = {},
    onSelectWifiStopDelay: (Int) -> Unit,
    onToggleStopOnNoInternet: (Boolean) -> Unit,
    onTogglePauseOnCaptivePortal: (Boolean) -> Unit,
    onAddQuickSettingsTile: () -> Unit,
    onBack: () -> Unit,
) {
    val haptics = rememberHaptics()
    var showAddManualDialog by remember { mutableStateOf(false) }
    var showStopDelayDialog by remember { mutableStateOf(false) }
    var mappingDialogState by remember { mutableStateOf<WifiMappingDialogState?>(null) }
    var pendingTrustMappedSsid by remember { mutableStateOf<String?>(null) }
    var activeTransportPicker by remember { mutableStateOf<TransportTargetPickerKind?>(null) }

    LaunchedEffect(pendingMapSsid) {
        if (pendingMapSsid != null) {
            mappingDialogState =
                WifiMappingDialogState(
                    initialSsid = pendingMapSsid,
                    initialNetworkId = settings.wifiSsidNetworkMappings[pendingMapSsid] ?: savedNetworks.firstOrNull()?.id,
                    isEditing = pendingMapSsid in settings.wifiSsidNetworkMappings,
                )
            onConsumePendingMapSsid()
        }
    }

    val networksById =
        remember(savedNetworks) {
            savedNetworks.associateBy { it.id }
        }

    val sortedMappings =
        remember(settings.wifiSsidNetworkMappings, currentWifiSsid) {
            settings.wifiSsidNetworkMappings.entries.sortedWith(
                compareByDescending<Map.Entry<String, String>> { entry ->
                    currentWifiSsid != null && entry.key == currentWifiSsid
                }.thenBy { it.key.lowercase() },
            )
        }

    val activeTrustedWifiSsid =
        remember(
            currentWifiSsid,
            settings.trustedWifiSsids,
            settings.wifiSsidNetworkMappings,
            settings.autoTunnelUseWildcards,
        ) {
            currentWifiSsid?.takeIf { ssid ->
                settings.wifiSsidNetworkMappings[ssid].isNullOrBlank() &&
                    isTrustedWifiSsid(
                        ssid = ssid,
                        rules = settings.trustedWifiSsids,
                        useWildcards = settings.autoTunnelUseWildcards,
                    )
            }
        }

    val (matchedRules, sortedSsids) =
        remember(settings.trustedWifiSsids, activeTrustedWifiSsid, settings.autoTunnelUseWildcards) {
            val matched =
                if (activeTrustedWifiSsid == null) {
                    emptySet()
                } else {
                    settings.trustedWifiSsids.filterTo(HashSet()) { rule ->
                        matchesTrustedWifiRule(activeTrustedWifiSsid, rule, settings.autoTunnelUseWildcards)
                    }
                }
            val sorted =
                settings.trustedWifiSsids.sortedWith(
                    compareByDescending<String> { rule -> rule in matched }
                        .thenBy { it.lowercase() },
                )
            matched to sorted
        }

    val readiness =
        resolveAutoTunnelReadiness(
            settings = settings,
            hasTargetNetwork = hasTargetNetwork,
            permissionState = permissionState,
        )
    val masterSubtitle =
        when (readiness) {
            AutoTunnelReadiness.OFF -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_off)
            }

            AutoTunnelReadiness.NO_ENABLED_NETWORK -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_no_network)
            }

            AutoTunnelReadiness.NO_TRIGGERS_ENABLED -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_no_triggers)
            }

            AutoTunnelReadiness.WATCHING -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_watching)
            }

            AutoTunnelReadiness.LOCATION_SERVICES_OFF -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_location_off)
            }

            AutoTunnelReadiness.FOREGROUND_ONLY -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_foreground_only)
            }

            AutoTunnelReadiness.DENIED -> {
                stringResource(R.string.auto_tunnel_enable_subtitle_transport_only)
            }
        }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BackTopBar(
                title = stringResource(R.string.settings_auto_tunnel),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))

            // 0. Live Network Status Card
            AutoTunnelNetworkStatusCard(
                networkState = networkState,
                permissionState = permissionState,
                trustedWifiSsids = settings.trustedWifiSsids,
                wifiSsidNetworkMappings = settings.wifiSsidNetworkMappings,
                savedNetworks = savedNetworks,
                useWildcards = settings.autoTunnelUseWildcards,
                onTrustSsid = { ssid ->
                    val normalized = normalizeWifiSsid(ssid)
                    if (normalized != null && !settings.wifiSsidNetworkMappings[normalized].isNullOrBlank()) {
                        pendingTrustMappedSsid = normalized
                    } else {
                        onTrustSsid(ssid)
                    }
                },
                onCopySsid = onCopySsid,
                onRequestLocationPermission = onRequestLocationPermission,
                onOpenLocationSettings = onOpenLocationSettings,
            )

            Spacer(Modifier.height(12.dp))

            // 1. Master Switch Card
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = settings.autoTunnelEnabled,
                                role = Role.Switch,
                                onValueChange = { next ->
                                    haptics.toggle(next)
                                    onToggleEnabled(next)
                                },
                            ).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (settings.autoTunnelEnabled) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = AppIcons.Bolt,
                            contentDescription = null,
                            tint =
                                if (settings.autoTunnelEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_enable_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = masterSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.autoTunnelEnabled,
                        onCheckedChange = null,
                        colors = appSwitchColors(),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 2. Wi-Fi Name Access / Location Permission Status Card
            LocationPermissionCard(
                permissionState = permissionState,
                onRequestPermission = onRequestLocationPermission,
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings,
            )

            Spacer(Modifier.height(20.dp))

            // 3. Trusted Wi-Fi Networks
            SettingsSectionLabel(stringResource(R.string.auto_tunnel_section_trusted_wifi))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_wildcards_title),
                    subtitle = stringResource(R.string.auto_tunnel_wildcards_subtitle),
                    checked = settings.autoTunnelUseWildcards,
                    modifier = Modifier.testTag("auto_tunnel_wildcards_switch"),
                    onCheckedChange = onToggleUseWildcards,
                )
                if (settings.autoTunnelUseWildcards) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_wildcards_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                                .testTag("auto_tunnel_wildcards_hint"),
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                if (sortedSsids.isEmpty()) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_wifi_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                } else {
                    sortedSsids.forEachIndexed { index, ssid ->
                        val isExclusion = isExclusionWifiRule(ssid, settings.autoTunnelUseWildcards)
                        val isConnectedNow = ssid in matchedRules
                        val matchedCurrentSsid =
                            if (isConnectedNow && ssid != activeTrustedWifiSsid) {
                                activeTrustedWifiSsid
                            } else {
                                null
                            }
                        TrustedWifiRow(
                            ssid = ssid,
                            isConnectedNow = isConnectedNow,
                            matchedCurrentSsid = matchedCurrentSsid,
                            isExclusion = isExclusion,
                            onRemove = { onRemoveSsid(ssid) },
                        )
                        if (index < sortedSsids.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 56.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = onAddCurrentWifi,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        colors =
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_action_add_current_wifi),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    TextButton(
                        onClick = { showAddManualDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_action_add_manual),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // 4. Wi-Fi Network Mappings
            SettingsSectionLabel(stringResource(R.string.auto_tunnel_section_wifi_mappings))
            GroupedSection(
                modifier = Modifier.testTag("auto_tunnel_wifi_mappings_card"),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                if (sortedMappings.isEmpty()) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_wifi_mappings_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                } else {
                    sortedMappings.forEachIndexed { index, (ssid, networkId) ->
                        val targetName = networksById[networkId]?.config?.networkName
                        val isConnectedNow = currentWifiSsid != null && ssid == currentWifiSsid
                        WifiMappingRow(
                            ssid = ssid,
                            targetNetworkName = targetName,
                            isConnectedNow = isConnectedNow,
                            onEdit = {
                                mappingDialogState =
                                    WifiMappingDialogState(
                                        initialSsid = ssid,
                                        initialNetworkId = networkId,
                                        isEditing = true,
                                    )
                            },
                            onRemove = { onRemoveWifiMapping(ssid) },
                        )
                        if (index < sortedMappings.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = onMapCurrentWifi,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        colors =
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        modifier = Modifier.testTag("auto_tunnel_map_current_wifi_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_action_map_current_wifi),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    TextButton(
                        onClick = {
                            mappingDialogState =
                                WifiMappingDialogState(
                                    initialSsid = "",
                                    initialNetworkId = savedNetworks.firstOrNull()?.id,
                                    isEditing = false,
                                )
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("auto_tunnel_add_mapping_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_action_add_mapping),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // 5. Network Triggers
            SettingsSectionLabel(stringResource(R.string.auto_tunnel_section_triggers))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_trigger_untrusted_wifi_title),
                    subtitle = stringResource(R.string.auto_tunnel_trigger_untrusted_wifi_subtitle),
                    checked = settings.autoTunnelOnUntrustedWifi,
                    onCheckedChange = onToggleUntrustedWifi,
                )
                if (settings.autoTunnelOnUntrustedWifi) {
                    TransportTargetRow(
                        targetLabel = resolveTargetDisplayLabel(settings.autoTunnelUntrustedWifiNetworkId, networksById),
                        testTag = "auto_tunnel_target_untrusted_wifi",
                        onClick = { activeTransportPicker = TransportTargetPickerKind.UNTRUSTED_WIFI },
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_trigger_mobile_data_title),
                    subtitle = stringResource(R.string.auto_tunnel_trigger_mobile_data_subtitle),
                    checked = settings.autoTunnelOnMobileData,
                    onCheckedChange = onToggleMobileData,
                )
                if (settings.autoTunnelOnMobileData) {
                    TransportTargetRow(
                        targetLabel = resolveTargetDisplayLabel(settings.autoTunnelMobileDataNetworkId, networksById),
                        testTag = "auto_tunnel_target_mobile_data",
                        onClick = { activeTransportPicker = TransportTargetPickerKind.MOBILE_DATA },
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_trigger_ethernet_title),
                    subtitle = stringResource(R.string.auto_tunnel_trigger_ethernet_subtitle),
                    checked = settings.autoTunnelOnEthernet,
                    onCheckedChange = onToggleEthernet,
                )
                if (settings.autoTunnelOnEthernet) {
                    TransportTargetRow(
                        targetLabel = resolveTargetDisplayLabel(settings.autoTunnelEthernetNetworkId, networksById),
                        testTag = "auto_tunnel_target_ethernet",
                        onClick = { activeTransportPicker = TransportTargetPickerKind.ETHERNET },
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // 5. Stability & Shortcuts
            SettingsSectionLabel(stringResource(R.string.auto_tunnel_section_stability))
            GroupedSection(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentPadding = PaddingValues(0.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = { showStopDelayDialog = true })
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_stop_delay_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_stop_delay_value, settings.autoTunnelWifiStopDelaySec),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_stop_no_internet_title),
                    subtitle = stringResource(R.string.auto_tunnel_stop_no_internet_subtitle),
                    checked = settings.autoTunnelStopOnNoInternet,
                    onCheckedChange = onToggleStopOnNoInternet,
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                SwitchRow(
                    title = stringResource(R.string.auto_tunnel_pause_captive_title),
                    subtitle = stringResource(R.string.auto_tunnel_pause_captive_subtitle),
                    checked = settings.autoTunnelPauseOnCaptivePortal,
                    onCheckedChange = onTogglePauseOnCaptivePortal,
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onAddQuickSettingsTile)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_add_tile_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.auto_tunnel_add_tile_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (showAddManualDialog) {
        val invalidError = stringResource(R.string.auto_tunnel_add_manual_invalid)
        val invalidExclusionError = stringResource(R.string.auto_tunnel_add_manual_invalid_exclusion)
        val duplicateError = stringResource(R.string.auto_tunnel_add_manual_duplicate)
        AddTrustedWifiDialog(
            useWildcards = settings.autoTunnelUseWildcards,
            validator = { raw ->
                val normalized = normalizeWifiSsid(raw)
                when {
                    normalized == null -> invalidError
                    settings.autoTunnelUseWildcards && normalized == "!" -> invalidExclusionError
                    normalized in settings.trustedWifiSsids -> duplicateError
                    else -> null
                }
            },
            onConfirm = { raw -> onAddManualSsid(raw) },
            onDismiss = { showAddManualDialog = false },
        )
    }

    if (showStopDelayDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.auto_tunnel_stop_delay_title),
            options = STOP_DELAY_OPTIONS,
            selected = settings.autoTunnelWifiStopDelaySec.toString(),
            onSelect = { raw ->
                raw.toIntOrNull()?.let(onSelectWifiStopDelay)
                showStopDelayDialog = false
            },
            onDismiss = { showStopDelayDialog = false },
            showCancelButton = true,
        )
    }

    mappingDialogState?.let { dialogState ->
        WifiMappingDialog(
            initialSsid = dialogState.initialSsid,
            initialNetworkId = dialogState.initialNetworkId,
            isEditing = dialogState.isEditing,
            savedNetworks = savedNetworks,
            trustedWifiSsids = settings.trustedWifiSsids,
            useWildcards = settings.autoTunnelUseWildcards,
            onConfirm = { ssid, networkId ->
                onSaveWifiMapping(ssid, networkId)
                mappingDialogState = null
            },
            onDismiss = { mappingDialogState = null },
        )
    }

    pendingTrustMappedSsid?.let { ssid ->
        val mappedNetworkId = settings.wifiSsidNetworkMappings[ssid]?.trim()?.takeIf { it.isNotEmpty() }
        val targetNetworkName = mappedNetworkId?.let { networksById[it]?.config?.networkName }
        TrustMappedWifiConfirmDialog(
            ssid = ssid,
            targetNetworkName = targetNetworkName,
            onConfirm = {
                pendingTrustMappedSsid = null
                onTrustSsid(ssid)
            },
            onDismiss = { pendingTrustMappedSsid = null },
        )
    }

    activeTransportPicker?.let { kind ->
        val (transportLabelRes, currentSelectedId, onSelectId) =
            when (kind) {
                TransportTargetPickerKind.UNTRUSTED_WIFI -> {
                    Triple(
                        R.string.auto_tunnel_trigger_untrusted_wifi_title,
                        settings.autoTunnelUntrustedWifiNetworkId,
                        onSelectUntrustedWifiNetwork,
                    )
                }

                TransportTargetPickerKind.MOBILE_DATA -> {
                    Triple(
                        R.string.auto_tunnel_trigger_mobile_data_title,
                        settings.autoTunnelMobileDataNetworkId,
                        onSelectMobileDataNetwork,
                    )
                }

                TransportTargetPickerKind.ETHERNET -> {
                    Triple(
                        R.string.auto_tunnel_trigger_ethernet_title,
                        settings.autoTunnelEthernetNetworkId,
                        onSelectEthernetNetwork,
                    )
                }
            }
        TransportTargetPickerDialog(
            title = stringResource(R.string.auto_tunnel_target_picker_title, stringResource(transportLabelRes)),
            savedNetworks = savedNetworks,
            selectedNetworkId = currentSelectedId,
            onSelect = { networkId ->
                onSelectId(networkId)
                activeTransportPicker = null
            },
            onDismiss = { activeTransportPicker = null },
        )
    }
}

@Composable
private fun resolveTargetDisplayLabel(
    targetNetworkId: String?,
    networksById: Map<String, SavedNetwork>,
): String {
    if (targetNetworkId.isNullOrBlank()) {
        return stringResource(R.string.auto_tunnel_target_all_enabled)
    }
    return networksById[targetNetworkId]?.config?.networkName
        ?: stringResource(R.string.auto_tunnel_target_missing_fallback)
}

@Composable
private fun WifiMappingRow(
    ssid: String,
    targetNetworkName: String?,
    isConnectedNow: Boolean,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val subtitleText =
        when {
            targetNetworkName == null -> {
                stringResource(R.string.auto_tunnel_wifi_mapping_network_missing)
            }

            isConnectedNow -> {
                stringResource(R.string.auto_tunnel_wifi_mapping_connected_routes_to, targetNetworkName)
            }

            else -> {
                stringResource(R.string.auto_tunnel_wifi_mapping_routes_to, targetNetworkName)
            }
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = AppIcons.Wifi,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = ssid,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(R.string.auto_tunnel_wifi_mapping_edit_cd, ssid),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = AppIcons.DeleteOutline,
                contentDescription = stringResource(R.string.auto_tunnel_wifi_mapping_remove_cd, ssid),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun TransportTargetRow(
    targetLabel: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTag)
                .clickable(onClick = onClick)
                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.auto_tunnel_trigger_default_target_label, targetLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun WifiMappingDialog(
    initialSsid: String,
    initialNetworkId: String?,
    isEditing: Boolean,
    savedNetworks: List<SavedNetwork>,
    trustedWifiSsids: Set<String>,
    useWildcards: Boolean = false,
    onConfirm: (ssid: String, networkId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var ssidInput by remember(initialSsid) { mutableStateOf(initialSsid) }
    var selectedNetworkId by remember(initialNetworkId, savedNetworks) {
        mutableStateOf(
            initialNetworkId?.takeIf { id -> savedNetworks.any { it.id == id } }
                ?: savedNetworks.firstOrNull()?.id,
        )
    }
    var ssidError by remember { mutableStateOf<String?>(null) }
    val invalidError = stringResource(R.string.auto_tunnel_add_manual_invalid)
    val normalizedSsid = normalizeWifiSsid(ssidInput)
    val hasTrustedConflict = normalizedSsid != null && normalizedSsid in trustedWifiSsids
    val matchingWildcardTrustedRule =
        remember(normalizedSsid, hasTrustedConflict, trustedWifiSsids, useWildcards) {
            if (normalizedSsid != null && !hasTrustedConflict && useWildcards) {
                matchingTrustedWifiRule(normalizedSsid, trustedWifiSsids, useWildcards = true)
            } else {
                null
            }
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text =
                        stringResource(
                            if (isEditing) {
                                R.string.auto_tunnel_mapping_dialog_edit_title
                            } else {
                                R.string.auto_tunnel_mapping_dialog_add_title
                            },
                        ),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = ssidInput,
                    onValueChange = { next ->
                        ssidInput = next
                        if (ssidError != null) {
                            ssidError = if (normalizeWifiSsid(next) == null) invalidError else null
                        }
                    },
                    enabled = !isEditing,
                    label = { Text(stringResource(R.string.auto_tunnel_add_manual_label)) },
                    placeholder = { Text(stringResource(R.string.auto_tunnel_add_manual_placeholder)) },
                    singleLine = true,
                    isError = ssidError != null,
                    supportingText =
                        when {
                            ssidError != null -> {
                                { Text(ssidError.orEmpty()) }
                            }

                            hasTrustedConflict -> {
                                {
                                    Text(
                                        text = stringResource(R.string.auto_tunnel_mapping_dialog_trusted_conflict),
                                        color = LocalStatusColors.current.warning,
                                    )
                                }
                            }

                            matchingWildcardTrustedRule != null -> {
                                {
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.auto_tunnel_mapping_dialog_wildcard_override,
                                                matchingWildcardTrustedRule,
                                            ),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            else -> {
                                null
                            }
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.auto_tunnel_mapping_dialog_target_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (savedNetworks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_mapping_dialog_no_networks),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        savedNetworks.forEach { network ->
                            val selected = network.id == selectedNetworkId
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .selectable(
                                            selected = selected,
                                            onClick = { selectedNetworkId = network.id },
                                            role = Role.RadioButton,
                                        ).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = selected, onClick = null)
                                Text(
                                    text = network.config.networkName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    TextButton(
                        enabled = savedNetworks.isNotEmpty() && selectedNetworkId != null,
                        onClick = {
                            val validSsid = normalizeWifiSsid(ssidInput)
                            val targetId = selectedNetworkId
                            if (validSsid == null) {
                                ssidError = invalidError
                            } else if (targetId != null) {
                                onConfirm(validSsid, targetId)
                            }
                        },
                    ) {
                        Text(stringResource(R.string.common_ok))
                    }
                }
            }
        }
    }
}

@Composable
private fun TransportTargetPickerDialog(
    title: String,
    savedNetworks: List<SavedNetwork>,
    selectedNetworkId: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val allSelected = selectedNetworkId.isNullOrBlank()
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .selectable(
                                    selected = allSelected,
                                    onClick = { onSelect(null) },
                                    role = Role.RadioButton,
                                ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = allSelected, onClick = null)
                        Text(
                            text = stringResource(R.string.auto_tunnel_target_all_enabled),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    savedNetworks.forEach { network ->
                        val selected = network.id == selectedNetworkId
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected = selected,
                                        onClick = { onSelect(network.id) },
                                        role = Role.RadioButton,
                                    ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(
                                text = network.config.networkName,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustMappedWifiConfirmDialog(
    ssid: String,
    targetNetworkName: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.auto_tunnel_trust_mapped_dialog_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        if (targetNetworkName != null) {
                            stringResource(R.string.auto_tunnel_trust_mapped_dialog_message, ssid, targetNetworkName)
                        } else {
                            stringResource(R.string.auto_tunnel_trust_mapped_dialog_message_missing, ssid)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    TextButton(onClick = onConfirm) {
                        Text(stringResource(R.string.auto_tunnel_trust_mapped_dialog_confirm))
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoTunnelNetworkStatusCard(
    networkState: AutoTunnelNetworkState,
    permissionState: WifiLocationPermissionState,
    trustedWifiSsids: Set<String>,
    wifiSsidNetworkMappings: Map<String, String> = emptyMap(),
    savedNetworks: List<SavedNetwork> = emptyList(),
    useWildcards: Boolean = false,
    onTrustSsid: (String) -> Unit,
    onCopySsid: (String) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val isWifi = networkState.transport == NetworkTransport.WIFI
    val displaySsid = networkState.normalizedSsid
    val mappedNetworkId =
        remember(isWifi, displaySsid, wifiSsidNetworkMappings) {
            if (isWifi && displaySsid != null) {
                wifiSsidNetworkMappings[displaySsid]?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }
    val isMapped = mappedNetworkId != null
    val mappedNetworkName =
        remember(mappedNetworkId, savedNetworks) {
            mappedNetworkId?.let { id -> savedNetworks.firstOrNull { it.id == id }?.config?.networkName }
        }
    val isTrusted =
        remember(isWifi, displaySsid, isMapped, trustedWifiSsids, useWildcards) {
            isWifi && displaySsid != null && !isMapped && isTrustedWifiSsid(displaySsid, trustedWifiSsids, useWildcards)
        }
    val needsSetup = isWifi && !permissionState.isReady

    val transportIcon =
        when (networkState.transport) {
            NetworkTransport.WIFI -> AppIcons.Wifi
            NetworkTransport.CELLULAR -> AppIcons.SignalCellularAlt
            NetworkTransport.ETHERNET -> AppIcons.SettingsEthernet
            NetworkTransport.OTHER -> AppIcons.Language
            NetworkTransport.NONE -> AppIcons.CloudOff
        }
    val transportLabel =
        when (networkState.transport) {
            NetworkTransport.WIFI -> stringResource(R.string.auto_tunnel_status_transport_wifi)
            NetworkTransport.CELLULAR -> stringResource(R.string.auto_tunnel_status_transport_mobile)
            NetworkTransport.ETHERNET -> stringResource(R.string.auto_tunnel_status_transport_ethernet)
            NetworkTransport.OTHER -> stringResource(R.string.auto_tunnel_status_transport_other)
            NetworkTransport.NONE -> stringResource(R.string.auto_tunnel_status_transport_offline)
        }
    val headerEyebrow =
        if (isWifi) {
            transportLabel
        } else {
            stringResource(R.string.auto_tunnel_status_current_network)
        }
    val primaryTitle =
        if (isWifi) {
            displaySsid ?: stringResource(R.string.auto_tunnel_status_ssid_unavailable)
        } else {
            transportLabel
        }

    val warningSubtitle: Pair<String, Boolean>? =
        when {
            networkState.isCaptivePortal -> {
                stringResource(R.string.auto_tunnel_status_captive_portal) to true
            }

            networkState.transport != NetworkTransport.NONE && !networkState.hasInternet -> {
                stringResource(R.string.auto_tunnel_status_no_internet) to true
            }

            networkState.transport != NetworkTransport.NONE && !networkState.hasValidatedInternet -> {
                stringResource(R.string.auto_tunnel_status_unvalidated) to true
            }

            isWifi && permissionState == WifiLocationPermissionState.DENIED -> {
                stringResource(R.string.auto_tunnel_status_ssid_need_permission) to false
            }

            isWifi && permissionState == WifiLocationPermissionState.LOCATION_SERVICES_OFF -> {
                stringResource(R.string.auto_tunnel_status_ssid_location_off) to false
            }

            isWifi && permissionState == WifiLocationPermissionState.FOREGROUND_ONLY -> {
                stringResource(R.string.auto_tunnel_status_ssid_fg_only) to false
            }

            isMapped -> {
                val mappedSubtitle =
                    if (mappedNetworkName != null) {
                        stringResource(R.string.auto_tunnel_status_mapped_target, mappedNetworkName)
                    } else {
                        stringResource(R.string.auto_tunnel_wifi_mapping_network_missing)
                    }
                mappedSubtitle to false
            }

            else -> {
                null
            }
        }

    val onSetupClick =
        if (permissionState == WifiLocationPermissionState.LOCATION_SERVICES_OFF) {
            onOpenLocationSettings
        } else {
            onRequestLocationPermission
        }
    val showActions = isWifi && (displaySsid != null || needsSetup)

    GroupedSection(
        modifier = Modifier.testTag("auto_tunnel_network_status_card"),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = transportIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = headerEyebrow,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = primaryTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (warningSubtitle != null) {
                        val (subtitleText, isWarning) = warningSubtitle
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (isWarning) {
                                    statusColors.warning
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                }
                if (isWifi && displaySsid != null) {
                    val (badgeContainerColor, badgeContentColor, badgeTextRes) =
                        when {
                            isMapped -> {
                                Triple(
                                    MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.onPrimaryContainer,
                                    R.string.auto_tunnel_status_badge_mapped,
                                )
                            }

                            isTrusted -> {
                                Triple(
                                    statusColors.successContainer,
                                    statusColors.onSuccessContainer,
                                    R.string.auto_tunnel_status_badge_trusted,
                                )
                            }

                            else -> {
                                Triple(
                                    statusColors.warningContainer,
                                    statusColors.onWarningContainer,
                                    R.string.auto_tunnel_status_badge_untrusted,
                                )
                            }
                        }
                    Surface(
                        shape = CircleShape,
                        color = badgeContainerColor,
                        tonalElevation = 0.dp,
                    ) {
                        Text(
                            text = stringResource(badgeTextRes),
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeContentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (showActions) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (displaySsid != null && !isTrusted) {
                        FilledTonalButton(
                            onClick = { onTrustSsid(displaySsid) },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            colors =
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                        ) {
                            Text(
                                text = stringResource(R.string.auto_tunnel_status_action_add_trusted),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    if (displaySsid != null) {
                        TextButton(
                            onClick = { onCopySsid(displaySsid) },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                        ) {
                            Icon(
                                imageVector = AppIcons.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.auto_tunnel_status_action_copy_ssid),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    if (needsSetup) {
                        if (displaySsid == null) {
                            FilledTonalButton(
                                onClick = onSetupClick,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                colors =
                                    ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                            ) {
                                Text(
                                    text = stringResource(R.string.auto_tunnel_status_action_setup),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        } else {
                            TextButton(
                                onClick = onSetupClick,
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.auto_tunnel_status_action_setup),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationPermissionCard(
    permissionState: WifiLocationPermissionState,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
) {
    val isGranted = permissionState == WifiLocationPermissionState.GRANTED
    val containerColor =
        if (isGranted) {
            MaterialTheme.colorScheme.surfaceContainerLowest
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        }

    GroupedSection(
        containerColor = containerColor,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.LocationOn,
                        contentDescription = null,
                        tint =
                            if (isGranted) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.auto_tunnel_perm_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                when (permissionState) {
                                    WifiLocationPermissionState.GRANTED -> R.string.auto_tunnel_perm_granted_desc
                                    WifiLocationPermissionState.FOREGROUND_ONLY -> R.string.auto_tunnel_perm_fg_only_desc
                                    WifiLocationPermissionState.LOCATION_SERVICES_OFF -> R.string.auto_tunnel_perm_location_off_desc
                                    WifiLocationPermissionState.DENIED -> R.string.auto_tunnel_perm_denied_desc
                                },
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PermissionStatusPill(permissionState = permissionState)
            }

            if (!isGranted) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val primaryActionClick =
                        if (permissionState == WifiLocationPermissionState.LOCATION_SERVICES_OFF) {
                            onOpenLocationSettings
                        } else {
                            onRequestPermission
                        }
                    val primaryActionLabelRes =
                        when (permissionState) {
                            WifiLocationPermissionState.LOCATION_SERVICES_OFF -> R.string.auto_tunnel_perm_action_location_settings
                            WifiLocationPermissionState.FOREGROUND_ONLY -> R.string.auto_tunnel_perm_action_background
                            else -> R.string.auto_tunnel_perm_action_grant
                        }
                    FilledTonalButton(
                        onClick = primaryActionClick,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(primaryActionLabelRes),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    TextButton(
                        onClick = onOpenAppSettings,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.auto_tunnel_perm_action_settings),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusPill(permissionState: WifiLocationPermissionState) {
    val labelRes =
        when (permissionState) {
            WifiLocationPermissionState.GRANTED -> R.string.auto_tunnel_perm_granted_badge
            WifiLocationPermissionState.FOREGROUND_ONLY -> R.string.auto_tunnel_perm_fg_only_badge
            WifiLocationPermissionState.LOCATION_SERVICES_OFF -> R.string.auto_tunnel_perm_location_off_badge
            WifiLocationPermissionState.DENIED -> R.string.auto_tunnel_perm_denied_badge
        }
    val dotColor =
        when (permissionState) {
            WifiLocationPermissionState.GRANTED -> MaterialTheme.colorScheme.primary
            WifiLocationPermissionState.FOREGROUND_ONLY -> MaterialTheme.colorScheme.tertiary
            WifiLocationPermissionState.LOCATION_SERVICES_OFF -> MaterialTheme.colorScheme.error
            WifiLocationPermissionState.DENIED -> MaterialTheme.colorScheme.error
        }

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
            )
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun TrustedWifiRow(
    ssid: String,
    isConnectedNow: Boolean,
    matchedCurrentSsid: String? = null,
    isExclusion: Boolean = false,
    onRemove: () -> Unit,
) {
    val subtitleText =
        when {
            isExclusion -> {
                stringResource(R.string.auto_tunnel_wifi_excluded)
            }

            isConnectedNow && matchedCurrentSsid != null -> {
                stringResource(R.string.auto_tunnel_wifi_connected_now_matched, matchedCurrentSsid)
            }

            isConnectedNow -> {
                stringResource(R.string.auto_tunnel_wifi_connected_now)
            }

            else -> {
                stringResource(R.string.auto_tunnel_wifi_stays_off)
            }
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = if (isConnectedNow) AppIcons.WifiLock else AppIcons.Wifi,
            contentDescription = null,
            tint =
                if (isConnectedNow) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = ssid,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = AppIcons.DeleteOutline,
                contentDescription = stringResource(R.string.auto_tunnel_wifi_remove_cd, ssid),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun AddTrustedWifiDialog(
    useWildcards: Boolean = false,
    validator: (String) -> String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val wildcardHint = if (useWildcards) stringResource(R.string.auto_tunnel_add_manual_wildcard_hint) else null

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp)
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.auto_tunnel_add_manual_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { next ->
                        value = next
                        if (errorMessage != null) {
                            errorMessage = validator(next)
                        }
                    },
                    label = { Text(stringResource(R.string.auto_tunnel_add_manual_label)) },
                    placeholder = {
                        Text(
                            stringResource(
                                if (useWildcards) {
                                    R.string.auto_tunnel_add_manual_placeholder_wildcard
                                } else {
                                    R.string.auto_tunnel_add_manual_placeholder
                                },
                            ),
                        )
                    },
                    singleLine = true,
                    isError = errorMessage != null,
                    supportingText =
                        when {
                            errorMessage != null -> {
                                { Text(errorMessage.orEmpty()) }
                            }

                            wildcardHint != null -> {
                                { Text(wildcardHint) }
                            }

                            else -> {
                                null
                            }
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    TextButton(
                        onClick = {
                            val err = validator(value)
                            if (err != null) {
                                errorMessage = err
                            } else {
                                onConfirm(value)
                                onDismiss()
                            }
                        },
                    ) {
                        Text(stringResource(R.string.common_ok))
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private fun openAppDetailsSettings(context: Context): Boolean =
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

private fun openLocationSourceSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Ignore if Location settings activity cannot be resolved in restricted environments.
    }
}
