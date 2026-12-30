package com.easytier.android.core.vpn

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundNotificationInPlaceUpdateTest {
    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        notificationManager = app.getSystemService(NotificationManager::class.java)
        drainStartedServices()
        notificationManager.cancelAll()
        clearServiceGates()
    }

    @After
    fun tearDown() {
        OngoingNotificationPendingIntents.creator = PendingIntentCreator.Default
        drainStartedServices()
        notificationManager.cancelAll()
        clearServiceGates()
    }

    @Test
    fun vpnUpdateNotificationUpdatesInPlaceWithoutStartForegroundServiceAndPreservesMetadata() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val tunFd = pipe[0]
        val spec = testTunSpec()
        val startMs = 1_700_000_500_000L
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
            val appliedNamesField =
                EasyTierVpnService::class.java.getDeclaredField("appliedActiveNetworkNames").apply { isAccessible = true }
            val appliedExitNodeField =
                EasyTierVpnService::class.java.getDeclaredField("appliedExitNodeLabel").apply { isAccessible = true }
            val appliedTrafficField =
                EasyTierVpnService::class.java.getDeclaredField("appliedTrafficSummary").apply { isAccessible = true }
            val metadataVersionField =
                EasyTierVpnService::class.java.getDeclaredField("notificationMetadataVersion").apply { isAccessible = true }

            vpnInterfaceField.set(service, tunFd)
            appliedSpecField.set(service, spec)

            val initialIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, spec.instanceName)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, spec.displayName)
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                    .putExtra(EasyTierVpnService.EXTRA_IPV4, spec.ipv4Cidr)
                    .putExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES, EasyTierVpnService.packRoutes(spec.routes))
                    .putExtra(EasyTierVpnService.EXTRA_MTU, spec.mtu)
                    .putExtra(EasyTierVpnService.EXTRA_SESSION_START_MS, startMs)
                    .putExtra(EasyTierVpnService.EXTRA_TRAFFIC_SUMMARY, "↓ 1.0 MB  ↑ 256.0 KB")
            service.onStartCommand(initialIntent, 0, 1)
            drainStartedServices()
            val versionBefore = metadataVersionField.getLong(service)

            EasyTierVpnService.updateNotification(
                context = app,
                displayName = "home",
                activeNetworkNames = listOf("home", "office"),
                exitNodeLabel = "tokyo-gw",
                sessionStartWallClockMs = null,
                trafficSummary = "↓ 4.2 MB  ↑ 1.1 MB",
            )

            assertNull(
                "In-place VPN notification update must not enqueue startForegroundService()",
                shadowOf(app).nextStartedService,
            )
            val posted = shadowOf(notificationManager).getNotification(EasyTierVpnService.NOTIFICATION_ID)
            assertNotNull(posted)
            val expectedText = "${app.getString(R.string.vpn_state_running_exit_node, "home, office", "tokyo-gw")}\n↓ 4.2 MB  ↑ 1.1 MB"
            assertEquals(expectedText, posted!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(expectedText, posted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
            assertTrue(posted.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(startMs, posted.`when`)
            assertEquals(2, posted.actions.size)
            assertEquals(app.getString(R.string.vpn_action_reconnect), posted.actions[0].title?.toString())
            assertEquals(app.getString(R.string.vpn_action_stop), posted.actions[1].title?.toString())
            assertEquals(listOf("home", "office"), appliedNamesField.get(service))
            assertEquals("tokyo-gw", appliedExitNodeField.get(service))
            assertEquals("↓ 4.2 MB  ↑ 1.1 MB", appliedTrafficField.get(service))
            assertEquals(versionBefore + 1L, metadataVersionField.getLong(service))
        } finally {
            service.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }

    @Test
    fun vpnUpdateNotificationFallsBackToActionUpdateNotificationWhenNotForegroundOrPendingStart() {
        // Case 1: No active service instance
        EasyTierVpnService.updateNotification(
            context = app,
            displayName = "home",
            activeNetworkNames = listOf("home"),
            trafficSummary = "↓ 1.0 KB  ↑ 512 B",
        )
        val noServiceIntent = shadowOf(app).nextStartedService
        assertNotNull(noServiceIntent)
        assertEquals(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION, noServiceIntent!!.action)
        clearServiceGates()

        // Case 2: Service created but not yet entered foreground
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val spec = testTunSpec()
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
            vpnInterfaceField.set(service, pipe[0])
            appliedSpecField.set(service, spec)

            EasyTierVpnService.updateNotification(
                context = app,
                displayName = "home",
                activeNetworkNames = listOf("home"),
                trafficSummary = "↓ 2.0 KB  ↑ 1.0 KB",
            )
            val preForegroundIntent = shadowOf(app).nextStartedService
            assertNotNull(preForegroundIntent)
            assertEquals(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION, preForegroundIntent!!.action)
            assertNull(shadowOf(notificationManager).getNotification(EasyTierVpnService.NOTIFICATION_ID))

            // Enter foreground, then simulate a pending start in ForegroundStartGate
            val initialIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, spec.instanceName)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, spec.displayName)
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                    .putExtra(EasyTierVpnService.EXTRA_IPV4, spec.ipv4Cidr)
                    .putExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES, EasyTierVpnService.packRoutes(spec.routes))
                    .putExtra(EasyTierVpnService.EXTRA_MTU, spec.mtu)
            service.onStartCommand(initialIntent, 0, 1)
            drainStartedServices()
            notificationManager.cancelAll()

            // Trigger a pending start via EasyTierVpnService.start(...) without delivering onStartCommand yet
            EasyTierVpnService.start(context = app, spec = spec)
            drainStartedServices()

            EasyTierVpnService.updateNotification(
                context = app,
                displayName = "home",
                activeNetworkNames = listOf("home"),
                trafficSummary = "↓ 3.0 KB  ↑ 1.5 KB",
            )
            val pendingStartIntent = shadowOf(app).nextStartedService
            assertNotNull(
                "Must fall back to startForegroundService when ForegroundStartGate has pending start",
                pendingStartIntent,
            )
            assertEquals(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION, pendingStartIntent!!.action)
            assertNull(shadowOf(notificationManager).getNotification(EasyTierVpnService.NOTIFICATION_ID))
        } finally {
            service.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }

    @Test
    fun foregroundServiceUpdateNotificationUpdatesInPlaceAndFallsBackWhenNotInForeground() {
        val startMs = 1_700_000_900_000L
        val baseText = app.getString(R.string.fg_state_no_tun_networks, "home")

        // Case 1: No active service -> falls back to EasyTierForegroundService.start()
        EasyTierForegroundService.updateNotification(
            context = app,
            text = baseText,
            sessionStartWallClockMs = startMs,
            trafficSummary = "↓ 1.0 MB  ↑ 128.0 KB",
        )
        val fallbackIntent = shadowOf(app).nextStartedService
        assertNotNull(fallbackIntent)
        assertEquals(EasyTierForegroundService::class.java.name, fallbackIntent!!.component?.className)
        clearServiceGates()

        // Case 2: Service active in foreground -> updates in place via NotificationManager.notify()
        val fgService = Robolectric.buildService(EasyTierForegroundService::class.java).create().get()
        try {
            val runningIntent =
                Intent(app, EasyTierForegroundService::class.java)
                    .putExtra("extra_text", baseText)
                    .putExtra(EasyTierForegroundService.EXTRA_SESSION_START_MS, startMs)
                    .putExtra(EasyTierForegroundService.EXTRA_TRAFFIC_SUMMARY, "↓ 1.0 MB  ↑ 128.0 KB")
            fgService.onStartCommand(runningIntent, 0, 1)
            drainStartedServices()
            notificationManager.cancelAll()

            EasyTierForegroundService.updateNotification(
                context = app,
                text = "$baseText\n↓ 5.0 MB  ↑ 2.0 MB",
                sessionStartWallClockMs = startMs,
            )

            assertNull(
                "In-place No-TUN notification update must not enqueue startForegroundService()",
                shadowOf(app).nextStartedService,
            )
            val posted = shadowOf(notificationManager).getNotification(EasyTierForegroundService.NOTIFICATION_ID)
            assertNotNull(posted)
            val expectedText = "$baseText\n↓ 5.0 MB  ↑ 2.0 MB"
            assertEquals(expectedText, posted!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(expectedText, posted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
            assertTrue(posted.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(startMs, posted.`when`)
            assertEquals(2, posted.actions.size)
            assertEquals(
                EasyTierForegroundService.ACTION_RECONNECT,
                shadowOf(posted.actions[0].actionIntent).savedIntent.action,
            )
            assertEquals(
                EasyTierForegroundService.ACTION_STOP,
                shadowOf(posted.actions[1].actionIntent).savedIntent.action,
            )

            // Case 3: Pending start in ForegroundStartGate -> falls back to startForegroundService()
            EasyTierForegroundService.start(context = app, text = baseText, sessionStartWallClockMs = startMs)
            drainStartedServices()
            notificationManager.cancelAll()

            EasyTierForegroundService.updateNotification(
                context = app,
                text = "$baseText\n↓ 6.0 MB  ↑ 3.0 MB",
                sessionStartWallClockMs = startMs,
            )
            assertNotNull(shadowOf(app).nextStartedService)
            assertNull(shadowOf(notificationManager).getNotification(EasyTierForegroundService.NOTIFICATION_ID))
        } finally {
            fgService.onDestroy()
        }
    }

    @Test
    fun benchmark120TrafficTicksEliminatesStartForegroundServiceAndReusesCachedPendingIntents() {
        val pendingIntentCreations = AtomicInteger(0)
        OngoingNotificationPendingIntents.creator =
            object : PendingIntentCreator {
                override fun getActivity(
                    context: Context,
                    requestCode: Int,
                    intent: Intent,
                    flags: Int,
                ): PendingIntent {
                    pendingIntentCreations.incrementAndGet()
                    return PendingIntentCreator.Default.getActivity(context, requestCode, intent, flags)
                }

                override fun getService(
                    context: Context,
                    requestCode: Int,
                    intent: Intent,
                    flags: Int,
                ): PendingIntent {
                    pendingIntentCreations.incrementAndGet()
                    return PendingIntentCreator.Default.getService(context, requestCode, intent, flags)
                }
            }

        // --- Part 1: 120 consecutive 5-second VPN traffic ticks (10 minutes) ---
        val vpnService = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val spec = testTunSpec()
        val startMs = 1_700_001_000_000L
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
            vpnInterfaceField.set(vpnService, pipe[0])
            appliedSpecField.set(vpnService, spec)

            val initialIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, spec.instanceName)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, spec.displayName)
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                    .putExtra(EasyTierVpnService.EXTRA_IPV4, spec.ipv4Cidr)
                    .putExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES, EasyTierVpnService.packRoutes(spec.routes))
                    .putExtra(EasyTierVpnService.EXTRA_MTU, spec.mtu)
                    .putExtra(EasyTierVpnService.EXTRA_SESSION_START_MS, startMs)
            vpnService.onStartCommand(initialIntent, 0, 1)
            assertEquals("Initial VPN foreground start should create 3 PendingIntents", 3, pendingIntentCreations.get())
            drainStartedServices()

            var firstContentIntent: PendingIntent? = null
            var firstReconnectIntent: PendingIntent? = null
            var firstStopIntent: PendingIntent? = null
            var startForegroundServiceCount = 0

            for (tick in 1..120) {
                EasyTierVpnService.updateNotification(
                    context = app,
                    displayName = "home",
                    activeNetworkNames = listOf("home"),
                    exitNodeLabel = "tokyo-gw",
                    sessionStartWallClockMs = startMs,
                    trafficSummary = "↓ ${tick * 10}.0 KB  ↑ ${tick * 5}.0 KB",
                )
                while (shadowOf(app).nextStartedService != null) {
                    startForegroundServiceCount++
                }
                val posted = shadowOf(notificationManager).getNotification(EasyTierVpnService.NOTIFICATION_ID)
                assertNotNull(posted)
                if (tick == 1) {
                    firstContentIntent = posted!!.contentIntent
                    firstReconnectIntent = posted.actions[0].actionIntent
                    firstStopIntent = posted.actions[1].actionIntent
                } else {
                    assertSame(firstContentIntent, posted!!.contentIntent)
                    assertSame(firstReconnectIntent, posted.actions[0].actionIntent)
                    assertSame(firstStopIntent, posted.actions[1].actionIntent)
                }
            }

            assertEquals(
                "120 VPN traffic ticks must trigger 0 startForegroundService() calls (down from 120)",
                0,
                startForegroundServiceCount,
            )
            assertEquals(
                "VPN session must create only 3 PendingIntents total across 120 ticks (down from 360)",
                3,
                pendingIntentCreations.get(),
            )
            val finalVpnNotification = shadowOf(notificationManager).getNotification(EasyTierVpnService.NOTIFICATION_ID)!!
            assertEquals(
                "${app.getString(R.string.vpn_state_running_exit_node, "home", "tokyo-gw")}\n↓ 1200.0 KB  ↑ 600.0 KB",
                finalVpnNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        } finally {
            vpnService.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }

        // --- Part 2: 120 consecutive 5-second No-TUN traffic ticks (10 minutes) ---
        pendingIntentCreations.set(0)
        notificationManager.cancelAll()
        val fgService = Robolectric.buildService(EasyTierForegroundService::class.java).create().get()
        val baseText = app.getString(R.string.fg_state_no_tun_networks, "home")
        try {
            val initialIntent =
                Intent(app, EasyTierForegroundService::class.java)
                    .putExtra("extra_text", baseText)
                    .putExtra(EasyTierForegroundService.EXTRA_SESSION_START_MS, startMs)
            fgService.onStartCommand(initialIntent, 0, 1)
            assertEquals("Initial No-TUN foreground start should create 3 PendingIntents", 3, pendingIntentCreations.get())
            drainStartedServices()

            var firstContentIntent: PendingIntent? = null
            var firstReconnectIntent: PendingIntent? = null
            var firstStopIntent: PendingIntent? = null
            var startForegroundServiceCount = 0

            for (tick in 1..120) {
                EasyTierForegroundService.updateNotification(
                    context = app,
                    text = "$baseText\n↓ ${tick * 10}.0 KB  ↑ ${tick * 5}.0 KB",
                    sessionStartWallClockMs = startMs,
                )
                while (shadowOf(app).nextStartedService != null) {
                    startForegroundServiceCount++
                }
                val posted = shadowOf(notificationManager).getNotification(EasyTierForegroundService.NOTIFICATION_ID)
                assertNotNull(posted)
                if (tick == 1) {
                    firstContentIntent = posted!!.contentIntent
                    firstReconnectIntent = posted.actions[0].actionIntent
                    firstStopIntent = posted.actions[1].actionIntent
                } else {
                    assertSame(firstContentIntent, posted!!.contentIntent)
                    assertSame(firstReconnectIntent, posted.actions[0].actionIntent)
                    assertSame(firstStopIntent, posted.actions[1].actionIntent)
                }
            }

            assertEquals(
                "120 No-TUN traffic ticks must trigger 0 startForegroundService() calls (down from 120)",
                0,
                startForegroundServiceCount,
            )
            assertEquals(
                "No-TUN session must create only 3 PendingIntents total across 120 ticks (down from 360)",
                3,
                pendingIntentCreations.get(),
            )
            val finalNoTunNotification = shadowOf(notificationManager).getNotification(EasyTierForegroundService.NOTIFICATION_ID)!!
            assertEquals(
                "$baseText\n↓ 1200.0 KB  ↑ 600.0 KB",
                finalNoTunNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        } finally {
            fgService.onDestroy()
        }
    }

    @Test
    fun vpnControllerTrafficTickSkipsExitNodeResolutionAndTilePublishAndReleasesStartMutex() =
        runBlocking {
            val net =
                SavedNetwork(
                    id = "n1",
                    enabled = true,
                    config =
                        NetworkConfig(
                            networkName = "home",
                            exitNodes = listOf("10.144.144.2"),
                        ),
                )
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = true))
            val networksSource = FakeNetworksSource(listOf(net))
            val infosJson =
                AtomicReference(
                    """
                    {
                      "map": {
                        "n1": {
                          "running": true,
                          "my_node_info": {
                            "virtual_ipv4": {
                              "address": { "addr": 177246210 },
                              "network_length": 24
                            }
                          },
                          "routes": [
                            {
                              "hostname": "tokyo-gw",
                              "ipv4_addr": {
                                "address": { "addr": 177246210 },
                                "network_length": 24
                              },
                              "proxy_cidrs": ["0.0.0.0/0"]
                            }
                          ],
                          "peers": []
                        }
                      }
                    }
                    """.trimIndent(),
                )
            val nativeBridge = FakeNativeEngineBridge(onCollectNetworkInfos = { infosJson.get() })
            val clock = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { clock.get() },
                )
            val connectivityMonitor = FakeConnectivityMonitor(initialOnline = true)
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val inCallbackLatch = java.util.concurrent.CountDownLatch(1)
            val releaseCallbackLatch = java.util.concurrent.CountDownLatch(1)
            val trafficUpdates = CopyOnWriteArrayList<Pair<String?, String?>>()
            val platform =
                FakePlatformBridge(
                    onUpdateVpnNotificationFull = { _, _, exitNodeLabel, _, trafficSummary ->
                        if (trafficSummary != null) {
                            trafficUpdates.add(exitNodeLabel to trafficSummary)
                            inCallbackLatch.countDown()
                            releaseCallbackLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        }
                    },
                )
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = app.packageName,
                )

            try {
                controller.startService(listOf(net))
                withTimeout(5_000L) {
                    while (!controller.isTunEstablished()) {
                        delay(10L)
                    }
                }
                val startMutexField = VpnController::class.java.getDeclaredField("startMutex").apply { isAccessible = true }
                val startMutex = startMutexField.get(controller) as Mutex
                val exitNodeScansBefore = controller.remoteExitNodeScanCount.get()
                val tilePublishesBefore = controller.tileRuntimeContextPublishCount.get()

                emitTrafficSummary(engine, "↓ 4.0 KB  ↑ 2.0 KB")

                assertTrue(
                    "Expected platform.updateVpnNotification() to be invoked for traffic tick",
                    inCallbackLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                )
                // If startMutex were held during platform.updateVpnNotification(), acquiring it here would deadlock
                val acquiredWhileInCallback =
                    runCatching {
                        withTimeout(2_000L) {
                            startMutex.withLock { true }
                        }
                    }.getOrDefault(false)
                releaseCallbackLatch.countDown()

                assertTrue(
                    "startMutex must be released before calling platform.updateVpnNotification()",
                    acquiredWhileInCallback,
                )
                assertEquals(
                    "Traffic-only tick must not re-scan exit nodes",
                    exitNodeScansBefore,
                    controller.remoteExitNodeScanCount.get(),
                )
                assertEquals(
                    "Traffic-only tick must not republish Quick Settings tile context",
                    tilePublishesBefore,
                    controller.tileRuntimeContextPublishCount.get(),
                )
                assertEquals("tokyo-gw", trafficUpdates.last().first)
                assertEquals("↓ 4.0 KB  ↑ 2.0 KB", trafficUpdates.last().second)
            } finally {
                releaseCallbackLatch.countDown()
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun vpnControllerNoTunTrafficTickCallsUpdateForegroundNotificationOutsideStartMutex() =
        runBlocking {
            val net = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = false))
            val networksSource = FakeNetworksSource(listOf(net))
            val nativeBridge = FakeNativeEngineBridge()
            val clock = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge = nativeBridge,
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { clock.get() },
                )
            val connectivityMonitor = FakeConnectivityMonitor(initialOnline = true)
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val inCallbackLatch = java.util.concurrent.CountDownLatch(1)
            val releaseCallbackLatch = java.util.concurrent.CountDownLatch(1)
            val platform =
                FakePlatformBridge(
                    onForegroundUpdate = { _, _, _ ->
                        inCallbackLatch.countDown()
                        releaseCallbackLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    },
                )
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> connectivityMonitor },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = app.packageName,
                )

            try {
                controller.startService(listOf(net))
                withTimeout(5_000L) {
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running || platform.fgStartCalls.get() == 0) {
                        delay(10L)
                    }
                }
                val startMutexField = VpnController::class.java.getDeclaredField("startMutex").apply { isAccessible = true }
                val startMutex = startMutexField.get(controller) as Mutex
                val fgStartsBefore = platform.fgStartCalls.get()
                val tilePublishesBefore = controller.tileRuntimeContextPublishCount.get()

                emitTrafficSummary(engine, "↓ 8.0 KB  ↑ 4.0 KB")

                assertTrue(
                    "Expected platform.updateForegroundNotification() to be invoked for No-TUN traffic tick",
                    inCallbackLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                )
                // If startMutex were held during platform.updateForegroundNotification(), acquiring it here would deadlock
                val acquiredWhileInCallback =
                    runCatching {
                        withTimeout(2_000L) {
                            startMutex.withLock { true }
                        }
                    }.getOrDefault(false)
                releaseCallbackLatch.countDown()

                assertEquals(
                    "No-TUN traffic tick must not call startForegroundService()",
                    fgStartsBefore,
                    platform.fgStartCalls.get(),
                )
                assertEquals(1, platform.fgUpdateCalls.get())
                assertTrue(platform.fgUpdateTexts.last().contains("↓ 8.0 KB  ↑ 4.0 KB"))
                assertTrue(
                    "startMutex must be released before calling platform.updateForegroundNotification()",
                    acquiredWhileInCallback,
                )
                assertEquals(
                    "No-TUN traffic tick must not republish Quick Settings tile context",
                    tilePublishesBefore,
                    controller.tileRuntimeContextPublishCount.get(),
                )
            } finally {
                releaseCallbackLatch.countDown()
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Suppress("UNCHECKED_CAST")
    private fun emitTrafficSummary(
        engine: EasyTierEngine,
        summary: String,
    ) {
        val field = EasyTierEngine::class.java.getDeclaredField("_notificationTrafficSummary").apply { isAccessible = true }
        val flow = field.get(engine) as MutableStateFlow<String?>
        flow.value = summary
    }

    private fun testTunSpec(): TunSpec =
        TunSpec(
            instanceName = "home",
            ipv4Cidr = "10.144.144.1/24",
            routes = listOf(ClashRouteGenerator.parseNormalizedCidr("10.144.144.0/24")!!),
            magicDns = false,
            dnsZone = null,
            mtu = TunRoutePlanner.DEFAULT_MTU,
            displayName = "home",
        )

    private fun drainStartedServices() {
        while (shadowOf(app).nextStartedService != null) {
            // drain
        }
    }

    private fun clearServiceGates() {
        runCatching {
            val vpnGateField = EasyTierVpnService::class.java.getDeclaredField("startGate").apply { isAccessible = true }
            (vpnGateField.get(null) as? ForegroundStartGate)?.clearPendingStart()
        }
        runCatching {
            val fgGateField = EasyTierForegroundService::class.java.getDeclaredField("startGate").apply { isAccessible = true }
            (fgGateField.get(null) as? ForegroundStartGate)?.clearPendingStart()
        }
    }
}
