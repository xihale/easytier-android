package com.easytier.android

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.vpn.AutomationIntentHandler
import com.easytier.android.core.vpn.VpnController
import com.easytier.android.data.store.NetworksRepository
import com.easytier.android.data.store.SettingsRepository
import com.easytier.android.data.update.ApkUpdater
import com.easytier.android.data.update.UpdateChecker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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

    private val diagnosticLogStoreLazy = lazy { DiagnosticLogStore() }
    val diagnosticLogStore: DiagnosticLogStore
        get() = diagnosticLogStoreLazy.value.also { ensureSecretRedactionCollectorStarted() }

    private val settingsRepositoryLazy = lazy { SettingsRepository(appContext, containerScope) }
    val settingsRepository: SettingsRepository by settingsRepositoryLazy

    private val networksRepositoryLazy = lazy { NetworksRepository(appContext, containerScope) }
    val networksRepository: NetworksRepository
        get() = networksRepositoryLazy.value.also { ensureSecretRedactionCollectorStarted() }

    private val engineLazy = lazy { EasyTierEngine(appContext, diagnosticLogStore) }
    val engine: EasyTierEngine by engineLazy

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
        get() = vpnControllerLazy.value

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

    internal val isSecretRedactionCollectorStarted: Boolean
        get() = secretRedactionStarted.get()

    private fun ensureSecretRedactionCollectorStarted() {
        if (!secretRedactionStarted.compareAndSet(false, true)) return
        containerScope.launch {
            networksRepository.networks.collect { networks ->
                diagnosticLogStore.updateKnownSecrets(networks.map { it.config.networkSecret })
            }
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

    @Volatile
    private var lastObservedNightMask: Int = -1

    override fun onTerminate() {
        if (containerLazy.isInitialized() && container.isVpnControllerInitialized) {
            container.vpnController.shutdown()
        }
        super.onTerminate()
    }

    companion object {
        private const val TAG = "EasyTierApp"
        internal const val AUTO_UPDATE_CHECK_DELAY_MS = 3_000L

        @Volatile
        private var appInstance: EasyTierApp? = null

        /** 进程级单例访问（ViewModel 等无 Context 入口处使用）。 */
        fun get(): EasyTierApp = appInstance ?: error("EasyTierApp 未初始化")

        val instance: EasyTierApp get() = get()
    }

    override fun onCreate() {
        super.onCreate()
        appInstance = this
        lastObservedNightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

        registerForegroundVisibilityCallbacks()

        // 在 IO 线程预热首帧主题缓存，避免 MainActivity.onCreate 主线程触发 SharedPreferences 磁盘读
        applicationScope.launch(Dispatchers.IO) {
            runCatching { SettingsRepository.preloadBootTheme(this@EasyTierApp) }
        }
        // 延迟执行静默自动更新检查，等首帧与启动路径平稳后再按需初始化 UpdateChecker
        applicationScope.launch(Dispatchers.IO) {
            delay(AUTO_UPDATE_CHECK_DELAY_MS)
            runCatching { container.updateChecker.maybeAutoCheck() }
        }
        // 后台线程执行桌面图标深浅色兜底同步，避免主线程同步 PackageManager IPC
        applicationScope.launch(Dispatchers.IO) {
            runCatching { LauncherIconRefresher.syncIfNeeded(this@EasyTierApp) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightMask = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightMask != lastObservedNightMask) {
            lastObservedNightMask = nightMask
            applicationScope.launch(Dispatchers.IO) {
                runCatching { LauncherIconRefresher.syncIfNeeded(this@EasyTierApp) }
            }
        }
    }

    /**
     * 精准追踪 Activity 可见生命周期（按 Home 键回桌面或息屏锁屏均会触发 onActivityStopped）：
     * - 进入可见态：切换引擎至 2s 前台轮询并立即刷新一次状态，触发 Wi-Fi 发现脉冲；
     * - 退入后台/息屏：切换引擎至 30s~60s 拓扑级低功耗待机巡检。
     */
    private fun registerForegroundVisibilityCallbacks() {
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    if (startedActivityCount.getAndIncrement() == 0) {
                        container.engine.setForeground(true)
                        container.vpnController.onAppForeground()
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    if (startedActivityCount.decrementAndGet().coerceAtLeast(0) == 0) {
                        startedActivityCount.set(0)
                        if (containerLazy.isInitialized() && container.isEngineInitialized) {
                            container.engine.setForeground(false)
                        }
                    }
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
