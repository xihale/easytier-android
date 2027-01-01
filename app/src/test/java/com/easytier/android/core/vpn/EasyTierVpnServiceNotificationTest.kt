package com.easytier.android.core.vpn

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.easytier.android.ACTION_OPEN_DIAGNOSTIC_LOGS
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.clash.ClashRouteGenerator
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkInstanceRunningInfo
import com.easytier.android.data.model.PeerConnInfo
import com.easytier.android.data.model.PeerConnStats
import com.easytier.android.data.model.PeerInfo
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import com.easytier.android.data.store.SplitTunnelMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EasyTierVpnServiceNotificationTest {
    private lateinit var app: EasyTierApp
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as EasyTierApp
        notificationManager = app.getSystemService(NotificationManager::class.java)
        app.container.diagnosticLogStore.clear()
        notificationManager.cancelAll()
        VpnAlertNotifications.resetPermissionAlertDeduplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun establishReturningNullPostsPlainLanguageAlertAndLogsRawError() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        service.handleEstablishFailure(
            EasyTierVpnService.Companion.VpnSetupException(
                reason = EasyTierVpnService.Companion.VpnSetupFailureReason.PERMISSION_OR_CONFLICT,
                technicalMessage = "VpnService.Builder.establish() returned null",
            ),
        )

        val alertNotification = shadowOf(notificationManager).getNotification(2)
        assertNotNull(alertNotification)
        assertEquals("easytier_vpn_alert", alertNotification!!.channelId)

        val expectedText = app.getString(R.string.vpn_alert_reason_permission_or_conflict)
        val contentText =
            alertNotification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        val bigText =
            alertNotification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedText, contentText)
        assertEquals(expectedText, bigText)
        assertNoRawTechnicalTokens(contentText)
        assertNoRawTechnicalTokens(bigText)

        val contentTarget = shadowOf(alertNotification.contentIntent).savedIntent
        assertEquals(VpnGrantTrampolineActivity::class.java.name, contentTarget.component?.className)
        assertTrue(contentTarget.getBooleanExtra(VpnGrantTrampolineActivity.EXTRA_OPEN_LOGS_ON_FAILURE, false))

        val actions = alertNotification.actions
        assertNotNull("Expected Diagnostic logs action button on failure alert", actions)
        assertEquals(1, actions!!.size)
        assertEquals(app.getString(R.string.vpn_alert_action_logs), actions[0].title?.toString())
        val logsTarget = shadowOf(actions[0].actionIntent).savedIntent
        assertEquals(MainActivity::class.java.name, logsTarget.component?.className)
        assertEquals(ACTION_OPEN_DIAGNOSTIC_LOGS, logsTarget.action)

        val errorLogs =
            app.container.diagnosticLogStore.entries.value.filter {
                it.level == DiagnosticLogLevel.ERROR && it.tag == "EasyTierVpnService"
            }
        assertTrue(
            "Expected raw establish() failure in DiagnosticLogStore, got: $errorLogs",
            errorLogs.any { it.message.contains("VpnService.Builder.establish() returned null") },
        )
        service.onDestroy()
    }

    @Test
    fun setTunFdAndUnknownFailuresPostPlainLanguageAlertsWithoutRawTokens() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()

        service.handleEstablishFailure(
            EasyTierVpnService.Companion.VpnSetupException(
                reason = EasyTierVpnService.Companion.VpnSetupFailureReason.ENGINE_ATTACH_FAILED,
                technicalMessage = "EasyTierJNI.setTunFd failed (rc=-1): bad tun fd",
            ),
        )
        val attachNotification = shadowOf(notificationManager).getNotification(2)
        assertNotNull(attachNotification)
        val expectedAttach = app.getString(R.string.vpn_alert_reason_engine_attach_failed)
        val attachText =
            attachNotification!!
                .extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        val attachBigText =
            attachNotification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedAttach, attachText)
        assertEquals(expectedAttach, attachBigText)
        assertNoRawTechnicalTokens(attachText)
        assertNoRawTechnicalTokens(attachBigText)
        assertTrue(
            app.container.diagnosticLogStore.entries.value.any {
                it.level == DiagnosticLogLevel.ERROR &&
                    it.tag == "EasyTierVpnService" &&
                    it.message.contains("EasyTierJNI.setTunFd failed (rc=-1): bad tun fd")
            },
        )

        service.handleEstablishFailure(IllegalStateException("raw JNI TUN error"))
        val unknownNotification = shadowOf(notificationManager).getNotification(2)
        assertNotNull(unknownNotification)
        val expectedUnknown = app.getString(R.string.vpn_alert_reason_unknown)
        val unknownText =
            unknownNotification!!
                .extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        val unknownBigText =
            unknownNotification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()
                .orEmpty()
        assertEquals(expectedUnknown, unknownText)
        assertEquals(expectedUnknown, unknownBigText)
        assertNoRawTechnicalTokens(unknownText)
        assertNoRawTechnicalTokens(unknownBigText)

        service.onDestroy()
    }

    @Test
    fun engineOnlyModeStringsMatchSettingsInEnglishAndChinese() {
        val enContext = localizedContext(Locale.ENGLISH)
        val enSettings = enContext.getString(R.string.settings_vpn_mode_off_subtitle, 1080)
        val enNoTun = enContext.getString(R.string.fg_state_no_tun)
        val enNoTunNetworks = enContext.getString(R.string.fg_state_no_tun_networks, "office, home")
        assertTrue(enSettings.contains("Engine-only mode"))
        assertTrue(enNoTun.contains("Engine-only mode"))
        assertTrue(enNoTunNetworks.contains("Engine-only mode"))
        assertFalse(enNoTun.contains("TUN", ignoreCase = true))
        assertFalse(enNoTunNetworks.contains("TUN", ignoreCase = true))

        val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)
        val zhSettings = zhContext.getString(R.string.settings_vpn_mode_off_subtitle, 1080)
        val zhNoTun = zhContext.getString(R.string.fg_state_no_tun)
        val zhNoTunNetworks = zhContext.getString(R.string.fg_state_no_tun_networks, "office, home")
        assertTrue(zhSettings.contains("仅引擎运行"))
        assertTrue(zhNoTun.contains("仅引擎运行"))
        assertTrue(zhNoTunNetworks.contains("仅引擎运行"))
        assertFalse(zhNoTun.contains("TUN", ignoreCase = true))
        assertFalse(zhNoTunNetworks.contains("TUN", ignoreCase = true))

        listOf(
            R.string.vpn_alert_reason_permission_or_conflict,
            R.string.vpn_alert_reason_engine_attach_failed,
            R.string.vpn_alert_reason_unknown,
        ).forEach { resId ->
            assertNoRawTechnicalTokens(enContext.getString(resId))
            assertNoRawTechnicalTokens(zhContext.getString(resId))
        }
    }

    @Test
    fun ongoingNotificationDisplaysAllActiveNetworkNames() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val intent =
            Intent(app, EasyTierVpnService::class.java)
                .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, "home")
                .putStringArrayListExtra(
                    EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES,
                    arrayListOf("home", "office"),
                ).putExtra(EasyTierVpnService.EXTRA_IPV4, "10.144.144.1/24")
                .putStringArrayListExtra(EasyTierVpnService.EXTRA_PROXY_CIDRS, arrayListOf("10.144.144.0/24"))

        service.onStartCommand(intent, 0, 1)

        val fgNotification = shadowOf(service).lastForegroundNotification
        assertNotNull(fgNotification)
        assertEquals("easytier_vpn", fgNotification!!.channelId)
        val contentText =
            fgNotification.extras.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString()
                ?: fgNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals(app.getString(R.string.vpn_state_running, "home, office"), contentText)
        service.onDestroy()
    }

    @Test
    fun vpnControllerPassesAllActiveNetworkNamesAndRefreshesOnStop() =
        runBlocking {
            data class NotificationUpdateCall(
                val displayName: String,
                val activeNames: List<String>,
                val exitNodeLabel: String?,
            )

            val startedTunCalls = CopyOnWriteArrayList<Pair<TunSpec, List<String>>>()
            val notificationUpdates = CopyOnWriteArrayList<NotificationUpdateCall>()
            val netHome = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val netOffice = SavedNetwork(id = "n2", enabled = true, config = NetworkConfig(networkName = "office"))
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = true))
            val networksFlow = MutableStateFlow(listOf(netHome, netOffice))
            val fakeBridge =
                FakeNativeEngineBridge(
                    onCollectNetworkInfos = {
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
                              "routes": [],
                              "peers": []
                            },
                            "n2": {
                              "running": true,
                              "my_node_info": {
                                "virtual_ipv4": {
                                  "address": { "addr": 177246211 },
                                  "network_length": 24
                                }
                              },
                              "routes": [],
                              "peers": []
                            }
                          }
                        }
                        """.trimIndent()
                    },
                )
            val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
            val serviceActions =
                FakeVpnServiceActions(
                    onStartVpn = { _, spec, activeNetworkNames, _, _, _ ->
                        startedTunCalls.add(spec to activeNetworkNames)
                    },
                    onUpdateVpnNotification = { _, displayName, activeNetworkNames, activeExitNodeLabel, _, _ ->
                        notificationUpdates.add(
                            NotificationUpdateCall(displayName, activeNetworkNames, activeExitNodeLabel),
                        )
                    },
                )
            val connectivityBridge = FakeConnectivitySystemBridge()
            val sleepMonitor = FakeScreenSleepMonitor()
            val controller =
                VpnController(
                    context = app,
                    engine = engine,
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = Dispatchers.IO,
                    connectivityBridge = connectivityBridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                )

            try {
                controller.startService(listOf(netHome, netOffice))
                withTimeout(5_000) {
                    while (startedTunCalls.isEmpty()) {
                        delay(10)
                    }
                }
                assertEquals(listOf("home", "office"), startedTunCalls.last().second)

                // Stopping whichever network is NOT the active TUN owner refreshes active names via lightweight notification update
                val lastOwner = startedTunCalls.last().first.instanceName
                val nonOwner = if (lastOwner == netHome.id) netOffice else netHome
                val remainingName = if (lastOwner == netHome.id) "home" else "office"
                val tunStartsBeforeStop = startedTunCalls.size
                val updatesBeforeStop = notificationUpdates.size
                controller.stopNetwork(nonOwner)
                withTimeout(5_000) {
                    while (notificationUpdates.size <= updatesBeforeStop) {
                        delay(10)
                    }
                }
                assertEquals(listOf(remainingName), notificationUpdates.last().activeNames)
                assertEquals(tunStartsBeforeStop, startedTunCalls.size)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun exitNodeNotificationTextFormatsInEnglishAndChineseAndIsSilent() {
        val enContext = localizedContext(Locale.ENGLISH)
        val enText = enContext.getString(R.string.vpn_state_running_exit_node, "home, office", "tokyo-gw")
        assertEquals("Running · home, office · Exit node: tokyo-gw", enText)

        val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)
        val zhText = zhContext.getString(R.string.vpn_state_running_exit_node, "home, office", "tokyo-gw")
        assertEquals("运行中 · home, office · 出口节点：tokyo-gw", zhText)

        val notification =
            app.buildOngoingNotification(
                channelId = "easytier_vpn",
                text = enText,
                stopActionIntent = Intent(app, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_STOP),
            )
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notification.groupAlertBehavior)
    }

    @Test
    fun ongoingNotificationUpdatesExitNodeLabelInPlaceWithoutRecreatingTun() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val tunFd = pipe[0]
        val route = ClashRouteGenerator.parseNormalizedCidr("10.144.144.0/24")!!
        val spec =
            TunSpec(
                instanceName = "home",
                ipv4Cidr = "10.144.144.1/24",
                routes = listOf(route),
                magicDns = false,
                dnsZone = null,
                mtu = TunRoutePlanner.DEFAULT_MTU,
                displayName = "home",
            )
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
            val appliedNamesField =
                EasyTierVpnService::class.java.getDeclaredField("appliedActiveNetworkNames").apply { isAccessible = true }
            val appliedExitNodeField =
                EasyTierVpnService::class.java.getDeclaredField("appliedExitNodeLabel").apply { isAccessible = true }
            val applyJobField = EasyTierVpnService::class.java.getDeclaredField("applyJob").apply { isAccessible = true }

            vpnInterfaceField.set(service, tunFd)
            appliedSpecField.set(service, spec)
            appliedNamesField.set(service, listOf("home"))
            appliedExitNodeField.set(service, null)

            fun buildIntent(exitNodeLabel: String?): Intent =
                Intent(app, EasyTierVpnService::class.java)
                    .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, spec.instanceName)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, spec.displayName)
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                    .putExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL, exitNodeLabel)
                    .putExtra(EasyTierVpnService.EXTRA_IPV4, spec.ipv4Cidr)
                    .putExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES, EasyTierVpnService.packRoutes(spec.routes))
                    .putExtra(EasyTierVpnService.EXTRA_MTU, spec.mtu)

            service.onStartCommand(buildIntent("tokyo-gw"), 0, 1)
            val withExitNode = shadowOf(service).lastForegroundNotification
            assertNotNull(withExitNode)
            assertEquals(
                app.getString(R.string.vpn_state_running_exit_node, "home", "tokyo-gw"),
                withExitNode!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertSame(tunFd, vpnInterfaceField.get(service))
            assertNull(applyJobField.get(service))

            service.onStartCommand(buildIntent(null), 0, 2)
            val cleared = shadowOf(service).lastForegroundNotification
            assertNotNull(cleared)
            assertEquals(
                app.getString(R.string.vpn_state_running, "home"),
                cleared!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertSame(tunFd, vpnInterfaceField.get(service))
            assertNull(applyJobField.get(service))
        } finally {
            service.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }

    @Test
    fun vpnControllerResolvesActiveExitNodeAndClearsWhenOfflineOrDeselected() =
        runBlocking {
            data class TunStartCall(
                val spec: TunSpec,
                val activeNames: List<String>,
                val exitNodeLabel: String?,
            )

            data class NotificationEvent(
                val isTunStart: Boolean,
                val activeNames: List<String>,
                val exitNodeLabel: String?,
            )

            val calls = CopyOnWriteArrayList<TunStartCall>()
            val notificationEvents = CopyOnWriteArrayList<NotificationEvent>()
            val exitPeerIp = "10.144.144.5"
            val exitPeerAddr = ClashRouteGenerator.parseIpv4(exitPeerIp)!!
            val localAddr = ClashRouteGenerator.parseIpv4("10.144.144.2")!!
            val secondExitIp = "10.144.145.6"
            val secondExitAddr = ClashRouteGenerator.parseIpv4(secondExitIp)!!
            val secondLocalAddr = ClashRouteGenerator.parseIpv4("10.144.145.2")!!

            val netHome =
                SavedNetwork(
                    id = "n1",
                    enabled = true,
                    config = NetworkConfig(networkName = "home", exitNodes = listOf(exitPeerIp)),
                )
            val netOffice =
                SavedNetwork(
                    id = "n2",
                    enabled = true,
                    config = NetworkConfig(networkName = "office", exitNodes = listOf(secondExitIp)),
                )
            val netManual =
                SavedNetwork(
                    id = "n3",
                    enabled = true,
                    config =
                        NetworkConfig(
                            networkName = "manual",
                            exitNodes = listOf(exitPeerIp),
                            enableManualRoutes = true,
                            routes = listOf("10.200.0.0/16"),
                        ),
                )

            fun jsonInfos(
                n1RoutesJson: String,
                n2RoutesJson: String,
                n3RoutesJson: String,
            ): String =
                """
                {
                  "map": {
                    "n1": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [$n1RoutesJson],
                      "peers": []
                    },
                    "n2": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $secondLocalAddr }, "network_length": 24 }
                      },
                      "routes": [$n2RoutesJson],
                      "peers": []
                    },
                    "n3": {
                      "running": true,
                      "my_node_info": {
                        "virtual_ipv4": { "address": { "addr": $localAddr }, "network_length": 24 }
                      },
                      "routes": [$n3RoutesJson],
                      "peers": []
                    }
                  }
                }
                """.trimIndent()

            val activeN1Route =
                """
                {
                  "peer_id": 10,
                  "ipv4_addr": { "address": { "addr": $exitPeerAddr }, "network_length": 24 },
                  "proxy_cidrs": ["0.0.0.0/0"],
                  "hostname": "tokyo-gw"
                }
                """.trimIndent()
            val blankHostnameN2Route =
                """
                {
                  "peer_id": 20,
                  "ipv4_addr": { "address": { "addr": $secondExitAddr }, "network_length": 24 },
                  "proxy_cidrs": ["0.0.0.0/0"],
                  "hostname": "   "
                }
                """.trimIndent()
            val waitingN1Route =
                """
                {
                  "peer_id": 10,
                  "ipv4_addr": { "address": { "addr": $exitPeerAddr }, "network_length": 24 },
                  "proxy_cidrs": ["192.168.10.0/24"],
                  "hostname": "tokyo-gw"
                }
                """.trimIndent()

            val infosJson =
                AtomicReference(
                    jsonInfos(
                        n1RoutesJson = activeN1Route,
                        n2RoutesJson = blankHostnameN2Route,
                        n3RoutesJson = activeN1Route,
                    ),
                )

            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = true))
            val networksFlow = MutableStateFlow(listOf(netHome, netOffice, netManual))
            val fakeBridge = FakeNativeEngineBridge(onCollectNetworkInfos = { infosJson.get() })
            val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
            val serviceActions =
                FakeVpnServiceActions(
                    onStartVpn = { _, spec, activeNetworkNames, activeExitNodeLabel, _, _ ->
                        calls.add(TunStartCall(spec, activeNetworkNames, activeExitNodeLabel))
                        notificationEvents.add(NotificationEvent(true, activeNetworkNames, activeExitNodeLabel))
                    },
                    onUpdateVpnNotification = { _, _, activeNetworkNames, activeExitNodeLabel, _, _ ->
                        notificationEvents.add(NotificationEvent(false, activeNetworkNames, activeExitNodeLabel))
                    },
                )
            val connectivityBridge = FakeConnectivitySystemBridge()
            val sleepMonitor = FakeScreenSleepMonitor()
            val controller =
                VpnController(
                    context = app,
                    engine = engine,
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = Dispatchers.IO,
                    connectivityBridge = connectivityBridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                )

            try {
                // n1 has hostname "tokyo-gw", n2 has blank hostname -> IP fallback "10.144.145.6", n3 is overridden by manual routes
                controller.startService(listOf(netHome, netOffice, netManual))
                withTimeout(5_000) {
                    while (notificationEvents.none { it.exitNodeLabel == "10.144.145.6, tokyo-gw" }) {
                        delay(10)
                    }
                }
                assertEquals("10.144.145.6, tokyo-gw", notificationEvents.last().exitNodeLabel)

                // n2 peer goes offline and n1 peer stops advertising 0.0.0.0/0 -> exit node label clears to null
                infosJson.set(
                    jsonInfos(
                        n1RoutesJson = waitingN1Route,
                        n2RoutesJson = "",
                        n3RoutesJson = activeN1Route,
                    ),
                )
                engine.refreshStatusNow()
                withTimeout(5_000) {
                    while (notificationEvents.last().exitNodeLabel != null) {
                        delay(10)
                    }
                }
                assertNull(notificationEvents.last().exitNodeLabel)

                // n1 peer advertises 0.0.0.0/0 again -> label reappears as "tokyo-gw"
                infosJson.set(
                    jsonInfos(
                        n1RoutesJson = activeN1Route,
                        n2RoutesJson = "",
                        n3RoutesJson = activeN1Route,
                    ),
                )
                engine.refreshStatusNow()
                withTimeout(5_000) {
                    while (notificationEvents.last().exitNodeLabel != "tokyo-gw") {
                        delay(10)
                    }
                }
                assertEquals("tokyo-gw", notificationEvents.last().exitNodeLabel)

                // Deselecting exit node on n1 clears the label to null
                val netHomeNoExit = netHome.copy(config = netHome.config.copy(exitNodes = emptyList()))
                networksFlow.value = listOf(netHomeNoExit, netOffice, netManual)
                controller.startNetwork(netHomeNoExit)
                withTimeout(5_000) {
                    while (notificationEvents.last().exitNodeLabel != null) {
                        delay(10)
                    }
                }
                assertNull(notificationEvents.last().exitNodeLabel)
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun updateNotificationIntentCarriesOnlyDisplayMetadataAndShrinksPayload() {
        val routes =
            (1..250).map { i ->
                ClashRouteGenerator.parseNormalizedCidr("10.${i / 256}.${i % 256}.0/24")!!
            }
        val splitApps = (1..80).map { i -> "com.example.splitapp$i" }
        val spec =
            TunSpec(
                instanceName = "home",
                ipv4Cidr = "10.144.144.1/24",
                routes = routes,
                magicDns = true,
                dnsZone = "et.net",
                mtu = TunRoutePlanner.DEFAULT_MTU,
                splitTunnelMode = SplitTunnelMode.Exclude,
                splitTunnelApps = splitApps,
                displayName = "home",
            )

        // Drain any previously started services in ShadowApplication
        while (shadowOf(app).nextStartedService != null) {
            // no-op
        }

        EasyTierVpnService.start(
            context = app,
            spec = spec,
            activeNetworkNames = listOf("home", "office"),
            exitNodeLabel = "tokyo-gw",
        )
        val fullStartIntent = shadowOf(app).nextStartedService
        assertNotNull(fullStartIntent)

        EasyTierVpnService.updateNotification(
            context = app,
            displayName = spec.displayName,
            activeNetworkNames = listOf("home", "office"),
            exitNodeLabel = "tokyo-gw",
        )
        val lightweightIntent = shadowOf(app).nextStartedService
        assertNotNull(lightweightIntent)

        assertEquals(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION, lightweightIntent!!.action)
        assertEquals("home", lightweightIntent.getStringExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME))
        assertEquals(
            arrayListOf("home", "office"),
            lightweightIntent.getStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES),
        )
        assertEquals("tokyo-gw", lightweightIntent.getStringExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_PROXY_CIDRS))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_SPLIT_TUNNEL_APPS))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_SPLIT_TUNNEL_MODE))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_IPV4))
        assertFalse(lightweightIntent.hasExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME))

        val fullBytes = parcelByteSize(fullStartIntent!!)
        val lightweightBytes = parcelByteSize(lightweightIntent)
        assertTrue(
            "Expected lightweight notification intent ($lightweightBytes B) to be much smaller than full start intent ($fullBytes B)",
            lightweightBytes * 4 < fullBytes,
        )
    }

    @Test
    fun legacyCidrStartPopulatesSharedExtrasProxyCidrsAndNormalizesLabels() {
        while (shadowOf(app).nextStartedService != null) {
            // no-op
        }

        EasyTierVpnService.start(
            context = app,
            instanceName = "inst-home",
            ipv4Cidr = "10.144.144.1/24",
            proxyCidrs = listOf("192.168.1.0/24", "172.16.0.0/16"),
            magicDns = true,
            dnsZone = "et.net",
            mtu = 1420,
            splitTunnelMode = SplitTunnelMode.Exclude,
            splitTunnelApps = listOf("com.example.a", "com.example.b"),
            displayName = "Home",
            activeNetworkNames = listOf("  Home  ", "", "Office", "Home", "   "),
            exitNodeLabel = "  tokyo-gw  ",
        )

        val intent = shadowOf(app).nextStartedService
        assertNotNull(intent)
        assertEquals("inst-home", intent!!.getStringExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME))
        assertEquals("Home", intent.getStringExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME))
        assertEquals(
            arrayListOf("Home", "Office"),
            intent.getStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES),
        )
        assertEquals("tokyo-gw", intent.getStringExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL))
        assertEquals("10.144.144.1/24", intent.getStringExtra(EasyTierVpnService.EXTRA_IPV4))
        assertEquals(true, intent.getBooleanExtra(EasyTierVpnService.EXTRA_MAGIC_DNS, false))
        assertEquals("et.net", intent.getStringExtra(EasyTierVpnService.EXTRA_DNS_ZONE))
        assertEquals(1420, intent.getIntExtra(EasyTierVpnService.EXTRA_MTU, -1))
        assertEquals(
            SplitTunnelMode.Exclude.wireValue,
            intent.getStringExtra(EasyTierVpnService.EXTRA_SPLIT_TUNNEL_MODE),
        )
        assertEquals(
            arrayListOf("com.example.a", "com.example.b"),
            intent.getStringArrayListExtra(EasyTierVpnService.EXTRA_SPLIT_TUNNEL_APPS),
        )
        assertEquals(
            arrayListOf("192.168.1.0/24", "172.16.0.0/16"),
            intent.getStringArrayListExtra(EasyTierVpnService.EXTRA_PROXY_CIDRS),
        )
        assertFalse(intent.hasExtra(EasyTierVpnService.EXTRA_PACKED_ROUTES))
        assertFalse(intent.hasExtra(EasyTierVpnService.EXTRA_SESSION_START_MS))
        assertFalse(intent.hasExtra(EasyTierVpnService.EXTRA_TRAFFIC_SUMMARY))
        assertEquals(
            listOf(
                ClashRouteGenerator.parseNormalizedCidr("192.168.1.0/24")!!,
                ClashRouteGenerator.parseNormalizedCidr("172.16.0.0/16")!!,
            ),
            EasyTierVpnService.extractRoutesFromIntent(intent),
        )

        EasyTierVpnService.start(
            context = app,
            instanceName = "inst-fallback",
            ipv4Cidr = "10.144.144.2/24",
            proxyCidrs = emptyList(),
            displayName = "Fallback",
            activeNetworkNames = listOf("   ", ""),
            exitNodeLabel = "   ",
        )

        val fallbackIntent = shadowOf(app).nextStartedService
        assertNotNull(fallbackIntent)
        assertEquals(
            arrayListOf("Fallback"),
            fallbackIntent!!.getStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES),
        )
        assertNull(fallbackIntent.getStringExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL))
    }

    @Test
    fun actionUpdateNotificationUpdatesTextInPlaceWithoutRoutesOrRecreatingTun() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val tunFd = pipe[0]
        val route = ClashRouteGenerator.parseNormalizedCidr("10.144.144.0/24")!!
        val spec =
            TunSpec(
                instanceName = "home",
                ipv4Cidr = "10.144.144.1/24",
                routes = listOf(route),
                magicDns = false,
                dnsZone = null,
                mtu = TunRoutePlanner.DEFAULT_MTU,
                displayName = "home",
            )
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
            val appliedNamesField =
                EasyTierVpnService::class.java.getDeclaredField("appliedActiveNetworkNames").apply { isAccessible = true }
            val appliedExitNodeField =
                EasyTierVpnService::class.java.getDeclaredField("appliedExitNodeLabel").apply { isAccessible = true }
            val applyJobField = EasyTierVpnService::class.java.getDeclaredField("applyJob").apply { isAccessible = true }

            vpnInterfaceField.set(service, tunFd)
            appliedSpecField.set(service, spec)
            appliedNamesField.set(service, listOf("home"))
            appliedExitNodeField.set(service, null)

            val updateIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .setAction(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, "home")
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home", "office"))
                    .putExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL, "tokyo-gw")

            val result = service.onStartCommand(updateIntent, 0, 1)
            assertEquals(Service.START_STICKY, result)
            assertFalse(shadowOf(service).isStoppedBySelf)
            val updated = shadowOf(service).lastForegroundNotification
            assertNotNull(updated)
            assertEquals(
                app.getString(R.string.vpn_state_running_exit_node, "home, office", "tokyo-gw"),
                updated!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertSame(tunFd, vpnInterfaceField.get(service))
            assertNull(applyJobField.get(service))
            assertEquals(listOf("home", "office"), appliedNamesField.get(service))
            assertEquals("tokyo-gw", appliedExitNodeField.get(service))
        } finally {
            service.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }

    @Test
    fun actionUpdateNotificationAfterStopOrWithoutTunEntersForegroundAndStopsSelf() {
        val updateIntent =
            Intent(app, EasyTierVpnService::class.java)
                .setAction(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION)
                .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, "home")
                .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                .putExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL, "tokyo-gw")

        // Case 1: arrives before vpnInterface is established and with no active applyJob
        val idleService = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        try {
            val res = idleService.onStartCommand(updateIntent, 0, 1)
            assertEquals(Service.START_NOT_STICKY, res)
            assertNotNull(shadowOf(idleService).lastForegroundNotification)
            assertTrue(shadowOf(idleService).isStoppedBySelf)
        } finally {
            idleService.onDestroy()
        }

        // Case 2: arrives after stopVpn()
        val stoppedService = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        try {
            stoppedService.stopVpn()
            val res = stoppedService.onStartCommand(updateIntent, 0, 2)
            assertEquals(Service.START_NOT_STICKY, res)
            assertNotNull(shadowOf(stoppedService).lastForegroundNotification)
            assertTrue(shadowOf(stoppedService).isStoppedBySelf)
        } finally {
            stoppedService.onDestroy()
        }
    }

    @Test
    fun actionUpdateNotificationDuringActiveApplyJobRecordsLatestLabelsWithoutStopping() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val inFlightJob = Job()
        try {
            val applyJobField = EasyTierVpnService::class.java.getDeclaredField("applyJob").apply { isAccessible = true }
            val appliedNamesField =
                EasyTierVpnService::class.java.getDeclaredField("appliedActiveNetworkNames").apply { isAccessible = true }
            val appliedExitNodeField =
                EasyTierVpnService::class.java.getDeclaredField("appliedExitNodeLabel").apply { isAccessible = true }
            val versionField =
                EasyTierVpnService::class.java.getDeclaredField("notificationMetadataVersion").apply { isAccessible = true }

            applyJobField.set(service, inFlightJob)
            val versionBefore = versionField.getLong(service)

            val updateIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .setAction(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, "home")
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home", "office"))
                    .putExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL, "tokyo-gw")

            val res = service.onStartCommand(updateIntent, 0, 1)
            assertEquals(Service.START_STICKY, res)
            assertFalse(shadowOf(service).isStoppedBySelf)
            val notification = shadowOf(service).lastForegroundNotification
            assertNotNull(notification)
            assertEquals(
                app.getString(R.string.vpn_state_running_exit_node, "home, office", "tokyo-gw"),
                notification!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertEquals(listOf("home", "office"), appliedNamesField.get(service))
            assertEquals("tokyo-gw", appliedExitNodeField.get(service))
            assertTrue(versionField.getLong(service) > versionBefore)
        } finally {
            inFlightJob.cancel()
            service.onDestroy()
        }
    }

    @Test
    fun buildOngoingNotificationAttachesBigTextStyleForLongMultiNetworkLabels() {
        val longText =
            app.getString(
                R.string.vpn_state_running_exit_node,
                "office-mesh, home-mesh, staging-mesh",
                "tokyo-gw-01, " + app.getString(R.string.vpn_state_exit_node_hosting_label, "home-mesh"),
            )
        val notification =
            app.buildOngoingNotification(
                channelId = "easytier_vpn",
                text = longText,
                stopActionIntent = Intent(app, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_STOP),
            )

        assertEquals(longText, notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals(longText, notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
    }

    @Test
    fun vpnControllerReportsLocalHostingInTunAndNoTunNotificationsAndForegroundServiceRecovery() =
        runBlocking {
            val hostingNet =
                SavedNetwork(
                    id = "n-host",
                    enabled = true,
                    config = NetworkConfig(networkName = "home", enableExitNode = true),
                )
            val remoteNet =
                SavedNetwork(
                    id = "n-remote",
                    enabled = true,
                    config = NetworkConfig(networkName = "office", exitNodes = listOf("10.144.144.5")),
                )
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = false))
            val networksFlow = MutableStateFlow(listOf(hostingNet, remoteNet))
            val fgTexts = CopyOnWriteArrayList<String>()
            val fakeBridge =
                FakeNativeEngineBridge(
                    onCollectNetworkInfos = {
                        """
                        {
                          "map": {
                            "n-host": {
                              "running": true,
                              "my_node_info": {
                                "virtual_ipv4": {
                                  "address": { "addr": 177246210 },
                                  "network_length": 24
                                }
                              },
                              "routes": [],
                              "peers": []
                            },
                            "n-remote": {
                              "running": true,
                              "my_node_info": {
                                "virtual_ipv4": {
                                  "address": { "addr": 177246211 },
                                  "network_length": 24
                                }
                              },
                              "routes": [
                                {
                                  "peer_id": 7,
                                  "ipv4_addr": {
                                    "address": { "addr": 177246213 },
                                    "network_length": 24
                                  },
                                  "hostname": "tokyo-gw",
                                  "proxy_cidrs": ["0.0.0.0/0"]
                                }
                              ],
                              "peers": []
                            }
                          }
                        }
                        """.trimIndent()
                    },
                )
            val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
            val serviceActions =
                FakeVpnServiceActions(
                    onStartForeground = { _, text, _ ->
                        fgTexts.add(text)
                    },
                )
            val connectivityBridge = FakeConnectivitySystemBridge()
            val sleepMonitor = FakeScreenSleepMonitor()
            val controller =
                VpnController(
                    context = app,
                    engine = engine,
                    settingsFlow = settingsFlow,
                    networksFlow = networksFlow,
                    setServiceDesiredRunning = {},
                    ioDispatcher = Dispatchers.IO,
                    connectivityBridge = connectivityBridge,
                    sleepMonitorFactory = { _, _ -> sleepMonitor },
                    serviceActions = serviceActions,
                )

            try {
                assertTrue(controller.startService(listOf(hostingNet, remoteNet)).isSuccess)
                withTimeout(5_000L) {
                    while (controller.resolveHostingExitNodeDisplayNames().isEmpty()) {
                        delay(20L)
                    }
                }
                assertEquals(listOf("home"), controller.resolveHostingExitNodeDisplayNames())

                val expectedHostingLabel = app.getString(R.string.vpn_state_exit_node_hosting_label, "home")
                withTimeout(5_000L) {
                    while (controller.resolveActiveExitNodeLabel() != "tokyo-gw, $expectedHostingLabel") {
                        delay(20L)
                    }
                }
                assertEquals("tokyo-gw, $expectedHostingLabel", controller.resolveActiveExitNodeLabel())

                val expectedNoTunHosting =
                    app.getString(R.string.fg_state_no_tun_networks_hosting, "home, office", "home")
                assertEquals(expectedNoTunHosting, controller.currentNoTunNotificationText())

                withTimeout(5_000L) {
                    while (fgTexts.none { it == expectedNoTunHosting }) {
                        delay(20L)
                    }
                }

                // Verify EasyTierVpnService.formatRunningNotificationText formats local hosting label
                val vpnService = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
                try {
                    val formatted =
                        vpnService.formatRunningNotificationText(
                            activeNetworkNames = listOf("home"),
                            fallbackInstanceName = "home",
                            exitNodeLabel = expectedHostingLabel,
                        )
                    assertEquals(
                        app.getString(R.string.vpn_state_running_exit_node, "home", expectedHostingLabel),
                        formatted,
                    )
                } finally {
                    vpnService.onDestroy()
                }

                // Verify no-TUN hosting strings avoid raw TUN tokens in both locales
                val enContext = localizedContext(Locale.ENGLISH)
                val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)
                listOf(
                    enContext.getString(R.string.fg_state_no_tun_hosting, "home"),
                    enContext.getString(R.string.fg_state_no_tun_networks_hosting, "home, office", "home"),
                    zhContext.getString(R.string.fg_state_no_tun_hosting, "home"),
                    zhContext.getString(R.string.fg_state_no_tun_networks_hosting, "home, office", "home"),
                ).forEach { assertNoRawTechnicalTokens(it) }
            } finally {
                controller.shutdown()
            }
        }

    @Test
    fun onRevokePostsLocalizedAlertTargetingTrampolineWhenNotificationsEnabled() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        try {
            service.onRevoke()

            val alert = shadowOf(notificationManager).getNotification(VpnAlertNotifications.PERMISSION_NOTIFICATION_ID)
            assertNotNull(alert)
            assertEquals(VpnAlertNotifications.CHANNEL_ALERT_ID, alert!!.channelId)

            val expectedTitle = app.getString(R.string.vpn_revoked_alert_title)
            val expectedText = app.getString(R.string.vpn_revoked_alert_text)
            assertEquals(expectedTitle, alert.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals(expectedText, alert.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(expectedText, alert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
            val targetIntent = shadowOf(alert.contentIntent).savedIntent
            assertEquals(VpnGrantTrampolineActivity::class.java.name, targetIntent.component?.className)

            val enContext = localizedContext(Locale.ENGLISH)
            val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)
            listOf(
                enContext.getString(R.string.vpn_revoked_alert_title),
                enContext.getString(R.string.vpn_revoked_alert_text),
                zhContext.getString(R.string.vpn_revoked_alert_title),
                zhContext.getString(R.string.vpn_revoked_alert_text),
            ).forEach { assertNoRawTechnicalTokens(it) }
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun onRevokeAndFailureAlertLogWarningWithoutThrowingWhenNotificationsDisabled() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        try {
            service.onRevoke()
            service.postFailureNotification(IllegalStateException("raw establish failure"))

            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
            val warnLogs =
                app.container.diagnosticLogStore.entries.value.filter {
                    it.level == DiagnosticLogLevel.WARN && it.tag == "EasyTierVpnService"
                }
            assertTrue(
                "Expected warning logs when notifications are disabled, got: $warnLogs",
                warnLogs.count { it.message.contains("通知权限未授予") } >= 2,
            )
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun onRevokeDeduplicatesOverlappingPermissionAlertsWithinWindow() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        try {
            val firstTitle = "existing-permission-alert"
            assertTrue(
                VpnAlertNotifications.postPermissionAlert(
                    context = app,
                    title = firstTitle,
                    message = "existing-message",
                ),
            )
            notificationManager.cancelAll()

            service.onRevoke()

            assertNull(shadowOf(notificationManager).getNotification(VpnAlertNotifications.PERMISSION_NOTIFICATION_ID))
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun foregroundServiceNullTextFallbackUsesBigTextStyle() {
        val fgService = Robolectric.buildService(EasyTierForegroundService::class.java).create().get()
        try {
            val intent = Intent(app, EasyTierForegroundService::class.java)
            fgService.onStartCommand(intent, 0, 1)
            val notification = shadowOf(fgService).lastForegroundNotification
            assertNotNull(notification)
            val text = notification!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val bigText = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            assertNotNull(text)
            assertEquals(text, bigText)
        } finally {
            fgService.onDestroy()
        }
    }

    @Test
    fun buildOngoingNotificationSetsChronometerAndReconnectActionOnlyWhenRequested() {
        val startMs = 1_700_000_123_000L
        val withExtras =
            app.buildOngoingNotification(
                channelId = "easytier_vpn",
                text = "Running · home\n↓ 1.0 MB  ↑ 512.0 KB",
                stopActionIntent = Intent(app, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_STOP),
                sessionStartWallClockMs = startMs,
                reconnectActionIntent = Intent(app, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_RECONNECT),
            )
        assertTrue(withExtras.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
        assertEquals(startMs, withExtras.`when`)
        assertEquals(2, withExtras.actions.size)
        assertEquals(app.getString(R.string.vpn_action_reconnect), withExtras.actions[0].title?.toString())
        assertEquals(EasyTierVpnService.ACTION_RECONNECT, shadowOf(withExtras.actions[0].actionIntent).savedIntent.action)
        assertEquals(app.getString(R.string.vpn_action_stop), withExtras.actions[1].title?.toString())
        assertEquals(EasyTierVpnService.ACTION_STOP, shadowOf(withExtras.actions[1].actionIntent).savedIntent.action)

        val defaultNotification =
            app.buildOngoingNotification(
                channelId = "easytier_vpn",
                text = app.getString(R.string.vpn_state_starting),
                stopActionIntent = Intent(app, EasyTierVpnService::class.java).setAction(EasyTierVpnService.ACTION_STOP),
            )
        assertFalse(defaultNotification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
        assertEquals(1, defaultNotification.actions.size)
        assertEquals(app.getString(R.string.vpn_action_stop), defaultNotification.actions[0].title?.toString())
    }

    @Test
    fun ongoingVpnNotificationPreservesChronometerTimestampAcrossUpdatesAndHandlesReconnect() {
        val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
        val pipe = ParcelFileDescriptor.createPipe()
        val tunFd = pipe[0]
        val route = ClashRouteGenerator.parseNormalizedCidr("10.144.144.0/24")!!
        val spec =
            TunSpec(
                instanceName = "home",
                ipv4Cidr = "10.144.144.1/24",
                routes = listOf(route),
                magicDns = false,
                dnsZone = null,
                mtu = TunRoutePlanner.DEFAULT_MTU,
                displayName = "home",
            )
        val startMs = 1_700_000_500_000L
        try {
            val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
            val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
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
                    .putExtra(EasyTierVpnService.EXTRA_TRAFFIC_SUMMARY, "↓ 1.5 MB  ↑ 512.0 KB")

            service.onStartCommand(initialIntent, 0, 1)
            val initialNotification = shadowOf(service).lastForegroundNotification
            assertNotNull(initialNotification)
            assertTrue(initialNotification!!.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(startMs, initialNotification.`when`)
            assertEquals(2, initialNotification.actions.size)
            assertEquals(
                "${app.getString(R.string.vpn_state_running, "home")}\n↓ 1.5 MB  ↑ 512.0 KB",
                initialNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )

            // Updating notification without EXTRA_SESSION_START_MS preserves original chronometer timestamp
            val updateIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .setAction(EasyTierVpnService.ACTION_UPDATE_NOTIFICATION)
                    .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, "home")
                    .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                    .putExtra(EasyTierVpnService.EXTRA_EXIT_NODE_LABEL, "tokyo-gw")
                    .putExtra(EasyTierVpnService.EXTRA_TRAFFIC_SUMMARY, "↓ 2.0 MB  ↑ 1.0 MB")

            service.onStartCommand(updateIntent, 0, 2)
            val updatedNotification = shadowOf(service).lastForegroundNotification
            assertNotNull(updatedNotification)
            assertTrue(updatedNotification!!.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(startMs, updatedNotification.`when`)
            assertEquals(
                "${app.getString(R.string.vpn_state_running_exit_node, "home", "tokyo-gw")}\n↓ 2.0 MB  ↑ 1.0 MB",
                updatedNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )

            // ACTION_RECONNECT transitions to reconnecting status without chronometer or reconnect action
            val reconnectIntent =
                Intent(app, EasyTierVpnService::class.java)
                    .setAction(EasyTierVpnService.ACTION_RECONNECT)
            assertEquals(Service.START_STICKY, service.onStartCommand(reconnectIntent, 0, 3))
            val reconnectingNotification = shadowOf(service).lastForegroundNotification
            assertNotNull(reconnectingNotification)
            assertEquals(
                app.getString(R.string.vpn_state_reconnecting),
                reconnectingNotification!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertFalse(reconnectingNotification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(1, reconnectingNotification.actions.size)
        } finally {
            service.onDestroy()
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }

    @Test
    fun foregroundServiceNotificationSupportsChronometerTrafficAndReconnectAction() {
        val fgService = Robolectric.buildService(EasyTierForegroundService::class.java).create().get()
        val startMs = 1_700_000_900_000L
        try {
            val runningIntent =
                Intent(app, EasyTierForegroundService::class.java)
                    .putExtra("extra_text", app.getString(R.string.fg_state_no_tun_networks, "home"))
                    .putExtra(EasyTierForegroundService.EXTRA_SESSION_START_MS, startMs)
                    .putExtra(EasyTierForegroundService.EXTRA_TRAFFIC_SUMMARY, "↓ 3.0 MB  ↑ 256.0 KB")
            fgService.onStartCommand(runningIntent, 0, 1)

            val runningNotification = shadowOf(fgService).lastForegroundNotification
            assertNotNull(runningNotification)
            assertTrue(runningNotification!!.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(startMs, runningNotification.`when`)
            assertEquals(2, runningNotification.actions.size)
            assertEquals(
                EasyTierForegroundService.ACTION_RECONNECT,
                shadowOf(runningNotification.actions[0].actionIntent).savedIntent.action,
            )
            assertEquals(
                "${app.getString(R.string.fg_state_no_tun_networks, "home")}\n↓ 3.0 MB  ↑ 256.0 KB",
                runningNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )

            // Sleeping notification omits chronometer and reconnect action
            val sleepIntent =
                Intent(app, EasyTierForegroundService::class.java)
                    .putExtra("extra_text", app.getString(R.string.fg_state_sleeping))
            fgService.onStartCommand(sleepIntent, 0, 2)
            val sleepNotification = shadowOf(fgService).lastForegroundNotification
            assertNotNull(sleepNotification)
            assertFalse(sleepNotification!!.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(1, sleepNotification.actions.size)

            // ACTION_RECONNECT shows reconnecting text without chronometer
            val reconnectIntent =
                Intent(app, EasyTierForegroundService::class.java)
                    .setAction(EasyTierForegroundService.ACTION_RECONNECT)
            assertEquals(Service.START_STICKY, fgService.onStartCommand(reconnectIntent, 0, 3))
            val reconnectingNotification = shadowOf(fgService).lastForegroundNotification
            assertNotNull(reconnectingNotification)
            assertEquals(
                app.getString(R.string.vpn_state_reconnecting),
                reconnectingNotification!!.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
            assertFalse(reconnectingNotification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            assertEquals(1, reconnectingNotification.actions.size)
        } finally {
            fgService.onDestroy()
        }
    }

    @Test
    fun engineTrafficSummaryThrottlesToFiveSecondsSkipsZeroAndSuppressesWhenScreenOff() =
        runBlocking {
            val clock = AtomicLong(10_000L)
            val engine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge = FakeNativeEngineBridge(),
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { clock.get() },
                )
            try {
                val net = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
                engine.start(net, "instance_name = \"n1\"")

                fun infoWithBytes(
                    rx: Long,
                    tx: Long,
                ): Map<String, NetworkInstanceRunningInfo> =
                    mapOf(
                        "n1" to
                            NetworkInstanceRunningInfo(
                                running = true,
                                peers =
                                    listOf(
                                        PeerInfo(
                                            peerId = 1L,
                                            conns =
                                                listOf(
                                                    PeerConnInfo(
                                                        stats = PeerConnStats(rxBytes = rx.toString(), txBytes = tx.toString()),
                                                    ),
                                                ),
                                        ),
                                    ),
                            ),
                    )

                // Zero traffic is skipped
                engine.applyPolledInfos(infoWithBytes(0L, 0L), nowElapsed = 10_000L)
                assertNull(engine.notificationTrafficSummary.value)

                // First non-zero screen-on sample emits immediately
                engine.applyPolledInfos(infoWithBytes(2048L, 1024L), nowElapsed = 10_000L)
                assertEquals("↓ 2.0 KB  ↑ 1.0 KB", engine.notificationTrafficSummary.value)

                // Within 5s throttle window -> suppressed
                engine.applyPolledInfos(infoWithBytes(4096L, 2048L), nowElapsed = 13_000L)
                assertEquals("↓ 2.0 KB  ↑ 1.0 KB", engine.notificationTrafficSummary.value)

                // After 5s -> updates
                engine.applyPolledInfos(infoWithBytes(4096L, 2048L), nowElapsed = 15_000L)
                assertEquals("↓ 4.0 KB  ↑ 2.0 KB", engine.notificationTrafficSummary.value)

                // Screen off -> suppressed even after 10s
                engine.setScreenInteractive(false)
                engine.applyPolledInfos(infoWithBytes(8192L, 4096L), nowElapsed = 25_000L)
                assertEquals("↓ 4.0 KB  ↑ 2.0 KB", engine.notificationTrafficSummary.value)

                // Screen back on -> updates
                engine.setScreenInteractive(true)
                engine.applyPolledInfos(infoWithBytes(8192L, 4096L), nowElapsed = 26_000L)
                assertEquals("↓ 8.0 KB  ↑ 4.0 KB", engine.notificationTrafficSummary.value)
            } finally {
                engine.shutdown()
            }
        }

    @Test
    fun vpnControllerReconnectRunningNetworksRestartsWithoutClearingDesiredRunningAndResetsChronometer() =
        runBlocking {
            val net = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = false))
            val networksSource = FakeNetworksSource(listOf(net))
            val wallClock = AtomicLong(1_700_000_000_000L)
            val platform = FakePlatformBridge(wallClockMs = wallClock)
            val fakeBridge =
                FakeNativeEngineBridge(
                    onCollectNetworkInfos = {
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
                              "routes": [],
                              "peers": []
                            }
                          }
                        }
                        """.trimIndent()
                    },
                )
            val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
            val connectivityMonitor = FakeConnectivityMonitor(initialOnline = true)
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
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
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running) {
                        delay(10L)
                    }
                }
                assertEquals(1_700_000_000_000L, controller.currentSessionStartWallClockMs())
                assertTrue(settingsSource.state.value.serviceDesiredRunning)
                val runsBeforeReconnect = fakeBridge.runCalls.get()

                wallClock.set(1_700_000_060_000L)
                val outcome = controller.reconnectRunningNetworks()
                assertEquals(ReconnectOutcome.Reconnected, outcome)
                assertTrue(
                    "Expected reconnect to restart engine instance",
                    fakeBridge.runCalls.get() > runsBeforeReconnect,
                )
                assertTrue(settingsSource.state.value.serviceDesiredRunning)
                assertEquals(1_700_000_060_000L, controller.currentSessionStartWallClockMs())
            } finally {
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun vpnServiceReconnectOutcomesRestoreNotificationOrStopCleanly() =
        runBlocking {
            val service = Robolectric.buildService(EasyTierVpnService::class.java).create().get()
            val pipe = ParcelFileDescriptor.createPipe()
            val startMs = 1_700_000_500_000L
            val net = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = true))
            val networksSource = FakeNetworksSource(listOf(net))
            val platform = FakePlatformBridge()
            val engine = EasyTierEngine(appContext = app, nativeBridge = FakeNativeEngineBridge(), ioDispatcher = Dispatchers.IO)
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor(initialOnline = true) },
                    screenSleepMonitorFactory = { _ -> FakeScreenSleepMonitor(initialInteractive = true) },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = app.packageName,
                )
            try {
                controller.startService(listOf(net))
                withTimeout(5_000L) {
                    while (!controller.serviceRunning.value) {
                        delay(10L)
                    }
                }
                val spec =
                    TunSpec(
                        instanceName = "n1",
                        ipv4Cidr = "10.144.144.1/24",
                        routes = emptyList(),
                        magicDns = false,
                        dnsZone = null,
                        mtu = TunRoutePlanner.DEFAULT_MTU,
                        splitTunnelMode = SplitTunnelMode.Off,
                        splitTunnelApps = emptyList(),
                        displayName = "home",
                    )
                val vpnInterfaceField = EasyTierVpnService::class.java.getDeclaredField("vpnInterface").apply { isAccessible = true }
                val appliedSpecField = EasyTierVpnService::class.java.getDeclaredField("appliedSpec").apply { isAccessible = true }
                vpnInterfaceField.set(service, pipe[0])
                appliedSpecField.set(service, spec)
                service.vpnControllerProvider = { controller }

                val initialIntent =
                    Intent(app, EasyTierVpnService::class.java)
                        .putExtra(EasyTierVpnService.EXTRA_INSTANCE_NAME, spec.instanceName)
                        .putExtra(EasyTierVpnService.EXTRA_DISPLAY_NAME, spec.displayName)
                        .putStringArrayListExtra(EasyTierVpnService.EXTRA_ACTIVE_NETWORK_NAMES, arrayListOf("home"))
                        .putExtra(EasyTierVpnService.EXTRA_IPV4, spec.ipv4Cidr)
                        .putExtra(EasyTierVpnService.EXTRA_MTU, spec.mtu)
                        .putExtra(EasyTierVpnService.EXTRA_SESSION_START_MS, startMs)
                service.onStartCommand(initialIntent, 0, 1)

                val reconnectIntent =
                    Intent(app, EasyTierVpnService::class.java)
                        .setAction(EasyTierVpnService.ACTION_RECONNECT)

                // 1. Duplicate tap while reconnectJob is active does not cancel job or lose session timestamp on AlreadyInFlight
                val runnerEntered = CompletableDeferred<Unit>()
                val inFlightGate = CompletableDeferred<ReconnectOutcome>()
                val runnerCalls = AtomicInteger(0)
                service.reconnectRunner = {
                    runnerCalls.incrementAndGet()
                    runnerEntered.complete(Unit)
                    inFlightGate.await()
                }
                assertEquals(Service.START_STICKY, service.onStartCommand(reconnectIntent, 0, 2))
                withTimeout(5_000L) { runnerEntered.await() }
                assertEquals(Service.START_STICKY, service.onStartCommand(reconnectIntent, 0, 3))
                assertEquals(1, runnerCalls.get())
                inFlightGate.complete(ReconnectOutcome.AlreadyInFlight)
                withTimeout(5_000L) {
                    while (
                        shadowOf(service)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() == app.getString(R.string.vpn_state_reconnecting)
                    ) {
                        delay(10L)
                    }
                }
                val afterAlreadyInFlight = shadowOf(service).lastForegroundNotification!!
                assertEquals(
                    app.getString(R.string.vpn_state_running, "home"),
                    afterAlreadyInFlight.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                )
                assertEquals(2, afterAlreadyInFlight.actions.size)
                assertEquals(startMs, afterAlreadyInFlight.`when`)

                // 2. Failed outcome shows reconnect-failed copy with Reconnect action restored
                service.reconnectRunner = { ReconnectOutcome.Failed }
                service.onStartCommand(reconnectIntent, 0, 4)
                withTimeout(5_000L) {
                    while (
                        shadowOf(service)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.vpn_state_reconnect_failed)
                    ) {
                        delay(10L)
                    }
                }
                val failedNotification = shadowOf(service).lastForegroundNotification!!
                assertEquals(2, failedNotification.actions.size)
                assertEquals(
                    EasyTierVpnService.ACTION_RECONNECT,
                    shadowOf(failedNotification.actions[0].actionIntent).savedIntent.action,
                )

                // 3. Thrown exception also shows reconnect-failed copy with Reconnect action restored
                service.reconnectRunner = { error("boom") }
                service.onStartCommand(reconnectIntent, 0, 5)
                withTimeout(5_000L) {
                    while (
                        shadowOf(service)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.vpn_state_reconnect_failed)
                    ) {
                        delay(10L)
                    }
                }
                assertEquals(2, shadowOf(service).lastForegroundNotification!!.actions.size)

                // 4. NoRunningNetworks while active restores running notification with Reconnect action
                service.reconnectRunner = { ReconnectOutcome.NoRunningNetworks }
                service.onStartCommand(reconnectIntent, 0, 6)
                withTimeout(5_000L) {
                    while (
                        shadowOf(service)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.vpn_state_running, "home")
                    ) {
                        delay(10L)
                    }
                }
                assertEquals(2, shadowOf(service).lastForegroundNotification!!.actions.size)

                // 5. Inactive service stops cleanly on SkippedInactiveOrSleeping
                controller.stopService()
                withTimeout(5_000L) {
                    while (controller.serviceRunning.value) {
                        delay(10L)
                    }
                }
                service.reconnectRunner = { ReconnectOutcome.SkippedInactiveOrSleeping }
                service.onStartCommand(reconnectIntent, 0, 7)
                withTimeout(5_000L) {
                    while (!shadowOf(service).isStoppedBySelf) {
                        delay(10L)
                    }
                }
                assertTrue(shadowOf(service).isStoppedBySelf)
            } finally {
                service.onDestroy()
                controller.shutdown()
                engine.shutdown()
                runCatching { pipe[0].close() }
                runCatching { pipe[1].close() }
            }
        }

    @Test
    fun foregroundServiceReconnectOutcomesRestoreNotificationOrStopCleanly() =
        runBlocking {
            val fgService = Robolectric.buildService(EasyTierForegroundService::class.java).create().get()
            val net = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val settingsSource = FakeSettingsSource(AppSettings(enableVpn = false, idleSleepMinutes = 1))
            val networksSource = FakeNetworksSource(listOf(net))
            val wallClock = AtomicLong(1_700_000_900_000L)
            val elapsedClock = AtomicLong(1_000L)
            val platform = FakePlatformBridge(wallClockMs = wallClock, elapsedMs = elapsedClock)
            val sleepMonitor = FakeScreenSleepMonitor(initialInteractive = true)
            val engine =
                EasyTierEngine(
                    appContext = app,
                    nativeBridge = FakeNativeEngineBridge(),
                    ioDispatcher = Dispatchers.IO,
                    clockMs = { elapsedClock.get() },
                )
            val controller =
                VpnController(
                    engine = engine,
                    settingsSource = settingsSource,
                    networksSource = networksSource,
                    platform = platform,
                    connectivityMonitorFactory = { _, _ -> FakeConnectivityMonitor(initialOnline = true) },
                    screenSleepMonitorFactory = { _ -> sleepMonitor },
                    dispatcher = Dispatchers.IO,
                    selfPackageName = app.packageName,
                )
            try {
                controller.startService(listOf(net))
                withTimeout(5_000L) {
                    while (controller.lifecycleState.value != ServiceLifecycleState.Running) {
                        delay(10L)
                    }
                }
                fgService.vpnControllerProvider = { controller }

                val reconnectIntent =
                    Intent(app, EasyTierForegroundService::class.java)
                        .setAction(EasyTierForegroundService.ACTION_RECONNECT)

                // 1. Duplicate tap while reconnectJob is active does not cancel active job; Reconnected restores running notification
                val runnerEntered = CompletableDeferred<Unit>()
                val inFlightGate = CompletableDeferred<ReconnectOutcome>()
                val runnerCalls = AtomicInteger(0)
                fgService.reconnectRunner = {
                    runnerCalls.incrementAndGet()
                    runnerEntered.complete(Unit)
                    inFlightGate.await()
                }
                assertEquals(Service.START_STICKY, fgService.onStartCommand(reconnectIntent, 0, 1))
                withTimeout(5_000L) { runnerEntered.await() }
                assertEquals(Service.START_STICKY, fgService.onStartCommand(reconnectIntent, 0, 2))
                assertEquals(1, runnerCalls.get())
                inFlightGate.complete(ReconnectOutcome.Reconnected)
                withTimeout(5_000L) {
                    while (
                        shadowOf(fgService)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != controller.currentNoTunNotificationText()
                    ) {
                        delay(10L)
                    }
                }
                val restoredRunning = shadowOf(fgService).lastForegroundNotification!!
                assertEquals(2, restoredRunning.actions.size)
                assertEquals(wallClock.get(), restoredRunning.`when`)

                // 2. Failed outcome shows reconnect-failed copy with Reconnect action restored
                fgService.reconnectRunner = { ReconnectOutcome.Failed }
                fgService.onStartCommand(reconnectIntent, 0, 3)
                withTimeout(5_000L) {
                    while (
                        shadowOf(fgService)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.vpn_state_reconnect_failed)
                    ) {
                        delay(10L)
                    }
                }
                val failedNotification = shadowOf(fgService).lastForegroundNotification!!
                assertEquals(2, failedNotification.actions.size)
                assertEquals(
                    EasyTierForegroundService.ACTION_RECONNECT,
                    shadowOf(failedNotification.actions[0].actionIntent).savedIntent.action,
                )

                // 3. Thrown exception shows reconnect-failed copy with Reconnect action restored
                fgService.reconnectRunner = { throw IllegalStateException("reconnect boom") }
                fgService.onStartCommand(reconnectIntent, 0, 4)
                withTimeout(5_000L) {
                    while (
                        shadowOf(fgService)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.vpn_state_reconnect_failed)
                    ) {
                        delay(10L)
                    }
                }
                assertEquals(2, shadowOf(fgService).lastForegroundNotification!!.actions.size)

                // 4. Sleeping restores sleep notification without Reconnect action
                sleepMonitor.screenInteractive = false
                elapsedClock.set(1_000L + 120_000L)
                controller.enterSleep()
                assertTrue(controller.isSleeping.value)
                fgService.reconnectRunner = { ReconnectOutcome.SkippedInactiveOrSleeping }
                fgService.onStartCommand(reconnectIntent, 0, 5)
                withTimeout(5_000L) {
                    while (
                        shadowOf(fgService)
                            .lastForegroundNotification
                            ?.extras
                            ?.getCharSequence(Notification.EXTRA_TEXT)
                            ?.toString() != app.getString(R.string.fg_state_sleeping)
                    ) {
                        delay(10L)
                    }
                }
                assertEquals(1, shadowOf(fgService).lastForegroundNotification!!.actions.size)

                // 5. Inactive stops service cleanly
                controller.stopService()
                withTimeout(5_000L) {
                    while (controller.serviceRunning.value) {
                        delay(10L)
                    }
                }
                fgService.reconnectRunner = { ReconnectOutcome.SkippedInactiveOrSleeping }
                fgService.onStartCommand(reconnectIntent, 0, 6)
                withTimeout(5_000L) {
                    while (!shadowOf(fgService).isStoppedBySelf) {
                        delay(10L)
                    }
                }
                assertTrue(shadowOf(fgService).isStoppedBySelf)
            } finally {
                fgService.onDestroy()
                controller.shutdown()
                engine.shutdown()
            }
        }

    @Test
    fun reconnectNotificationStringsLocalizedInEnglishAndChinese() {
        val enContext = localizedContext(Locale.ENGLISH)
        assertEquals("Reconnect", enContext.getString(R.string.vpn_action_reconnect))
        assertEquals("Reconnecting", enContext.getString(R.string.vpn_state_reconnecting))
        assertEquals("Reconnect failed, tap to retry", enContext.getString(R.string.vpn_state_reconnect_failed))
        assertNoRawTechnicalTokens(enContext.getString(R.string.vpn_state_reconnect_failed))

        val zhContext = localizedContext(Locale.SIMPLIFIED_CHINESE)
        assertEquals("重新连接", zhContext.getString(R.string.vpn_action_reconnect))
        assertEquals("正在重连", zhContext.getString(R.string.vpn_state_reconnecting))
        assertEquals("重连失败，请重试", zhContext.getString(R.string.vpn_state_reconnect_failed))
        assertNoRawTechnicalTokens(zhContext.getString(R.string.vpn_state_reconnect_failed))
    }

    private fun parcelByteSize(intent: Intent): Int {
        val parcel = Parcel.obtain()
        return try {
            intent.writeToParcel(parcel, 0)
            parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    private fun localizedContext(locale: Locale): Context {
        val config = Configuration(app.resources.configuration)
        config.setLocale(locale)
        return app.createConfigurationContext(config)
    }

    private fun assertNoRawTechnicalTokens(text: String) {
        assertFalse("Unexpected raw TUN token in: $text", text.contains("TUN", ignoreCase = true))
        assertFalse("Unexpected raw JNI token in: $text", text.contains("JNI", ignoreCase = true))
        assertFalse("Unexpected raw setTunFd token in: $text", text.contains("setTunFd", ignoreCase = true))
        assertFalse("Unexpected raw establish token in: $text", text.contains("establish", ignoreCase = true))
    }
}
