package com.easytier.android.ui.widget

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.vpn.ServiceLifecycleState
import com.easytier.android.core.vpn.VpnGrantTrampolineActivity
import com.easytier.android.data.model.SavedNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal interface WidgetActionDependencies {
    val isVpnControllerInitialized: Boolean
    val isServiceActive: Boolean

    suspend fun getSavedNetworks(): List<SavedNetwork>

    suspend fun getSavedNetwork(id: String): SavedNetwork?

    suspend fun saveNetwork(network: SavedNetwork)

    suspend fun isVpnEnabled(): Boolean

    suspend fun shouldBlockQuickControl(): Boolean

    fun checkStartPreconditions(networks: List<SavedNetwork>): String?

    fun needsVpnPermission(): Intent?

    fun startService(networks: List<SavedNetwork>): Result<Unit>

    fun stopService()

    fun startNetwork(network: SavedNetwork)

    fun stopNetwork(network: SavedNetwork)

    fun launchVpnPermissionTrampoline(targetNetworkName: String?)

    fun launchMainActivity()

    fun showToast(
        message: String,
        longDuration: Boolean,
    )

    fun getString(resId: Int): String
}

internal class AppWidgetActionDependencies(
    private val context: Context,
    private val app: EasyTierApp,
) : WidgetActionDependencies {
    private val mainHandler = Handler(Looper.getMainLooper())

    override val isVpnControllerInitialized: Boolean
        get() = app.isContainerInitialized && app.container.isVpnControllerInitialized

    override val isServiceActive: Boolean
        get() {
            if (!isVpnControllerInitialized) return false
            val controller = app.container.vpnController
            return controller.serviceRunning.value || controller.lifecycleState.value != ServiceLifecycleState.Stopped
        }

    override suspend fun getSavedNetworks(): List<SavedNetwork> =
        app.container.networksRepository.networks
            .first()

    override suspend fun getSavedNetwork(id: String): SavedNetwork? = app.container.networksRepository.get(id)

    override suspend fun saveNetwork(network: SavedNetwork) {
        app.container.networksRepository.save(network)
    }

    override suspend fun isVpnEnabled(): Boolean =
        app.container.settingsRepository.settings
            .first()
            .enableVpn

    override suspend fun shouldBlockQuickControl(): Boolean {
        val settings =
            app.container.settingsRepository.settings
                .first()
        return app.container.appLockManager.shouldBlockQuickControl(settings)
    }

    override fun checkStartPreconditions(networks: List<SavedNetwork>): String? =
        app.container.vpnController.checkStartPreconditions(networks)

    override fun needsVpnPermission(): Intent? = app.container.vpnController.needsPermission()

    override fun startService(networks: List<SavedNetwork>): Result<Unit> = app.container.vpnController.startService(networks)

    override fun stopService() {
        app.container.vpnController.stopService()
    }

    override fun startNetwork(network: SavedNetwork) {
        app.container.vpnController.startNetwork(network)
    }

    override fun stopNetwork(network: SavedNetwork) {
        app.container.vpnController.stopNetwork(network)
    }

    override fun launchVpnPermissionTrampoline(targetNetworkName: String?) {
        runCatching {
            val intent = VpnGrantTrampolineActivity.createIntent(context, targetNetworkName)
            context.startActivity(intent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to launch VpnGrantTrampolineActivity", err)
        }
    }

    override fun launchMainActivity() {
        runCatching {
            val intent =
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            context.startActivity(intent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to launch MainActivity", err)
        }
    }

    override fun showToast(
        message: String,
        longDuration: Boolean,
    ) {
        val duration = if (longDuration) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        mainHandler.post {
            Toast.makeText(context.applicationContext, message, duration).show()
        }
    }

    override fun getString(resId: Int): String = context.getString(resId)

    companion object {
        private const val TAG = "EasyTierWidgetActions"
    }
}

internal object WidgetActionHandler {
    suspend fun handleGlobalToggle(deps: WidgetActionDependencies): Boolean {
        if (deps.shouldBlockQuickControl()) {
            deps.showToast(deps.getString(R.string.security_quick_control_locked_toast), longDuration = false)
            deps.launchMainActivity()
            return false
        }
        if (deps.isServiceActive) {
            deps.stopService()
            return true
        }
        val enabled = deps.getSavedNetworks().filter { it.enabled }
        if (enabled.isEmpty()) {
            deps.showToast(deps.getString(R.string.tile_no_network), longDuration = false)
            deps.launchMainActivity()
            return false
        }
        val preconditionError = deps.checkStartPreconditions(enabled)
        if (preconditionError != null) {
            deps.showToast(preconditionError, longDuration = true)
            return false
        }
        if (deps.isVpnEnabled() && deps.needsVpnPermission() != null) {
            deps.launchVpnPermissionTrampoline(targetNetworkName = null)
            deps.showToast(deps.getString(R.string.tile_need_vpn_permission), longDuration = true)
            return false
        }
        val result = deps.startService(enabled)
        result.onFailure { err ->
            deps.showToast(
                err.message ?: deps.getString(R.string.editor_err_start_failed),
                longDuration = true,
            )
        }
        return result.isSuccess
    }

    suspend fun handleNetworkToggle(
        deps: WidgetActionDependencies,
        networkId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (deps.shouldBlockQuickControl()) {
            deps.showToast(deps.getString(R.string.security_quick_control_locked_toast), longDuration = false)
            deps.launchMainActivity()
            return false
        }
        val network = deps.getSavedNetwork(networkId) ?: return false
        val newEnabled = !network.enabled
        val updated = network.copy(enabled = newEnabled, updatedAt = nowMs)

        if (deps.isServiceActive) {
            if (newEnabled) {
                val preconditionError = deps.checkStartPreconditions(listOf(updated))
                if (preconditionError != null) {
                    deps.showToast(preconditionError, longDuration = true)
                    return false
                }
                deps.saveNetwork(updated)
                if (deps.isVpnEnabled() && deps.needsVpnPermission() != null) {
                    deps.launchVpnPermissionTrampoline(targetNetworkName = null)
                    deps.showToast(deps.getString(R.string.tile_need_vpn_permission), longDuration = true)
                } else {
                    deps.startNetwork(updated)
                }
            } else {
                deps.saveNetwork(updated)
                deps.stopNetwork(updated)
            }
        } else {
            deps.saveNetwork(updated)
        }
        return true
    }
}

/**
 * 内部全局开关回调：通过 Glance 非导出的 ActionCallbackBroadcastReceiver 调度，
 * 外部应用无法直接调用。
 */
internal class ToggleGlobalVpnAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val app = context.applicationContext as? EasyTierApp ?: return
        val updaterWasReady = EasyTierWidgetUpdater.isRunning && EasyTierWidgetUpdater.cachedSnapshot() != null
        val mutated = WidgetActionHandler.handleGlobalToggle(AppWidgetActionDependencies(context, app))
        EasyTierWidgetUpdater.ensureStarted(context, skipInitialEmission = !mutated || updaterWasReady)
    }
}

/**
 * 内部单网络切换回调：持久化 enabled 状态，并在服务活跃时立即启停对应网络实例。
 */
internal class ToggleNetworkAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val networkId = parameters[KEY_NETWORK_ID] ?: return
        val app = context.applicationContext as? EasyTierApp ?: return
        execute(
            deps = AppWidgetActionDependencies(context, app),
            networkId = networkId,
            isUpdaterReady = {
                EasyTierWidgetUpdater.isRunning && EasyTierWidgetUpdater.cachedSnapshot() != null
            },
            ensureUpdaterStarted = { skipInitialEmission ->
                EasyTierWidgetUpdater.ensureStarted(context, skipInitialEmission = skipInitialEmission)
            },
            redrawWidget = {
                EasyTierGlanceWidget().update(context, glanceId)
            },
        )
    }

    companion object {
        private const val TAG = "EasyTierWidgetActions"
        val KEY_NETWORK_ID = ActionParameters.Key<String>("network_id")

        internal suspend fun execute(
            deps: WidgetActionDependencies,
            networkId: String,
            isUpdaterReady: () -> Boolean,
            ensureUpdaterStarted: (skipInitialEmission: Boolean) -> Unit,
            redrawWidget: suspend () -> Unit,
        ): Boolean {
            val updaterWasReady = isUpdaterReady()
            val mutated = WidgetActionHandler.handleNetworkToggle(deps, networkId)
            if (!mutated) {
                runCatching { redrawWidget() }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        Log.w(TAG, "Failed to resync Glance widget after rejected network toggle", err)
                    }
            }
            ensureUpdaterStarted(!mutated || updaterWasReady)
            return mutated
        }
    }
}
