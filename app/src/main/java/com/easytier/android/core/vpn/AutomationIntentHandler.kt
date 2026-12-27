package com.easytier.android.core.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.easytier.android.R
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.ui.screens.status.applyExitNodeSelection
import kotlinx.coroutines.flow.first
import java.util.Locale

internal enum class AutomationAction {
    Connect,
    Disconnect,
    Toggle,
    UseExitNode,
    ;

    companion object {
        fun fromIntentAction(action: String?): AutomationAction? =
            when (action) {
                AutomationContract.ACTION_CONNECT -> Connect
                AutomationContract.ACTION_DISCONNECT -> Disconnect
                AutomationContract.ACTION_TOGGLE -> Toggle
                AutomationContract.ACTION_USE_EXIT_NODE -> UseExitNode
                else -> null
            }
    }
}

internal enum class AutomationOutcome {
    IgnoredUnknownAction,
    RejectedDisabled,
    RejectedInvalidNetwork,
    RejectedAmbiguousNetwork,
    RejectedInvalidExitNode,
    RejectedInvalidAllowLanAccess,
    RejectedManualRoutes,
    IgnoredNoEnabledNetworks,
    Connected,
    Disconnected,
    UpdatedExitNode,
    ClearedExitNode,
    RequestedVpnGrantActivity,
    PostedVpnGrantNotification,
}

/**
 * 外部自动化 Intent 共享处理器：
 * 1. 校验 action 与 `allowAutomationIntents` 设置（关闭时默认拒绝）；
 * 2. 严格校验可选 `network` extra（仅允许精确匹配已保存网络名，拒绝空白/超长/未知值）；
 * 3. 缺少系统 VPN 授权时：来自 Activity 跳板则转交内部 [VpnGrantTrampolineActivity]，
 *    来自广播接收器则发静默提示通知，点击后再申请授权。
 */
class AutomationIntentHandler internal constructor(
    private val readSettings: suspend () -> AppSettings,
    private val readSavedNetworks: suspend () -> List<SavedNetwork>,
    private val isServiceRunning: () -> Boolean,
    private val isNetworkRunning: (String) -> Boolean,
    private val needsVpnPermission: () -> Boolean,
    private val startServiceAndAwait: suspend (List<SavedNetwork>) -> Result<Unit>,
    private val stopServiceAndAwait: suspend () -> Unit,
    private val launchVpnGrantActivity: (targetNetworkName: String?) -> Unit,
    private val postVpnGrantNotification: (targetNetworkName: String?) -> Unit,
    private val saveNetwork: suspend (SavedNetwork) -> Unit = {},
    private val reloadNetwork: (SavedNetwork) -> Unit = {},
    private val setAllowLanAccess: suspend (Boolean) -> Unit = {},
    private val warnLog: (String) -> Unit = { msg -> Log.w(TAG, msg) },
) {
    constructor(
        context: Context,
        settingsRepository: SettingsRepository,
        networksRepository: NetworksRepository,
        vpnController: VpnController,
    ) : this(
        readSettings = { settingsRepository.settings.first() },
        readSavedNetworks = { networksRepository.networks.first() },
        isServiceRunning = { vpnController.serviceRunning.value },
        isNetworkRunning = { name ->
            vpnController.serviceRunning.value && vpnController.runningConfigsSnapshot().containsKey(name)
        },
        needsVpnPermission = { vpnController.needsPermission() != null },
        startServiceAndAwait = { targets -> vpnController.startServiceAndAwait(targets) },
        stopServiceAndAwait = { vpnController.stopServiceAndAwait() },
        launchVpnGrantActivity = { targetNetworkName ->
            runCatching {
                context.startActivity(
                    VpnGrantTrampolineActivity.createIntent(context, targetNetworkName),
                )
            }.onFailure { err ->
                Log.e(TAG, "Failed to launch VpnGrantTrampolineActivity from automation", err)
            }
        },
        postVpnGrantNotification = { targetNetworkName ->
            postConsentRequiredNotification(context, targetNetworkName)
        },
        saveNetwork = { updated -> networksRepository.save(updated) },
        reloadNetwork = { updated -> vpnController.startNetwork(updated) },
        setAllowLanAccess = { enabled -> settingsRepository.setAllowLanAccess(enabled) },
    )

    internal suspend fun handleIntent(
        intent: Intent?,
        fromActivity: Boolean,
    ): AutomationOutcome {
        val action = AutomationAction.fromIntentAction(intent?.action)
        if (action == null) {
            warnLog("Ignoring unsupported automation intent action")
            return AutomationOutcome.IgnoredUnknownAction
        }

        val settings = readSettings()
        if (!settings.allowAutomationIntents) {
            warnLog("Rejecting automation intent because external automation is disabled")
            return AutomationOutcome.RejectedDisabled
        }

        val savedNetworks = readSavedNetworks()
        val hasNetworkExtra = intent != null && intent.hasExtra(AutomationContract.EXTRA_NETWORK)
        val targetNetwork: SavedNetwork? =
            if (hasNetworkExtra) {
                val rawName = intent.getStringExtra(AutomationContract.EXTRA_NETWORK)
                val validated = validateTargetNetwork(rawName, savedNetworks)
                if (validated == null) {
                    warnLog("Rejecting automation intent due to invalid or unknown network extra")
                    return AutomationOutcome.RejectedInvalidNetwork
                }
                validated
            } else {
                null
            }

        if (action == AutomationAction.UseExitNode) {
            return handleUseExitNode(
                intent = requireNotNull(intent),
                targetNetwork = targetNetwork,
                savedNetworks = savedNetworks,
            )
        }

        val effectiveAction =
            when (action) {
                AutomationAction.Connect -> {
                    AutomationAction.Connect
                }

                AutomationAction.Disconnect -> {
                    AutomationAction.Disconnect
                }

                AutomationAction.Toggle -> {
                    val active =
                        if (targetNetwork != null) {
                            isNetworkRunning(targetNetwork.config.networkName)
                        } else {
                            isServiceRunning()
                        }
                    if (active) AutomationAction.Disconnect else AutomationAction.Connect
                }

                AutomationAction.UseExitNode -> {
                    error("UseExitNode should already be handled")
                }
            }

        return when (effectiveAction) {
            AutomationAction.Disconnect -> {
                stopServiceAndAwait()
                AutomationOutcome.Disconnected
            }

            AutomationAction.Connect -> {
                val targets =
                    if (targetNetwork != null) {
                        listOf(targetNetwork)
                    } else {
                        savedNetworks.filter { it.enabled }
                    }
                if (targets.isEmpty()) {
                    warnLog("Ignoring automation CONNECT because no enabled networks are configured")
                    return AutomationOutcome.IgnoredNoEnabledNetworks
                }
                if (settings.enableVpn && needsVpnPermission()) {
                    val targetName = targetNetwork?.config?.networkName
                    if (fromActivity) {
                        launchVpnGrantActivity(targetName)
                        AutomationOutcome.RequestedVpnGrantActivity
                    } else {
                        postVpnGrantNotification(targetName)
                        AutomationOutcome.PostedVpnGrantNotification
                    }
                } else {
                    startServiceAndAwait(targets).onFailure { err ->
                        warnLog("Automation CONNECT failed: ${err.message ?: "unknown error"}")
                    }
                    AutomationOutcome.Connected
                }
            }

            AutomationAction.Toggle, AutomationAction.UseExitNode -> {
                error("Action $effectiveAction should already be resolved")
            }
        }
    }

    private suspend fun handleUseExitNode(
        intent: Intent,
        targetNetwork: SavedNetwork?,
        savedNetworks: List<SavedNetwork>,
    ): AutomationOutcome {
        val resolvedNetwork =
            if (targetNetwork != null) {
                targetNetwork
            } else {
                val runningNetworks = savedNetworks.filter { isNetworkRunning(it.config.networkName) }
                when {
                    runningNetworks.size > 1 -> {
                        warnLog("Rejecting automation USE_EXIT_NODE because multiple networks are running")
                        return AutomationOutcome.RejectedAmbiguousNetwork
                    }

                    runningNetworks.size == 1 -> {
                        runningNetworks.single()
                    }

                    else -> {
                        val enabledNetworks = savedNetworks.filter { it.enabled }
                        when {
                            enabledNetworks.size > 1 -> {
                                warnLog("Rejecting automation USE_EXIT_NODE because multiple enabled networks exist")
                                return AutomationOutcome.RejectedAmbiguousNetwork
                            }

                            enabledNetworks.size == 1 -> {
                                enabledNetworks.single()
                            }

                            else -> {
                                warnLog("Ignoring automation USE_EXIT_NODE because no enabled networks are configured")
                                return AutomationOutcome.IgnoredNoEnabledNetworks
                            }
                        }
                    }
                }
            }

        val desiredExitNode: String? =
            if (intent.hasExtra(AutomationContract.EXTRA_EXIT_NODE)) {
                @Suppress("DEPRECATION")
                val rawExitNode = intent.extras?.get(AutomationContract.EXTRA_EXIT_NODE)
                when {
                    rawExitNode == null -> {
                        null
                    }

                    rawExitNode !is String -> {
                        warnLog("Rejecting automation USE_EXIT_NODE due to non-string exit_node extra")
                        return AutomationOutcome.RejectedInvalidExitNode
                    }

                    rawExitNode.any { it.isISOControl() } -> {
                        warnLog("Rejecting automation USE_EXIT_NODE due to control characters in exit_node extra")
                        return AutomationOutcome.RejectedInvalidExitNode
                    }

                    else -> {
                        val trimmed = rawExitNode.trim()
                        if (trimmed.isEmpty()) {
                            null
                        } else if (!TunRoutePlanner.isValidExitNodeIpv4(trimmed)) {
                            warnLog("Rejecting automation USE_EXIT_NODE due to invalid IPv4 exit_node extra")
                            return AutomationOutcome.RejectedInvalidExitNode
                        } else {
                            trimmed
                        }
                    }
                }
            } else {
                null
            }

        val allowLanAccessOverride: Boolean? =
            if (intent.hasExtra(AutomationContract.EXTRA_ALLOW_LAN_ACCESS)) {
                @Suppress("DEPRECATION")
                val rawAllowLan = intent.extras?.get(AutomationContract.EXTRA_ALLOW_LAN_ACCESS)
                val parsedAllowLan = parseBooleanExtra(rawAllowLan)
                if (parsedAllowLan == null) {
                    warnLog("Rejecting automation USE_EXIT_NODE due to invalid allow_lan_access extra")
                    return AutomationOutcome.RejectedInvalidAllowLanAccess
                }
                parsedAllowLan
            } else {
                null
            }

        if (resolvedNetwork.config.enableManualRoutes == true && !resolvedNetwork.config.routes.isNullOrEmpty()) {
            warnLog("Rejecting automation USE_EXIT_NODE because target network uses manual routes")
            return AutomationOutcome.RejectedManualRoutes
        }

        if (allowLanAccessOverride != null) {
            setAllowLanAccess(allowLanAccessOverride)
        }

        applyExitNodeSelection(
            networkName = resolvedNetwork.config.networkName,
            peerIp = desiredExitNode,
            loadSavedNetworks = { listOf(resolvedNetwork) },
            saveNetwork = saveNetwork,
            reloadNetwork = { updated ->
                if (isNetworkRunning(updated.config.networkName)) {
                    reloadNetwork(updated)
                }
                Result.success(Unit)
            },
        )

        return if (desiredExitNode != null) {
            AutomationOutcome.UpdatedExitNode
        } else {
            AutomationOutcome.ClearedExitNode
        }
    }

    companion object {
        private const val TAG = "AutomationIntentHandler"
        private const val CHANNEL_ALERT_ID = "easytier_vpn_alert"
        private const val CONSENT_NOTIFICATION_ID = 3
        private const val CONSENT_PENDING_INTENT_REQUEST_CODE = 1003

        /**
         * 解析布尔附加参数，兼容原生 Boolean 及去除首尾空白后的大小写无关 "true"/"false" 字符串，
         * 拒绝含 ISO 控制字符或其他类型的无效值。
         */
        internal fun parseBooleanExtra(raw: Any?): Boolean? =
            when (raw) {
                is Boolean -> {
                    raw
                }

                is String -> {
                    if (raw.any { it.isISOControl() }) {
                        null
                    } else {
                        when (raw.trim().lowercase(Locale.ROOT)) {
                            "true" -> true
                            "false" -> false
                            else -> null
                        }
                    }
                }

                else -> {
                    null
                }
            }

        /**
         * 严格按精确网络名匹配已保存网络，拒绝 null、空白、超长、含控制字符或未匹配名称。
         */
        internal fun validateTargetNetwork(
            rawName: String?,
            savedNetworks: List<SavedNetwork>,
        ): SavedNetwork? {
            if (rawName == null || rawName.isBlank()) return null
            if (rawName.length > AutomationContract.MAX_NETWORK_NAME_LENGTH) return null
            if (rawName.any { it.isISOControl() }) return null
            return savedNetworks.firstOrNull { it.config.networkName == rawName }
        }

        private fun postConsentRequiredNotification(
            context: Context,
            targetNetworkName: String?,
        ) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    manager.getNotificationChannel(CHANNEL_ALERT_ID) == null
                ) {
                    manager.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ALERT_ID,
                            context.getString(R.string.vpn_alert_channel_name),
                            NotificationManager.IMPORTANCE_DEFAULT,
                        ).apply {
                            description = context.getString(R.string.vpn_alert_channel_desc)
                        },
                    )
                }
                val grantIntent =
                    PendingIntent.getActivity(
                        context,
                        CONSENT_PENDING_INTENT_REQUEST_CODE,
                        VpnGrantTrampolineActivity.createIntent(context, targetNetworkName),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                manager.notify(
                    CONSENT_NOTIFICATION_ID,
                    NotificationCompat
                        .Builder(context, CHANNEL_ALERT_ID)
                        .setSmallIcon(R.drawable.ic_stat_vpn)
                        .setContentTitle(context.getString(R.string.automation_vpn_consent_title))
                        .setContentText(context.getString(R.string.automation_vpn_consent_text))
                        .setContentIntent(grantIntent)
                        .setAutoCancel(true)
                        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                        .build(),
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to post VPN consent notification for automation", err)
            }
        }
    }
}
