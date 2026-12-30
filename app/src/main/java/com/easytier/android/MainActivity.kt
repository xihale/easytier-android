package com.easytier.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.core.vpn.AutoTunnelTileService
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.ui.components.dpadFocusRing
import com.easytier.android.ui.components.rememberFirstStartNotificationRequester
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.nav.TopDestination
import com.easytier.android.ui.screens.editor.EDITOR_FOCUS_MAGIC_DNS
import com.easytier.android.ui.screens.editor.EDITOR_TAB_ADVANCED
import com.easytier.android.ui.screens.editor.NetworkEditorScreen
import com.easytier.android.ui.screens.networks.DirectImportReviewReason
import com.easytier.android.ui.screens.networks.NetworksScreen
import com.easytier.android.ui.screens.security.AppLockGateScreen
import com.easytier.android.ui.screens.settings.AutoTunnelSettingsScreen
import com.easytier.android.ui.screens.settings.AutomationSettingsScreen
import com.easytier.android.ui.screens.settings.ClashHelpScreen
import com.easytier.android.ui.screens.settings.DiagnosticLogsScreen
import com.easytier.android.ui.screens.settings.DnsSettingsScreen
import com.easytier.android.ui.screens.settings.SecuritySettingsScreen
import com.easytier.android.ui.screens.settings.SettingsScreen
import com.easytier.android.ui.screens.settings.SleepSettingsScreen
import com.easytier.android.ui.screens.settings.SplitTunnelSettingsScreen
import com.easytier.android.ui.screens.status.StatusScreen
import com.easytier.android.ui.screens.toml.BatchImportNetwork
import com.easytier.android.ui.screens.toml.TomlImportAction
import com.easytier.android.ui.screens.toml.TomlIoMode
import com.easytier.android.ui.screens.toml.TomlIoScreen
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.LocalGlobalSecureWindowEnabled
import com.easytier.android.util.SecureWindowController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private val exportDraftHolder: ExportDraftHolderViewModel by lazy {
        ViewModelProvider(this)[ExportDraftHolderViewModel::class.java]
    }
    private val globalSecureWindowToken = Any()
    private var externalImportValidationJob: Job? = null

    @VisibleForTesting
    internal var externalImportDispatcher: CoroutineDispatcher = Dispatchers.IO

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            handleTilePreferencesIntent(intent)
            handleExternalImportIntent(intent)
        }
        val container = (application as EasyTierApp).container
        // 初始设置快照（内存快照或轻量缓存）：避免主线程阻塞 DataStore I/O，首帧不闪主题与隐私窗口
        val initialSettings = container.settingsRepository.initialSettings()
        if (initialSettings.screenProtectionEnabled ||
            (initialSettings.appLockEnabled && container.appLockManager.isLocked.value)
        ) {
            SecureWindowController.acquire(window, globalSecureWindowToken)
        }
        setContent {
            val themeMode by remember(container) {
                container.settingsRepository.settings
                    .map { it.themeMode }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = initialSettings.themeMode)
            val screenProtectionEnabled by remember(container) {
                container.settingsRepository.settings
                    .map { it.screenProtectionEnabled }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = initialSettings.screenProtectionEnabled)
            val isLocked by container.appLockManager.isLocked.collectAsStateWithLifecycle()
            var hasUnlockedInComposition by remember { mutableStateOf(!isLocked) }
            LaunchedEffect(isLocked) {
                if (!isLocked) {
                    hasUnlockedInComposition = true
                }
            }
            val globalSecureWindowEnabled = screenProtectionEnabled || isLocked
            GlobalSecureWindowEffect(
                enabled = globalSecureWindowEnabled,
                token = globalSecureWindowToken,
            )
            val dark =
                when (themeMode) {
                    "light" -> false
                    "dark" -> true
                    else -> androidx.compose.foundation.isSystemInDarkTheme()
                }
            // onCreate 里的 enableEdgeToEdge 只按系统深浅色定图标色；
            // 应用内切主题时需按已解析的 dark 重设，否则浅色主题+系统深色会白图标叠浅底
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
            }
            CompositionLocalProvider(
                LocalGlobalSecureWindowEnabled provides globalSecureWindowEnabled,
            ) {
                EasyTierTheme(darkTheme = dark) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (!isLocked || hasUnlockedInComposition) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .alpha(if (isLocked) 0f else 1f)
                                        .semantics {
                                            if (isLocked) {
                                                hideFromAccessibility()
                                            }
                                        },
                            ) {
                                EasyTierAppNavHost(
                                    container = container,
                                    exportDraftHolder = exportDraftHolder,
                                    isLocked = isLocked,
                                )
                            }
                        }
                        if (isLocked) {
                            AppLockGateDialog(
                                onUnlockSuccess = { container.appLockManager.onUnlocked() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        SecureWindowController.release(window, globalSecureWindowToken)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTilePreferencesIntent(intent)
        handleExternalImportIntent(intent)
    }

    private fun handleTilePreferencesIntent(incomingIntent: Intent?) {
        val tileRoute = resolveTilePreferencesRoute(incomingIntent)
        if (tileRoute != null) {
            exportDraftHolder.enqueueTilePreferencesRoute(tileRoute)
            clearConsumedTilePreferencesIntent(incomingIntent)
            return
        }
        val internalRoute = resolveInternalRoute(incomingIntent)
        if (internalRoute != null) {
            exportDraftHolder.enqueueTilePreferencesRoute(internalRoute)
            clearConsumedInternalRouteIntent(incomingIntent)
            return
        }
        val widgetNetworkRoute = resolveWidgetNetworkRoute(incomingIntent) ?: return
        exportDraftHolder.enqueueTilePreferencesRoute(widgetNetworkRoute)
        clearConsumedWidgetNetworkIntent(incomingIntent)
    }

    private fun handleExternalImportIntent(incomingIntent: Intent?) {
        externalImportValidationJob?.cancel()
        if (!isCandidateExternalImportIntent(incomingIntent)) {
            return
        }
        val appContext = applicationContext
        externalImportValidationJob =
            lifecycleScope.launch {
                val result =
                    withContext(externalImportDispatcher) {
                        extractExternalImportPayload(appContext, incomingIntent)
                    }
                when (result) {
                    ExternalImportResult.Ignored -> {}

                    is ExternalImportResult.Accepted -> {
                        exportDraftHolder.enqueueExternalImport(result.payload)
                        clearConsumedExternalImportIntent(incomingIntent)
                    }

                    is ExternalImportResult.Rejected -> {
                        clearConsumedExternalImportIntent(incomingIntent)
                        val messageRes =
                            when (result.reason) {
                                ExternalImportRejectionReason.BlockedUri -> R.string.toml_import_uri_blocked
                                ExternalImportRejectionReason.UnsupportedScheme -> R.string.toml_import_uri_unsupported
                            }
                        Toast.makeText(this@MainActivity, getString(messageRes), Toast.LENGTH_LONG).show()
                    }
                }
            }
    }

    companion object {
        internal const val EXTRA_WIDGET_NETWORK_ID = "com.easytier.android.extra.WIDGET_NETWORK_ID"

        fun createDiagnosticLogsIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_DIAGNOSTIC_LOGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

internal const val TOP_LEVEL_SHELL_ROUTE = "main_tabs"
private val TOP_LEVEL_ROUTES = setOf("networks", "status", "settings")
private val LIVE_TELEMETRY_ROUTES = setOf("networks", "status")
internal const val AUTO_TUNNEL_SETTINGS_ROUTE = "settings/auto_tunnel"
internal const val SECURITY_SETTINGS_ROUTE = "settings/security"
internal const val DIAGNOSTIC_LOGS_ROUTE = "settings/logs"
internal const val ACTION_OPEN_DIAGNOSTIC_LOGS = "com.easytier.android.internal.OPEN_DIAGNOSTIC_LOGS"

@Composable
internal fun AppLockGateDialog(
    onUnlockSuccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activity = LocalActivity.current
    Dialog(
        onDismissRequest = { activity?.moveTaskToBack(true) },
        properties =
            DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
    ) {
        GlobalSecureWindowEffect(enabled = true)
        AppLockGateScreen(
            onUnlockSuccess = onUnlockSuccess,
            modifier = modifier,
        )
    }
}

internal fun resolveTilePreferencesRoute(intent: Intent?): String? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    if (intent.action != TileService.ACTION_QS_TILE_PREFERENCES) return null
    val component =
        IntentCompat.getParcelableExtra(
            intent,
            Intent.EXTRA_COMPONENT_NAME,
            ComponentName::class.java,
        ) ?: return null
    return when (component.className) {
        AutoTunnelTileService::class.java.name -> AUTO_TUNNEL_SETTINGS_ROUTE
        else -> null
    }
}

internal fun clearConsumedTilePreferencesIntent(intent: Intent?) {
    if (intent == null) return
    intent.removeExtra(Intent.EXTRA_COMPONENT_NAME)
    if (intent.action == TileService.ACTION_QS_TILE_PREFERENCES) {
        intent.action = null
    }
}

internal fun resolveInternalRoute(intent: Intent?): String? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    return when (intent.action) {
        ACTION_OPEN_DIAGNOSTIC_LOGS -> DIAGNOSTIC_LOGS_ROUTE
        else -> null
    }
}

internal fun clearConsumedInternalRouteIntent(intent: Intent?) {
    if (intent == null) return
    if (intent.action == ACTION_OPEN_DIAGNOSTIC_LOGS) {
        intent.action = null
    }
}

internal fun resolveWidgetNetworkRoute(intent: Intent?): String? {
    if (intent == null) return null
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    val rawNetworkId = intent.getStringExtra(MainActivity.EXTRA_WIDGET_NETWORK_ID)?.trim() ?: return null
    if (rawNetworkId.isEmpty() || rawNetworkId == "new" || rawNetworkId == "." || rawNetworkId == "..") {
        return null
    }
    if (rawNetworkId.any { it.isISOControl() }) {
        return null
    }
    return "editor/${Uri.encode(rawNetworkId)}"
}

internal fun clearConsumedWidgetNetworkIntent(intent: Intent?) {
    if (intent == null) return
    intent.removeExtra(MainActivity.EXTRA_WIDGET_NETWORK_ID)
}

internal fun isSubPageRoute(route: String?): Boolean = route != null && route != TOP_LEVEL_SHELL_ROUTE && route !in TOP_LEVEL_ROUTES

internal fun isLiveTelemetryActive(
    outerRoute: String?,
    activeTopLevelRoute: String?,
): Boolean = outerRoute == TOP_LEVEL_SHELL_ROUTE && activeTopLevelRoute in LIVE_TELEMETRY_ROUTES

internal data class PendingBatchImport(
    val archive: TomlZipCodec.ImportArchive,
    val archiveName: String,
)

internal data class PendingExternalImport(
    val requestId: Long,
    val payload: ExternalImportPayload,
)

internal data class PendingTilePreferencesRoute(
    val requestId: Long,
    val route: String,
)

internal class ExportDraftHolderViewModel : ViewModel() {
    private var pendingDraft: SavedNetwork? = null
    private var pendingExportNetworkIds: List<String>? = null
    private var pendingImportText: String? = null
    private var pendingImportReviewReason: DirectImportReviewReason? = null
    private var pendingBatchImport: PendingBatchImport? = null
    private val _pendingExternalImport = MutableStateFlow<PendingExternalImport?>(null)
    val pendingExternalImport: StateFlow<PendingExternalImport?> = _pendingExternalImport.asStateFlow()
    private var nextExternalImportRequestId: Long = 0L
    private val _pendingTilePreferencesRoute = MutableStateFlow<PendingTilePreferencesRoute?>(null)
    val pendingTilePreferencesRoute: StateFlow<PendingTilePreferencesRoute?> =
        _pendingTilePreferencesRoute.asStateFlow()
    private var nextTilePreferencesRouteRequestId: Long = 0L

    fun setPendingDraft(draft: SavedNetwork) {
        pendingExportNetworkIds = null
        pendingDraft = draft
    }

    fun consumePendingDraft(expectedId: String?): SavedNetwork? {
        val draft = pendingDraft ?: return null
        return if (expectedId != null && draft.id == expectedId) {
            pendingDraft = null
            draft
        } else {
            null
        }
    }

    fun clearPendingDraft() {
        pendingDraft = null
    }

    fun setPendingExportNetworkIds(ids: List<String>) {
        pendingDraft = null
        pendingExportNetworkIds = ids.takeIf { it.isNotEmpty() }
    }

    fun consumePendingExportNetworkIds(): List<String>? {
        val ids = pendingExportNetworkIds
        pendingExportNetworkIds = null
        return ids
    }

    fun clearPendingExportNetworkIds() {
        pendingExportNetworkIds = null
    }

    fun setPendingImportText(
        rawToml: String,
        reviewReason: DirectImportReviewReason? = null,
    ) {
        pendingBatchImport = null
        _pendingExternalImport.value = null
        pendingImportText = rawToml
        pendingImportReviewReason = reviewReason
    }

    fun consumePendingImportText(): String? {
        val text = pendingImportText
        pendingImportText = null
        return text
    }

    fun consumePendingImportReviewReason(): DirectImportReviewReason? {
        val reason = pendingImportReviewReason
        pendingImportReviewReason = null
        return reason
    }

    fun clearPendingImportText() {
        pendingImportText = null
        pendingImportReviewReason = null
    }

    fun setPendingBatchImport(
        archive: TomlZipCodec.ImportArchive,
        archiveName: String,
    ) {
        pendingImportText = null
        pendingImportReviewReason = null
        _pendingExternalImport.value = null
        pendingBatchImport = PendingBatchImport(archive = archive, archiveName = archiveName)
    }

    fun consumePendingBatchImport(): PendingBatchImport? {
        val pending = pendingBatchImport
        pendingBatchImport = null
        return pending
    }

    fun clearPendingBatchImport() {
        pendingBatchImport = null
    }

    fun enqueueExternalImport(payload: ExternalImportPayload): Long {
        pendingDraft = null
        pendingImportText = null
        pendingImportReviewReason = null
        pendingBatchImport = null
        val requestId = ++nextExternalImportRequestId
        _pendingExternalImport.value = PendingExternalImport(requestId = requestId, payload = payload)
        return requestId
    }

    fun enqueueExternalImport(uri: Uri): Long = enqueueExternalImport(ExternalImportPayload.UriPayload(uri))

    fun consumeExternalImport(requestId: Long): ExternalImportPayload? {
        val current = _pendingExternalImport.value ?: return null
        if (current.requestId != requestId) return null
        _pendingExternalImport.value = null
        return current.payload
    }

    fun clearPendingExternalImport() {
        _pendingExternalImport.value = null
    }

    fun enqueueTilePreferencesRoute(route: String): Long {
        val requestId = ++nextTilePreferencesRouteRequestId
        _pendingTilePreferencesRoute.value = PendingTilePreferencesRoute(requestId = requestId, route = route)
        return requestId
    }

    fun consumeTilePreferencesRoute(requestId: Long): String? {
        val current = _pendingTilePreferencesRoute.value ?: return null
        if (current.requestId != requestId) return null
        _pendingTilePreferencesRoute.value = null
        return current.route
    }
}

internal class TomlExportDraftViewModel(
    val draft: SavedNetwork?,
    val initialExportNetworkIds: List<String>? = null,
    val initialImportText: String = "",
    val initialImportReviewReason: DirectImportReviewReason? = null,
    val initialBatchArchive: TomlZipCodec.ImportArchive? = null,
    val initialBatchArchiveName: String = "",
) : ViewModel()

private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)

@Composable
internal fun EasyTierAppNavHost(
    container: AppContainer,
    exportDraftHolder: ExportDraftHolderViewModel = viewModel(),
    rootNavController: NavHostController = rememberNavController(),
    tabsNavController: NavHostController = rememberNavController(),
    onLiveTelemetryActiveChanged: (Boolean) -> Unit = container.engine::setLiveTelemetryActive,
    isLocked: Boolean = false,
) {
    val rootBackStack by rootNavController.currentBackStackEntryAsState()
    val tabsBackStack by tabsNavController.currentBackStackEntryAsState()
    val outerRoute = rootBackStack?.destination?.route
    val activeTopLevelRoute = tabsBackStack?.destination?.route
    val pendingExternalImport by exportDraftHolder.pendingExternalImport.collectAsStateWithLifecycle()
    val pendingTilePreferencesRoute by exportDraftHolder.pendingTilePreferencesRoute.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val requestNotificationPermission = rememberFirstStartNotificationRequester(container.settingsRepository)
    var pendingDeferredSaveNetworkId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(container, outerRoute, activeTopLevelRoute, isLocked) {
        onLiveTelemetryActiveChanged(
            !isLocked &&
                isLiveTelemetryActive(
                    outerRoute = outerRoute,
                    activeTopLevelRoute = activeTopLevelRoute,
                ),
        )
    }

    LaunchedEffect(isLocked, pendingTilePreferencesRoute?.requestId) {
        if (isLocked) return@LaunchedEffect
        val pending = pendingTilePreferencesRoute ?: return@LaunchedEffect
        val route = exportDraftHolder.consumeTilePreferencesRoute(pending.requestId) ?: return@LaunchedEffect
        rootNavController.navigate(route) {
            launchSingleTop = true
        }
    }

    LaunchedEffect(isLocked, pendingExternalImport?.requestId) {
        if (isLocked) return@LaunchedEffect
        val pending = pendingExternalImport ?: return@LaunchedEffect
        when (pending.payload) {
            is ExternalImportPayload.UrlPayload -> {
                if (rootNavController.currentDestination?.route != TOP_LEVEL_SHELL_ROUTE) {
                    rootNavController.navigate(TOP_LEVEL_SHELL_ROUTE) {
                        popUpTo(rootNavController.graph.findStartDestination().id) {
                            inclusive = false
                        }
                        launchSingleTop = true
                    }
                }
                val currentTabRoute = tabsNavController.currentDestination?.route
                if (currentTabRoute != null && currentTabRoute != "networks") {
                    tabsNavController.navigateTopLevel("networks")
                }
            }

            is ExternalImportPayload.UriPayload,
            is ExternalImportPayload.TextPayload,
            -> {
                val currentDestRoute = rootNavController.currentDestination?.route
                rootNavController.navigate("toml_io?mode=import&locked=true") {
                    if (currentDestRoute != null && currentDestRoute.startsWith("toml_io")) {
                        popUpTo(currentDestRoute) { inclusive = true }
                    }
                }
            }
        }
    }

    NavHost(
        navController = rootNavController,
        startDestination = TOP_LEVEL_SHELL_ROUTE,
        modifier = Modifier.fillMaxSize(),
        enterTransition = {
            if (isSubPageRoute(targetState.destination.route)) {
                // 不透明全屏横向推入，避免两页同时半透明导致深色底闪穿
                slideInHorizontally(tween(260, easing = EmphasizedDecelerate)) { it }
            } else {
                EnterTransition.None
            }
        },
        exitTransition = {
            if (isSubPageRoute(targetState.destination.route)) {
                slideOutHorizontally(tween(260, easing = EmphasizedDecelerate)) { -(it * 0.25f).toInt() }
            } else {
                ExitTransition.None
            }
        },
        popEnterTransition = {
            if (isSubPageRoute(initialState.destination.route)) {
                slideInHorizontally(tween(220, easing = EmphasizedDecelerate)) { -(it * 0.25f).toInt() }
            } else {
                EnterTransition.None
            }
        },
        popExitTransition = {
            if (isSubPageRoute(initialState.destination.route)) {
                slideOutHorizontally(tween(220, easing = EmphasizedDecelerate)) { it }
            } else {
                ExitTransition.None
            }
        },
        predictivePopEnterTransition = { EnterTransition.None },
        predictivePopExitTransition = { swipeEdge ->
            if (!isSubPageRoute(initialState.destination.route)) {
                ExitTransition.None
            } else {
                val pivotX = if (swipeEdge == BackEventCompat.EDGE_LEFT) 0.85f else 0.15f
                scaleOut(
                    targetScale = 0.9f,
                    transformOrigin = TransformOrigin(pivotX, 0.5f),
                    animationSpec = tween(durationMillis = 80, easing = LinearEasing),
                )
            }
        },
    ) {
        composable(TOP_LEVEL_SHELL_ROUTE) {
            TopLevelTabShell(
                container = container,
                tabsNavController = tabsNavController,
                rootNavController = rootNavController,
                exportDraftHolder = exportDraftHolder,
                pendingExternalImport = pendingExternalImport,
                requestNotificationPermission = requestNotificationPermission,
                pendingDeferredSaveNetworkId = pendingDeferredSaveNetworkId,
                onConsumeDeferredSaveNotice = { pendingDeferredSaveNetworkId = null },
            )
        }
        composable("settings/auto_tunnel") {
            SubpageContainer {
                AutoTunnelSettingsScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable("settings/split_tunnel") {
            SubpageContainer {
                SplitTunnelSettingsScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable("settings/dns") {
            SubpageContainer {
                DnsSettingsScreen(
                    onBack = { rootNavController.popBackStack() },
                    onOpenNetworkEditor = { networkId ->
                        rootNavController.navigate(
                            "editor/$networkId?tab=$EDITOR_TAB_ADVANCED&focus=$EDITOR_FOCUS_MAGIC_DNS",
                        )
                    },
                    onOpenNetworks = {
                        if (rootNavController.currentDestination?.route != TOP_LEVEL_SHELL_ROUTE) {
                            rootNavController.navigate(TOP_LEVEL_SHELL_ROUTE) {
                                popUpTo(rootNavController.graph.findStartDestination().id) {
                                    inclusive = false
                                }
                                launchSingleTop = true
                            }
                        }
                        tabsNavController.navigateTopLevel("networks")
                    },
                )
            }
        }
        composable("settings/clash") {
            SubpageContainer {
                ClashHelpScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable("settings/automation") {
            SubpageContainer {
                AutomationSettingsScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable("settings/sleep") {
            SubpageContainer {
                SleepSettingsScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable(SECURITY_SETTINGS_ROUTE) {
            SubpageContainer {
                SecuritySettingsScreen(onBack = { rootNavController.popBackStack() })
            }
        }
        composable(DIAGNOSTIC_LOGS_ROUTE) {
            SubpageContainer {
                DiagnosticLogsScreen(
                    container = container,
                    onBack = { rootNavController.popBackStack() },
                )
            }
        }
        composable(
            route = "toml_io?mode={mode}&networkId={networkId}&locked={locked}",
            arguments =
                listOf(
                    navArgument("mode") {
                        type = NavType.StringType
                        defaultValue = "import"
                    },
                    navArgument("networkId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument("locked") {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                ),
        ) { entry ->
            SubpageContainer {
                val context = LocalContext.current
                val resources = LocalResources.current
                val modeArg = entry.arguments?.getString("mode")
                val networkIdArg = entry.arguments?.getString("networkId")
                val lockedArg = entry.arguments?.getBoolean("locked") ?: false
                val networks by container.networksRepository.networks
                    .collectAsStateWithLifecycle(initialValue = emptyList())
                val entryDraftVm: TomlExportDraftViewModel =
                    viewModel(viewModelStoreOwner = entry) {
                        val draft =
                            if (modeArg == "export") {
                                exportDraftHolder.consumePendingDraft(networkIdArg)
                            } else {
                                null
                            }
                        val exportNetworkIds =
                            if (modeArg == "export") {
                                exportDraftHolder.consumePendingExportNetworkIds()
                            } else {
                                null
                            }
                        val importText =
                            if (modeArg != "export") {
                                exportDraftHolder.consumePendingImportText().orEmpty()
                            } else {
                                ""
                            }
                        val importReviewReason =
                            if (modeArg != "export") {
                                exportDraftHolder.consumePendingImportReviewReason()
                            } else {
                                null
                            }
                        val pendingBatch =
                            if (modeArg != "export") {
                                exportDraftHolder.consumePendingBatchImport()
                            } else {
                                null
                            }
                        TomlExportDraftViewModel(
                            draft = draft,
                            initialExportNetworkIds = exportNetworkIds,
                            initialImportText = importText,
                            initialImportReviewReason = importReviewReason,
                            initialBatchArchive = pendingBatch?.archive,
                            initialBatchArchiveName = pendingBatch?.archiveName.orEmpty(),
                        )
                    }
                val externalImportForEntry =
                    if (modeArg != "export") {
                        pendingExternalImport?.takeUnless { it.payload is ExternalImportPayload.UrlPayload }
                    } else {
                        null
                    }
                TomlIoScreen(
                    networks = networks,
                    initialMode = if (modeArg == "export") TomlIoMode.Export else TomlIoMode.Import,
                    initialNetworkId = networkIdArg,
                    selectedExportNetworkIds = entryDraftVm.initialExportNetworkIds,
                    initialImportText = entryDraftVm.initialImportText,
                    initialReviewReason = entryDraftVm.initialImportReviewReason,
                    initialBatchArchive = entryDraftVm.initialBatchArchive,
                    initialBatchArchiveName = entryDraftVm.initialBatchArchiveName,
                    externalImportUri = (externalImportForEntry?.payload as? ExternalImportPayload.UriPayload)?.uri,
                    externalImportText = (externalImportForEntry?.payload as? ExternalImportPayload.TextPayload)?.text,
                    externalImportRequestId = externalImportForEntry?.requestId ?: 0L,
                    onConsumeExternalImport = { requestId ->
                        exportDraftHolder.consumeExternalImport(requestId)
                    },
                    lockMode = lockedArg,
                    draftNetwork = entryDraftVm.draft,
                    onBack = {
                        exportDraftHolder.clearPendingDraft()
                        exportDraftHolder.clearPendingExportNetworkIds()
                        exportDraftHolder.clearPendingImportText()
                        exportDraftHolder.clearPendingBatchImport()
                        exportDraftHolder.clearPendingExternalImport()
                        rootNavController.popBackStack()
                    },
                    onImported = { action ->
                        scope.launch {
                            val currentNetworks = container.networksRepository.networks.first()
                            when (val resolved = resolveImportedNetwork(action, currentNetworks)) {
                                is ResolvedImport.DuplicateConflict -> {
                                    Toast
                                        .makeText(
                                            context,
                                            resources.getString(R.string.networks_import_dup, resolved.networkName),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                }

                                is ResolvedImport.ReadyToSave -> {
                                    container.networksRepository.save(resolved.network)
                                    val toastRes =
                                        if (resolved.replaced) {
                                            R.string.networks_import_replaced
                                        } else {
                                            R.string.networks_imported
                                        }
                                    Toast
                                        .makeText(
                                            context,
                                            resources.getString(toastRes, resolved.networkName),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    rootNavController.popBackStack()
                                }
                            }
                        }
                    },
                    onBatchImported = { batch ->
                        scope.launch {
                            if (batch.isEmpty()) return@launch
                            val currentNetworks = container.networksRepository.networks.first()
                            val resolved = resolveBatchImportedNetworks(batch, currentNetworks)
                            if (resolved.toSave.isEmpty()) {
                                Toast
                                    .makeText(
                                        context,
                                        resources.getString(R.string.networks_batch_import_none),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                return@launch
                            }
                            container.networksRepository.saveAll(resolved.toSave)
                            val message =
                                formatBatchImportResultMessage(
                                    resources = resources,
                                    createdCount = resolved.createdCount,
                                    replacedCount = resolved.replacedCount,
                                    totalSavedCount = resolved.toSave.size,
                                    skippedCount = resolved.skippedCount,
                                )
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            rootNavController.popBackStack()
                        }
                    },
                )
            }
        }
        composable(
            route = "editor/{networkId}?tab={tab}&focus={focus}",
            arguments =
                listOf(
                    navArgument("networkId") {
                        type = NavType.StringType
                    },
                    navArgument("tab") {
                        type = NavType.IntType
                        defaultValue = 0
                    },
                    navArgument("focus") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
        ) { entry ->
            SubpageContainer {
                // "new" 是新建哨兵值，转成 null；否则 get("new") 查不到导致空渲染（黑屏）
                val id = entry.arguments?.getString("networkId")?.takeIf { it != "new" }
                val initialTab = entry.arguments?.getInt("tab") ?: 0
                val initialFocus = entry.arguments?.getString("focus")
                NetworkEditorScreen(
                    container = container,
                    networkId = id,
                    initialTab = initialTab,
                    initialFocus = initialFocus,
                    onSaved = { result ->
                        if (result.deferredOnRunningNetwork) {
                            pendingDeferredSaveNetworkId = result.networkId
                        }
                        rootNavController.popBackStack()
                    },
                    onBack = { rootNavController.popBackStack() },
                    onOpenExportToml = { draft ->
                        exportDraftHolder.setPendingDraft(draft)
                        rootNavController.navigate("toml_io?mode=export&networkId=${draft.id}&locked=true")
                    },
                    onOpenClashHelp = { rootNavController.navigate("settings/clash") },
                    onRequestNotificationPermission = requestNotificationPermission,
                )
            }
        }
    }
}

@Composable
private fun TopLevelTabShell(
    container: AppContainer,
    tabsNavController: NavHostController,
    rootNavController: NavHostController,
    exportDraftHolder: ExportDraftHolderViewModel,
    pendingExternalImport: PendingExternalImport?,
    requestNotificationPermission: () -> Unit,
    pendingDeferredSaveNetworkId: String?,
    onConsumeDeferredSaveNotice: () -> Unit,
) {
    val tabsBackStack by tabsNavController.currentBackStackEntryAsState()
    val currentTabRoute = tabsBackStack?.destination?.route

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                tonalElevation = 0.dp,
            ) {
                val itemColors =
                    NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                    )
                TopDestination.entries.forEach { dest ->
                    val route = dest.name.lowercase()
                    NavigationBarItem(
                        selected = currentTabRoute == route,
                        onClick = {
                            tabsNavController.navigateTopLevel(route)
                        },
                        modifier = Modifier.dpadFocusRing(shape = RoundedCornerShape(12.dp)),
                        colors = itemColors,
                        icon = {
                            Icon(
                                when (dest) {
                                    TopDestination.Networks -> AppIcons.VpnKey
                                    TopDestination.Status -> AppIcons.Speed
                                    TopDestination.Settings -> Icons.Filled.Settings
                                },
                                // label 已提供文本，再写 contentDescription 会被 TalkBack 读两遍
                                contentDescription = null,
                            )
                        },
                        label = { Text(stringResource(dest.labelRes)) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = tabsNavController,
            startDestination = "networks",
            // consumeWindowInsets：消费掉已 pad 的 inset，顶层内层 Scaffold 不会重复 pad navigationBars
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = {
                fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.92f,
                        animationSpec = tween(210, delayMillis = 90, easing = LinearOutSlowInEasing),
                    )
            },
            exitTransition = {
                fadeOut(tween(90, easing = FastOutLinearInEasing))
            },
            popEnterTransition = {
                fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.92f,
                        animationSpec = tween(210, delayMillis = 90, easing = LinearOutSlowInEasing),
                    )
            },
            popExitTransition = {
                fadeOut(tween(90, easing = FastOutLinearInEasing))
            },
        ) {
            composable("networks") {
                val pendingExternalUrl =
                    pendingExternalImport?.takeIf { it.payload is ExternalImportPayload.UrlPayload }
                NetworksScreen(
                    container = container,
                    onCreateNetwork = { rootNavController.navigate("editor/new") },
                    onEditNetwork = { id -> rootNavController.navigate("editor/$id") },
                    onOpenStatus = { tabsNavController.navigateTopLevel("status") },
                    onOpenTomlIo = { prefillToml, reviewReason ->
                        exportDraftHolder.clearPendingBatchImport()
                        if (prefillToml != null) {
                            exportDraftHolder.setPendingImportText(prefillToml, reviewReason)
                        } else {
                            exportDraftHolder.clearPendingImportText()
                        }
                        rootNavController.navigate("toml_io?mode=import&locked=true")
                    },
                    onOpenBatchImport = { archive, archiveName ->
                        exportDraftHolder.setPendingBatchImport(archive, archiveName)
                        rootNavController.navigate("toml_io?mode=import&locked=true")
                    },
                    onExportNetworks = { selectedIds ->
                        if (selectedIds.size == 1) {
                            exportDraftHolder.clearPendingDraft()
                            exportDraftHolder.clearPendingExportNetworkIds()
                            rootNavController.navigate("toml_io?mode=export&networkId=${selectedIds.first()}&locked=true")
                        } else if (selectedIds.size > 1) {
                            exportDraftHolder.setPendingExportNetworkIds(selectedIds)
                            rootNavController.navigate("toml_io?mode=export&locked=true")
                        }
                    },
                    onOpenClashHelp = { rootNavController.navigate("settings/clash") },
                    onRequestNotificationPermission = requestNotificationPermission,
                    pendingDeferredSaveNetworkId = pendingDeferredSaveNetworkId,
                    onConsumeDeferredSaveNotice = onConsumeDeferredSaveNotice,
                    externalImportUrl = (pendingExternalUrl?.payload as? ExternalImportPayload.UrlPayload)?.url,
                    externalImportUrlRequestId = pendingExternalUrl?.requestId ?: 0L,
                    onConsumeExternalImportUrl = { requestId ->
                        exportDraftHolder.consumeExternalImport(requestId)
                    },
                )
            }
            composable("status") {
                StatusScreen(
                    container = container,
                    onOpenLogs = { rootNavController.navigate("settings/logs") },
                    onOpenNetworks = { tabsNavController.navigateTopLevel("networks") },
                    onEditNetwork = { id -> rootNavController.navigate("editor/$id") },
                    onOpenClashHelp = { rootNavController.navigate("settings/clash") },
                )
            }
            composable("settings") {
                SettingsScreen(
                    onOpenAutoTunnel = { rootNavController.navigate("settings/auto_tunnel") },
                    onOpenSplitTunnel = { rootNavController.navigate("settings/split_tunnel") },
                    onOpenDns = { rootNavController.navigate("settings/dns") },
                    onOpenClashHelp = { rootNavController.navigate("settings/clash") },
                    onOpenAutomation = { rootNavController.navigate("settings/automation") },
                    onOpenSleep = { rootNavController.navigate("settings/sleep") },
                    onOpenSecurity = { rootNavController.navigate(SECURITY_SETTINGS_ROUTE) },
                    onOpenTomlIo = {
                        exportDraftHolder.clearPendingDraft()
                        exportDraftHolder.clearPendingExportNetworkIds()
                        exportDraftHolder.clearPendingImportText()
                        exportDraftHolder.clearPendingBatchImport()
                        rootNavController.navigate("toml_io?mode=import")
                    },
                    onOpenLogs = { rootNavController.navigate("settings/logs") },
                )
            }
        }
    }
}

@Composable
private fun AnimatedContentScope.SubpageContainer(content: @Composable () -> Unit) {
    val cornerRadius by transition.animateDp(
        transitionSpec = { tween(durationMillis = 80, easing = LinearEasing) },
        label = "subpageCornerRadius",
    ) { state ->
        if (state == EnterExitState.PostExit) 28.dp else 0.dp
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(cornerRadius),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars),
        ) {
            content()
        }
    }
}

internal data class ResolvedBatchImport(
    val toSave: List<SavedNetwork>,
    val createdCount: Int,
    val replacedCount: Int,
    val skippedCount: Int,
)

internal fun resolveBatchImportedNetworks(
    batch: List<BatchImportNetwork>,
    currentNetworks: List<SavedNetwork>,
    nowMillis: Long = System.currentTimeMillis(),
): ResolvedBatchImport {
    val existingByName = LinkedHashMap<String, SavedNetwork>(currentNetworks.size)
    for (network in currentNetworks) {
        existingByName.putIfAbsent(network.config.networkName.trim(), network)
    }
    val existingNames = existingByName.keys.toMutableSet()
    val claimedNames = HashSet<String>(batch.size)
    val toSave = ArrayList<SavedNetwork>(batch.size)
    var createdCount = 0
    var replacedCount = 0
    for ((index, item) in batch.withIndex()) {
        val normalizedName =
            item.config.networkName
                .trim()
                .ifBlank { "default" }
        val normalizedConfig = item.config.copy(networkName = normalizedName)
        if (!claimedNames.add(normalizedName)) {
            continue
        }
        if (item.replaceExisting) {
            val existing = existingByName[normalizedName]
            if (existing != null) {
                val preservedInstanceId = existing.config.instanceId ?: existing.id
                toSave.add(
                    existing.copy(
                        config = normalizedConfig.copy(instanceId = preservedInstanceId),
                        enabled = item.enabled,
                        updatedAt = nowMillis + index,
                    ),
                )
                replacedCount++
            } else {
                existingNames.add(normalizedName)
                toSave.add(
                    NetworksRepository
                        .newNetwork(normalizedConfig)
                        .copy(
                            enabled = item.enabled,
                            createdAt = nowMillis + index,
                            updatedAt = nowMillis + index,
                        ),
                )
                createdCount++
            }
        } else {
            if (!existingNames.add(normalizedName)) {
                continue
            }
            toSave.add(
                NetworksRepository
                    .newNetwork(normalizedConfig)
                    .copy(
                        enabled = item.enabled,
                        createdAt = nowMillis + index,
                        updatedAt = nowMillis + index,
                    ),
            )
            createdCount++
        }
    }
    return ResolvedBatchImport(
        toSave = toSave,
        createdCount = createdCount,
        replacedCount = replacedCount,
        skippedCount = batch.size - toSave.size,
    )
}

internal sealed interface ResolvedImport {
    data class DuplicateConflict(
        val networkName: String,
    ) : ResolvedImport

    data class ReadyToSave(
        val network: SavedNetwork,
        val networkName: String,
        val replaced: Boolean,
    ) : ResolvedImport
}

internal fun resolveImportedNetwork(
    action: TomlImportAction,
    currentNetworks: List<SavedNetwork>,
    nowMillis: Long = System.currentTimeMillis(),
): ResolvedImport {
    val normalizedName =
        action.config.networkName
            .trim()
            .ifBlank { "default" }
    val normalizedConfig = action.config.copy(networkName = normalizedName)
    return when (action) {
        is TomlImportAction.CreateNew -> {
            if (currentNetworks.any { it.config.networkName.trim() == normalizedName }) {
                ResolvedImport.DuplicateConflict(normalizedName)
            } else {
                ResolvedImport.ReadyToSave(
                    network = NetworksRepository.newNetwork(normalizedConfig),
                    networkName = normalizedName,
                    replaced = false,
                )
            }
        }

        is TomlImportAction.ReplaceExisting -> {
            val existing = currentNetworks.firstOrNull { it.config.networkName.trim() == normalizedName }
            if (existing != null) {
                val preservedInstanceId = existing.config.instanceId ?: existing.id
                ResolvedImport.ReadyToSave(
                    network =
                        existing.copy(
                            config = normalizedConfig.copy(instanceId = preservedInstanceId),
                            updatedAt = nowMillis,
                        ),
                    networkName = normalizedName,
                    replaced = true,
                )
            } else {
                ResolvedImport.ReadyToSave(
                    network = NetworksRepository.newNetwork(normalizedConfig),
                    networkName = normalizedName,
                    replaced = false,
                )
            }
        }
    }
}

internal fun formatBatchImportResultMessage(
    resources: Resources,
    createdCount: Int,
    replacedCount: Int,
    totalSavedCount: Int,
    skippedCount: Int,
): String =
    when {
        replacedCount > 0 && createdCount > 0 -> {
            val createdPart =
                resources.getQuantityString(
                    R.plurals.networks_batch_import_created_part,
                    createdCount,
                    createdCount,
                )
            val replacedPart =
                resources.getQuantityString(
                    R.plurals.networks_batch_import_replaced_part,
                    replacedCount,
                    replacedCount,
                )
            resources.getString(
                R.string.networks_batch_import_created_and_replaced,
                createdPart,
                replacedPart,
            )
        }

        replacedCount > 0 -> {
            resources.getQuantityString(
                R.plurals.networks_batch_import_replaced,
                replacedCount,
                replacedCount,
            )
        }

        skippedCount == 0 -> {
            resources.getQuantityString(
                R.plurals.networks_batch_import_total,
                totalSavedCount,
                totalSavedCount,
            )
        }

        else -> {
            resources.getQuantityString(
                R.plurals.networks_batch_import_partial,
                totalSavedCount,
                totalSavedCount,
                skippedCount,
            )
        }
    }

/**
 * 底栏切页：每个顶层目的地独立返回栈。
 * 若用 navigate("status") 直接压在 networks 上面，再 popUpTo+restoreState
 * 会把状态页存进「网络」栈，表现为点「网络」还是状态页。
 */
private fun NavHostController.navigateTopLevel(route: String) {
    if (currentDestination?.route == route) return
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
