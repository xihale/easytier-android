package com.easytier.android

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import com.easytier.android.core.backup.BackupRestoreManager
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.security.AppLockManager
import com.easytier.android.core.vpn.AutomationIntentHandler
import com.easytier.android.core.vpn.VpnController
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.data.update.ApkUpdater
import com.easytier.android.data.update.UpdateChecker
import com.easytier.android.ui.widget.EasyTierWidgetUpdater
import com.easytier.android.util.runIgnoringExceptions
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 应用级依赖容器（各服务按需懒加载，避免冷启动主线程锁竞争与无关服务构造）。 */
class AppContainer(
    app: Application,
) {
    /** 非 UI 层（ViewModel 报错文案等）取本地化字符串用。 */
    val appContext: android.content.Context = app.applicationContext
    private val containerScope: CoroutineScope =
        (app as? EasyTierApp)?.applicationScope
            ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val secretRedactionStarted = AtomicBoolean(false)
    private val widgetUpdaterCheckStarted = AtomicBoolean(false)

    private val diagnosticLogStoreLazy = lazy { DiagnosticLogStore() }
    val diagnosticLogStore: DiagnosticLogStore
        get() = diagnosticLogStoreLazy.value.also { ensureSecretRedactionCollectorStarted() }

    private val settingsRepositoryLazy = lazy { SettingsRepository(appContext, containerScope) }
    val settingsRepository: SettingsRepository by settingsRepositoryLazy

    private val networksRepositoryLazy = lazy { NetworksRepository(appContext, containerScope) }
    val networksRepository: NetworksRepository
        get() =
            networksRepositoryLazy.value.also {
                ensureSecretRedactionCollectorStarted()
                ensureWidgetUpdaterStartedIfNeeded()
            }

    private val isAppInForeground: () -> Boolean = {
        (app as? EasyTierApp)?.isAppInForeground == true
    }
    private val foregroundSyncLock = Any()

    @Volatile
    private var initializedEngine: EasyTierEngine? = null

    private val engineLazy =
        lazy {
            val created = EasyTierEngine(appContext, diagnosticLogStore)
            synchronized(foregroundSyncLock) {
                initializedEngine = created
                if (isAppInForeground()) {
                    created.setForeground(true)
                }
            }
            created
        }
    val engine: EasyTierEngine by engineLazy

    internal fun syncEngineForegroundState() {
        synchronized(foregroundSyncLock) {
            val target =
                initializedEngine ?: if (engineLazy.isInitialized()) engineLazy.value else null
            target?.setForeground(isAppInForeground())
        }
    }

    private val vpnControllerInitializedState = MutableStateFlow(false)
    internal val vpnControllerInitialized: StateFlow<Boolean> = vpnControllerInitializedState.asStateFlow()

    private val vpnControllerLazy: Lazy<VpnController> =
        lazy {
            VpnController(
                context = appContext,
                engine = engine,
                settingsRepository = settingsRepository,
                networksRepository = networksRepository,
                diagnosticLogStore = diagnosticLogStore,
            )
        }
    val vpnController: VpnController
        get() =
            vpnControllerLazy.value.also {
                if (!vpnControllerInitializedState.value) {
                    vpnControllerInitializedState.value = true
                }
                ensureWidgetUpdaterStartedIfNeeded()
            }

    private val automationIntentHandlerLazy =
        lazy {
            AutomationIntentHandler(
                context = appContext,
                settingsRepository = settingsRepository,
                networksRepository = networksRepository,
                vpnController = vpnController,
            )
        }
    val automationIntentHandler: AutomationIntentHandler by automationIntentHandlerLazy

    private val updateCheckerLazy = lazy { UpdateChecker(settingsRepository) }
    val updateChecker: UpdateChecker by updateCheckerLazy

    private val apkUpdaterLazy = lazy { ApkUpdater(appContext, containerScope) }
    val apkUpdater: ApkUpdater by apkUpdaterLazy

    private val appLockManagerLazy =
        lazy {
            AppLockManager(
                appContext = appContext,
                settingsRepository = settingsRepository,
                scope = containerScope,
            )
        }
    val appLockManager: AppLockManager by appLockManagerLazy
    private val backupRestoreManagerLazy =
        lazy {
            BackupRestoreManager(
                context = appContext,
                networksRepository = networksRepository,
                settingsRepository = settingsRepository,
                vpnControllerProvider = { vpnController },
                isVpnControllerInitialized = { vpnControllerLazy.isInitialized() },
            )
        }
    val backupRestoreManager: BackupRestoreManager by backupRestoreManagerLazy

    internal val isDiagnosticLogStoreInitialized: Boolean
        get() = diagnosticLogStoreLazy.isInitialized()

    internal val isSettingsRepositoryInitialized: Boolean
        get() = settingsRepositoryLazy.isInitialized()

    internal val isNetworksRepositoryInitialized: Boolean
        get() = networksRepositoryLazy.isInitialized()

    internal val isEngineInitialized: Boolean
        get() = engineLazy.isInitialized()

    internal val isVpnControllerInitialized: Boolean
        get() = vpnControllerLazy.isInitialized()

    internal val isAutomationIntentHandlerInitialized: Boolean
        get() = automationIntentHandlerLazy.isInitialized()

    internal val isUpdateCheckerInitialized: Boolean
        get() = updateCheckerLazy.isInitialized()

    internal val isApkUpdaterInitialized: Boolean
        get() = apkUpdaterLazy.isInitialized()

    internal val isAppLockManagerInitialized: Boolean
        get() = appLockManagerLazy.isInitialized()

    internal val isSecretRedactionCollectorStarted: Boolean
        get() = secretRedactionStarted.get()

    /**
     * 切换到代理 / Clash 模式（原子关闭 VPN 并开启 SOCKS5），加载已勾选网络并启动服务。
     * 返回本地化错误文案，null 表示启动成功。
     */
    internal suspend fun switchToProxyModeAndStartEnabledNetworks(
        start: (List<SavedNetwork>) -> String? = { enabledNetworks ->
            vpnController
                .startService(enabledNetworks)
                .exceptionOrNull()
                ?.let { it.message ?: appContext.getString(R.string.editor_err_start_failed) }
        },
    ): String? {
        settingsRepository.disableVpnWithSocks5()
        val enabledNetworks =
            networksRepository.networks
                .first()
                .filter { it.enabled }
        return start(enabledNetworks)
    }

    private fun ensureSecretRedactionCollectorStarted() {
        if (!secretRedactionStarted.compareAndSet(false, true)) return
        containerScope.launch {
            combine(
                networksRepository.networks,
                settingsRepository.settings,
            ) { networks, settings ->
                networks.map { it.config.networkSecret } +
                    settings.trustedWifiSsids +
                    settings.wifiSsidNetworkMappings.keys
            }.collect { secrets ->
                diagnosticLogStore.updateKnownSecrets(secrets)
            }
        }
    }

    private fun ensureWidgetUpdaterStartedIfNeeded() {
        if (EasyTierWidgetUpdater.isRunning || !widgetUpdaterCheckStarted.compareAndSet(false, true)) return
        containerScope.launch {
            EasyTierWidgetUpdater.ensureStartedIfWidgetsPlaced(appContext)
        }
    }
}

class EasyTierApp : Application() {
    private val exceptionHandler =
        CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "应用级后台协程未捕获异常", throwable)
        }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)

    private val containerLazy = lazy(LazyThreadSafetyMode.PUBLICATION) { AppContainer(this) }
    val container: AppContainer by containerLazy

    internal val isContainerInitialized: Boolean
        get() = containerLazy.isInitialized()

    private val startedActivityCount = AtomicInteger(0)

    internal val isAppInForeground: Boolean
        get() = startedActivityCount.get() > 0
    private val bootThemePreloadStarted = AtomicBoolean(false)
    private val launcherIconSyncStarted = AtomicBoolean(false)
    private val autoUpdateLock = Any()
    private var autoUpdateCheckCompletedOrRunning = false
    private var pendingAutoUpdateCheckJob: Job? = null

    internal var autoUpdateCheckDelayMs: Long = AUTO_UPDATE_CHECK_DELAY_MS

    @Volatile
    private var lastObservedNightMask: Int = -1

    override fun onTerminate() {
        cancelPendingAutoUpdateCheck()
        EasyTierWidgetUpdater.stop()
        if (containerLazy.isInitialized() && container.isVpnControllerInitialized) {
            container.vpnController.shutdown()
        }
        applicationScope.cancel()
        super.onTerminate()
    }

    companion object {
        private const val TAG = "EasyTierApp"
        internal const val AUTO_UPDATE_CHECK_DELAY_MS = 3_000L

        @Volatile
        private var appInstance: EasyTierApp? = null

        /** 进程级单例访问（ViewModel 等无 Context 入口处使用）。 */
        fun get(): EasyTierApp = appInstance ?: error("EasyTierApp 未初始化")
    }

    override fun onCreate() {
        super.onCreate()
        appInstance = this
        lastObservedNightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

        registerForegroundVisibilityCallbacks()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightMask != lastObservedNightMask) {
            lastObservedNightMask = nightMask
            applicationScope.launch(Dispatchers.IO) {
                runIgnoringExceptions { LauncherIconRefresher.syncIfNeeded(this@EasyTierApp) }
            }
        }
    }

    private fun triggerBootThemePreloadOnce() {
        if (!bootThemePreloadStarted.compareAndSet(false, true)) return
        // 在 IO 线程预热首帧主题缓存，避免 MainActivity.onCreate 主线程触发 SharedPreferences 磁盘读
        applicationScope.launch(Dispatchers.IO) {
            runIgnoringExceptions { SettingsRepository.preloadBootTheme(this@EasyTierApp) }
        }
    }

    private fun triggerLauncherIconSyncOnce() {
        if (!launcherIconSyncStarted.compareAndSet(false, true)) return
        // 后台线程执行桌面图标深浅色兜底同步，避免主线程同步 PackageManager IPC
        applicationScope.launch(Dispatchers.IO) {
            runIgnoringExceptions { LauncherIconRefresher.syncIfNeeded(this@EasyTierApp) }
        }
    }

    private fun scheduleAutoUpdateCheckIfNeeded() {
        synchronized(autoUpdateLock) {
            if (autoUpdateCheckCompletedOrRunning || pendingAutoUpdateCheckJob != null) return
            var scheduledJob: Job? = null
            scheduledJob =
                applicationScope.launch(Dispatchers.IO) {
                    // 延迟执行静默自动更新检查，等首帧与启动路径平稳后再按需初始化 UpdateChecker
                    delay(autoUpdateCheckDelayMs)
                    val shouldRun =
                        synchronized(autoUpdateLock) {
                            if (pendingAutoUpdateCheckJob !== scheduledJob || startedActivityCount.get() == 0) {
                                if (pendingAutoUpdateCheckJob === scheduledJob) {
                                    pendingAutoUpdateCheckJob = null
                                }
                                false
                            } else {
                                pendingAutoUpdateCheckJob = null
                                autoUpdateCheckCompletedOrRunning = true
                                true
                            }
                        }
                    if (shouldRun) {
                        runIgnoringExceptions { container.updateChecker.maybeAutoCheck() }
                    }
                }
            pendingAutoUpdateCheckJob = scheduledJob
        }
    }

    private fun cancelPendingAutoUpdateCheck() {
        val jobToCancel =
            synchronized(autoUpdateLock) {
                val job = pendingAutoUpdateCheckJob
                pendingAutoUpdateCheckJob = null
                job
            }
        jobToCancel?.cancel()
    }

    /**
     * 精准追踪 Activity 可见生命周期（按 Home 键回桌面或息屏锁屏均会触发 onActivityStopped）：
     * - 进入可见态：切换引擎至 2s 前台轮询并立即刷新一次状态，触发 Wi-Fi 发现脉冲；
     * - 退入后台/息屏：切换引擎至 30s~60s 拓扑级低功耗待机巡检；
     * - 仅在 MainActivity 打开时执行主题预热、桌面图标兜底同步与延迟自动更新检查，避免无界面后台唤醒产生额外 I/O 与网络请求。
     */
    private fun registerForegroundVisibilityCallbacks() {
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                private var skipNextAppLockForegroundForActivity: Activity? = null

                override fun onActivityPreCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) {
                    if (activity is MainActivity) {
                        triggerBootThemePreloadOnce()
                    }
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) {
                    if (activity is MainActivity) {
                        triggerBootThemePreloadOnce()
                        if (!containerLazy.isInitialized() || !container.isAppLockManagerInitialized) {
                            skipNextAppLockForegroundForActivity = activity
                        }
                    }
                }

                override fun onActivityStarted(activity: Activity) {
                    val wasCreatedWithoutAppLockManager =
                        (skipNextAppLockForegroundForActivity === activity).also {
                            if (it) {
                                skipNextAppLockForegroundForActivity = null
                            }
                        }
                    val skipAppLockForeground =
                        wasCreatedWithoutAppLockManager &&
                            containerLazy.isInitialized() &&
                            container.isAppLockManagerInitialized
                    if (startedActivityCount.getAndIncrement() == 0) {
                        if (containerLazy.isInitialized()) {
                            container.syncEngineForegroundState()
                            if (container.isVpnControllerInitialized) {
                                container.vpnController.onAppForeground()
                            }
                        }
                        if (
                            !skipAppLockForeground &&
                            (activity is MainActivity || (containerLazy.isInitialized() && container.isAppLockManagerInitialized))
                        ) {
                            container.appLockManager.onAppForeground()
                        }
                    }
                    if (activity is MainActivity) {
                        triggerLauncherIconSyncOnce()
                        scheduleAutoUpdateCheckIfNeeded()
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    if (startedActivityCount.decrementAndGet().coerceAtLeast(0) == 0) {
                        startedActivityCount.set(0)
                        cancelPendingAutoUpdateCheck()
                        if (containerLazy.isInitialized()) {
                            container.syncEngineForegroundState()
                            if (container.isAppLockManagerInitialized) {
                                container.appLockManager.onAppBackground()
                            }
                        }
                    }
                }

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    if (skipNextAppLockForegroundForActivity === activity) {
                        skipNextAppLockForegroundForActivity = null
                    }
                }
            },
        )
    }
}
