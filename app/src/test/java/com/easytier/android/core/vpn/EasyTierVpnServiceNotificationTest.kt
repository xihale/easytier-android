package com.easytier.android.core.vpn

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.core.app.NotificationCompat
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
            val startedTunCalls = CopyOnWriteArrayList<Pair<TunSpec, List<String>>>()
            val netHome = SavedNetwork(id = "n1", enabled = true, config = NetworkConfig(networkName = "home"))
            val netOffice = SavedNetwork(id = "n2", enabled = true, config = NetworkConfig(networkName = "office"))
            val settingsFlow = MutableStateFlow(AppSettings(enableVpn = true))
            val networksFlow = MutableStateFlow(listOf(netHome, netOffice))
            val fakeBridge =
                object : NativeEngineBridge {
                    override fun runNetworkInstance(config: String): Int = 0

                    override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                    override fun collectNetworkInfos(maxLength: Int): String =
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

                    override fun getLastError(): String? = null
                }
            val engine = EasyTierEngine(appContext = app, nativeBridge = fakeBridge, ioDispatcher = Dispatchers.IO)
            val serviceActions =
                object : VpnServiceActions {
                    override fun startVpn(
                        context: Context,
                        spec: TunSpec,
                    ) {
                        startedTunCalls.add(spec to listOf(spec.instanceName))
                    }

                    override fun startVpn(
                        context: Context,
                        spec: TunSpec,
                        activeNetworkNames: List<String>,
                    ) {
                        startedTunCalls.add(spec to activeNetworkNames)
                    }

                    override fun stopTun(context: Context) = Unit

                    override fun startForeground(
                        context: Context,
                        text: String,
                    ) = Unit

                    override fun stopForeground(context: Context) = Unit
                }
            val connectivityBridge =
                object : NetworkConnectivityMonitor.SystemBridge {
                    private val lock =
                        object : NetworkConnectivityMonitor.MulticastLockHandle {
                            override val isHeld: Boolean = false

                            override fun acquire() = Unit

                            override fun release() = Unit
                        }

                    override fun querySystemConnectivity() =
                        NetworkConnectivityMonitor.ConnectivitySnapshot(
                            hasPhysicalNetwork = true,
                            hasValidatedInternet = true,
                        )

                    override fun registerNetworkCallback(callback: android.net.ConnectivityManager.NetworkCallback) = Unit

                    override fun unregisterNetworkCallback(callback: android.net.ConnectivityManager.NetworkCallback) = Unit

                    override fun isScreenInteractive(): Boolean = true

                    override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
                }
            val sleepMonitor =
                object : ScreenSleepController {
                    override var isStarted: Boolean = false
                    override val screenInteractive: Boolean = true

                    override fun start() {
                        isStarted = true
                    }

                    override fun stop() {
                        isStarted = false
                    }

                    override fun currentSnapshot() =
                        ScreenSleepSnapshot(
                            screenInteractive = true,
                            isCharging = false,
                            isWirelessDebugging = false,
                        )

                    override fun refresh() = currentSnapshot()
                }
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

                // Stopping whichever network is NOT the active TUN owner refreshes active names to the remaining one
                val lastOwner = startedTunCalls.last().first.instanceName
                val nonOwner = if (lastOwner == netHome.id) netOffice else netHome
                val remainingName = if (lastOwner == netHome.id) "home" else "office"
                val callsBeforeStop = startedTunCalls.size
                controller.stopNetwork(nonOwner)
                withTimeout(5_000) {
                    while (startedTunCalls.size <= callsBeforeStop) {
                        delay(10)
                    }
                }
                assertEquals(listOf(remainingName), startedTunCalls.last().second)
            } finally {
                controller.shutdown()
                engine.shutdown()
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
