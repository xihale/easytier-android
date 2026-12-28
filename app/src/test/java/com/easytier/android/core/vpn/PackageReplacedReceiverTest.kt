package com.easytier.android.core.vpn

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVpnService
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PackageReplacedReceiverTest {
    private lateinit var app: EasyTierApp
    private lateinit var notificationManager: NotificationManager
    private val controllersToShutdown = mutableListOf<VpnController>()
    private val enginesToShutdown = mutableListOf<EasyTierEngine>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as EasyTierApp
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        app.container.diagnosticLogStore.clear()
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        ShadowVpnService.setPrepareResult(null)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        drainStartedServices()
    }

    @After
    fun tearDown() {
        controllersToShutdown.forEach { it.shutdown() }
        controllersToShutdown.clear()
        enginesToShutdown.forEach { it.shutdown() }
        enginesToShutdown.clear()
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        ShadowVpnService.setPrepareResult(null)
        notificationManager.cancelAll()
        drainStartedServices()
    }

    @Test
    fun startsAutoTunnelServiceEvenWhenServiceDesiredRunningIsFalse() =
        runBlocking {
            val recoverCalls = AtomicInteger(0)
            val receiver =
                PackageReplacedReceiver(
                    readSettings = { AppSettings(autoTunnelEnabled = true, serviceDesiredRunning = false) },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = {
                        recoverCalls.incrementAndGet()
                        PackageReplaceRecoveryOutcome.SkippedNotDesired
                    },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

            val started = awaitStartedService(AutoTunnelService::class.java.name)
            assertNotNull("Expected AutoTunnelService to start on MY_PACKAGE_REPLACED", started)
            delay(100L)
            assertEquals(0, recoverCalls.get())
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun startsNoServicesAndPostsNoNotificationsWhenBothDisabled() =
        runBlocking {
            val recoverCalls = AtomicInteger(0)
            val receiver =
                PackageReplacedReceiver(
                    readSettings = { AppSettings(autoTunnelEnabled = false, serviceDesiredRunning = false) },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = {
                        recoverCalls.incrementAndGet()
                        PackageReplaceRecoveryOutcome.SkippedNotDesired
                    },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            delay(150L)
            shadowOf(Looper.getMainLooper()).idle()

            assertNull(shadowOf(app).nextStartedService)
            assertEquals(0, recoverCalls.get())
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun postsActionablePermissionNotificationTargetingTrampolineWhenVpnPermissionRevoked() =
        runBlocking {
            val settings = AppSettings(autoTunnelEnabled = false, serviceDesiredRunning = true, enableVpn = true)
            val controller =
                createController(
                    settings = settings,
                    networks =
                        listOf(
                            SavedNetwork(
                                id = "pkg-perm-net",
                                enabled = true,
                                config = NetworkConfig(networkName = "mesh-perm"),
                            ),
                        ),
                )
            ShadowVpnService.setPrepareResult(Intent("android.net.VpnService.ACTION_PREPARE"))

            val receiver =
                PackageReplacedReceiver(
                    readSettings = { settings },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = { controller.recoverFromPackageReplaced() },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

            val alert = awaitNotification(VpnAlertNotifications.PERMISSION_NOTIFICATION_ID)
            assertEquals(VpnAlertNotifications.CHANNEL_ALERT_ID, alert.channelId)
            assertEquals(
                app.getString(R.string.vpn_post_update_permission_title),
                alert.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertEquals(
                app.getString(R.string.vpn_post_update_permission_text),
                alert.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            val targetIntent = shadowOf(alert.contentIntent).savedIntent
            assertEquals(VpnGrantTrampolineActivity::class.java.name, targetIntent.component?.className)
        }

    @Test
    fun failsSafelyWithoutCrashWhenPostNotificationsDeniedOnAndroid13Plus() =
        runBlocking {
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val settings = AppSettings(autoTunnelEnabled = false, serviceDesiredRunning = true, enableVpn = true)
            val controller =
                createController(
                    settings = settings,
                    networks =
                        listOf(
                            SavedNetwork(
                                id = "pkg-no-notif-perm-net",
                                enabled = true,
                                config = NetworkConfig(networkName = "mesh-no-notif"),
                            ),
                        ),
                )
            ShadowVpnService.setPrepareResult(Intent("android.net.VpnService.ACTION_PREPARE"))
            app.container.diagnosticLogStore.clear()

            val receiver =
                PackageReplacedReceiver(
                    readSettings = { settings },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = { controller.recoverFromPackageReplaced() },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            delay(200L)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
            assertTrue(
                app.container.diagnosticLogStore.entries.value.any {
                    it.tag == "VpnAlertNotifications"
                },
            )
        }

    @Test
    fun deduplicatesPermissionNotificationsWhenBothAutoTunnelAndDirectRecoveryRun() =
        runBlocking {
            val settings = AppSettings(autoTunnelEnabled = true, serviceDesiredRunning = true, enableVpn = true)
            val controller =
                createController(
                    settings = settings,
                    networks =
                        listOf(
                            SavedNetwork(
                                id = "pkg-dedup-net",
                                enabled = true,
                                config = NetworkConfig(networkName = "mesh-dedup"),
                            ),
                        ),
                )
            ShadowVpnService.setPrepareResult(Intent("android.net.VpnService.ACTION_PREPARE"))

            val receiver =
                PackageReplacedReceiver(
                    readSettings = { settings },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = { controller.recoverFromPackageReplaced() },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

            val started = awaitStartedService(AutoTunnelService::class.java.name)
            assertNotNull(started)
            val alert = awaitNotification(VpnAlertNotifications.PERMISSION_NOTIFICATION_ID)
            assertEquals(VpnAlertNotifications.CHANNEL_ALERT_ID, alert.channelId)

            val autoTunnelService = Robolectric.buildService(AutoTunnelService::class.java).create().get()
            autoTunnelService.postBlockedNotification(AutoTunnelBlockReason.VPN_PERMISSION_REQUIRED)
            autoTunnelService.onDestroy()

            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            assertNull(shadowOf(notificationManager).getNotification(2050))
        }

    @Test
    fun androidVpnPlatformBridgePostsFailureAlertWithTrampolineIntent() {
        val bridge = AndroidVpnPlatformBridge(app, app.container.diagnosticLogStore)
        val title = app.getString(R.string.vpn_alert_title)
        val message = app.getString(R.string.vpn_post_update_recovery_failed_text)

        bridge.postVpnFailureAlert(title, message)

        val alert = shadowOf(notificationManager).getNotification(VpnAlertNotifications.FAILURE_NOTIFICATION_ID)
        assertNotNull(alert)
        assertEquals(VpnAlertNotifications.CHANNEL_ALERT_ID, alert!!.channelId)
        assertEquals(title, alert.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(message, alert.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        val targetIntent = shadowOf(alert.contentIntent).savedIntent
        assertEquals(VpnGrantTrampolineActivity::class.java.name, targetIntent.component?.className)
    }

    @Test
    fun ignoresUnrelatedBroadcastActions() =
        runBlocking {
            val readCalls = AtomicInteger(0)
            val receiver =
                PackageReplacedReceiver(
                    readSettings = {
                        readCalls.incrementAndGet()
                        AppSettings(autoTunnelEnabled = true, serviceDesiredRunning = true)
                    },
                    startAutoTunnel = { ctx -> AutoTunnelService.start(ctx) },
                    recoverVpn = { PackageReplaceRecoveryOutcome.Recovered },
                )

            receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
            delay(150L)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, readCalls.get())
            assertNull(shadowOf(app).nextStartedService)
            assertFalse(shadowOf(notificationManager).allNotifications.isNotEmpty())
        }

    private fun createController(
        settings: AppSettings,
        networks: List<SavedNetwork>,
    ): VpnController {
        val fakeBridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String? = null

                override fun getLastError(): String? = null
            }
        val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
        enginesToShutdown.add(engine)
        val settingsFlow = MutableStateFlow(settings)
        val networksFlow = MutableStateFlow(networks)
        val controller =
            VpnController(
                engine = engine,
                settingsSource =
                    object : com.easytier.android.data.store.SettingsSource {
                        override val settings = settingsFlow

                        override suspend fun setServiceDesiredRunning(running: Boolean) {
                            settingsFlow.value = settingsFlow.value.copy(serviceDesiredRunning = running)
                        }
                    },
                networksSource =
                    object : com.easytier.android.data.store.NetworksSource {
                        override val networks = networksFlow
                    },
                platform = AndroidVpnPlatformBridge(app, app.container.diagnosticLogStore),
                connectivityMonitorFactory = { _, _ ->
                    object : ConnectivityMonitorPort {
                        override val hasPhysicalNetwork = MutableStateFlow(true)

                        override fun querySnapshot() =
                            NetworkConnectivityMonitor.ConnectivitySnapshot(
                                hasPhysicalNetwork = true,
                                hasValidatedInternet = true,
                            )

                        override fun start() = Unit

                        override fun stop() = Unit

                        override fun triggerDiscoveryBurst() = Unit

                        override fun cancelDiscoveryBurst() = Unit
                    }
                },
                screenSleepMonitorFactory = { _ ->
                    object : ScreenSleepMonitorPort {
                        override var isStarted: Boolean = false
                        override val screenInteractive: Boolean = true

                        override fun currentSnapshot() =
                            ScreenSleepSnapshot(
                                screenInteractive = true,
                                isCharging = false,
                                isWirelessDebugging = false,
                            )

                        override fun refresh() = currentSnapshot()

                        override fun start() {
                            isStarted = true
                        }

                        override fun stop() {
                            isStarted = false
                        }
                    }
                },
                dispatcher = Dispatchers.IO,
            )
        controllersToShutdown.add(controller)
        return controller
    }

    private fun drainStartedServices() {
        while (shadowOf(app).nextStartedService != null) {
            // drain
        }
    }

    private suspend fun awaitStartedService(className: String): Intent? =
        withTimeout(5_000L) {
            while (true) {
                shadowOf(Looper.getMainLooper()).idle()
                val next = shadowOf(app).nextStartedService
                if (next != null && next.component?.className == className) {
                    return@withTimeout next
                }
                delay(20L)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }

    private suspend fun awaitNotification(notificationId: Int): Notification =
        withTimeout(5_000L) {
            while (true) {
                shadowOf(Looper.getMainLooper()).idle()
                val notification = shadowOf(notificationManager).getNotification(notificationId)
                if (notification != null) {
                    return@withTimeout notification
                }
                delay(20L)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
}
