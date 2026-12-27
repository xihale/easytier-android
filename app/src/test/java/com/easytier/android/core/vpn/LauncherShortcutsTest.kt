package com.easytier.android.core.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import com.easytier.android.AppContainer
import com.easytier.android.EasyTierApp
import com.easytier.android.MainActivity
import com.easytier.android.R
import com.easytier.android.core.engine.EasyTierEngine
import com.easytier.android.core.engine.NativeEngineBridge
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.data.store.AppSettings
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowVpnService
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherShortcutsTest {
    private lateinit var app: EasyTierApp
    private lateinit var originalController: VpnController
    private lateinit var testController: VpnController
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "launcher-shortcuts-test-io")
        }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val startEngineCount = AtomicInteger(0)
    private val stopAllEngineCount = AtomicInteger(0)
    private var hasPhysicalNetwork: Boolean = true

    private val enabledNetwork =
        SavedNetwork(
            id = "shortcut-test-net",
            enabled = true,
            config =
                NetworkConfig(
                    networkName = "shortcut-net",
                ),
        )

    @Before
    fun setUp() =
        runBlocking {
            ShadowToast.reset()
            ShadowVpnService.setPrepareResult(null)
            app = RuntimeEnvironment.getApplication() as EasyTierApp
            val container = app.container
            originalController = container.vpnController
            testController = createTestController(enableVpn = false)
            replaceVpnController(container, testController)

            for (existing in container.networksRepository.getAll()) {
                container.networksRepository.delete(existing.id)
            }
            container.networksRepository.save(enabledNetwork)
            container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                container.networksRepository.networks.first { list ->
                    list.size == 1 && list.first().id == enabledNetwork.id && list.first().enabled
                }
                container.settingsRepository.settings.first { !it.enableVpn }
            }
            Unit
        }

    @After
    fun tearDown() =
        runBlocking {
            ShadowVpnService.setPrepareResult(null)
            hasPhysicalNetwork = true
            for (existing in app.container.networksRepository.getAll()) {
                app.container.networksRepository.delete(existing.id)
            }
            app.container.settingsRepository.setVpnEnabled(false)
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { it.isEmpty() }
                app.container.settingsRepository.settings
                    .first { !it.enableVpn }
            }
            ShadowLooper.idleMainLooper()
            testController.shutdown()
            replaceVpnController(app.container, originalController)
            ioExecutor.shutdownNow()
            Unit
        }

    @Test
    fun mainActivityDeclaresShortcutsMetadataAndKeepsTrampolineNonExported() {
        val doc = parseXml(resolveFile("src/main/AndroidManifest.xml"))
        val mainActivity = findElementByName(doc, "activity", ".MainActivity")
        assertNotNull("MainActivity must be declared in AndroidManifest.xml", mainActivity)

        val metaDataNodes = mainActivity!!.getElementsByTagName("meta-data")
        var shortcutsMeta: Element? = null
        for (i in 0 until metaDataNodes.length) {
            val el = metaDataNodes.item(i) as Element
            if (el.getAttributeNS(ANDROID_NS, "name") == "android.app.shortcuts") {
                shortcutsMeta = el
                break
            }
        }
        assertNotNull("MainActivity must declare android.app.shortcuts metadata", shortcutsMeta)
        assertEquals(
            "@xml/shortcuts",
            shortcutsMeta!!.getAttributeNS(ANDROID_NS, "resource"),
        )

        val trampoline = findElementByName(doc, "activity", ".core.vpn.VpnGrantTrampolineActivity")
        assertNotNull("VpnGrantTrampolineActivity must be declared", trampoline)
        assertEquals("false", trampoline!!.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals(0, trampoline.getElementsByTagName("intent-filter").length)
    }

    @Test
    fun releaseAndDebugShortcutsXmlDefineConnectAndDisconnectTargets() {
        assertShortcutsXml(
            relativePath = "src/main/res/xml/shortcuts.xml",
            expectedPackage = "com.easytier.android.native",
        )
        assertShortcutsXml(
            relativePath = "src/debug/res/xml/shortcuts.xml",
            expectedPackage = "com.easytier.android.native.debug",
        )
    }

    @Test
    fun shortcutDisconnectStopsRunningServiceAndFinishesWithoutVpnPrepare() =
        runBlocking {
            testController.startService(listOf(enabledNetwork))
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }

            // Even if VPN permission is revoked, disconnect must never prompt for consent
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            assertTrue("Disconnect shortcut must finish immediately", activity.isFinishing)
            assertNull("Disconnect shortcut must not invoke VpnService.prepare", shadowActivity.nextStartedActivityForResult)
            assertEquals(app.getString(R.string.shortcut_disconnecting), ShadowToast.getTextOfLatestToast())

            awaitCondition { !testController.serviceRunning.value && stopAllEngineCount.get() == 1 }
            assertFalse(testController.serviceRunning.value)
            assertEquals(1, stopAllEngineCount.get())
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutDisconnectOnColdProcessSkipsControllerInitAndShowsAlreadyDisconnectedToast() =
        runBlocking {
            val uninitializedLazy =
                lazy<VpnController> {
                    error("VpnController must not be initialized on cold disconnect")
                }
            replaceVpnControllerLazy(app.container, uninitializedLazy)
            assertFalse(app.container.isVpnControllerInitialized)

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).create()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            try {
                assertTrue("Cold disconnect shortcut must finish immediately", activity.isFinishing)
                assertFalse(
                    "Cold disconnect shortcut must leave VpnController uninitialized",
                    app.container.isVpnControllerInitialized,
                )
                assertEquals(
                    app.getString(R.string.shortcut_already_disconnected),
                    ShadowToast.getTextOfLatestToast(),
                )
                assertNull(shadowActivity.nextStartedActivityForResult)
                assertEquals(0, stopAllEngineCount.get())
            } finally {
                controller.destroy()
                replaceVpnController(app.container, testController)
            }
            Unit
        }

    @Test
    fun shortcutDisconnectWhenStoppedSkipsStopServiceAndShowsAlreadyDisconnectedToast() =
        runBlocking {
            assertFalse(testController.serviceRunning.value)
            assertEquals(ServiceLifecycleState.Stopped, testController.lifecycleState.value)

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()

            assertTrue(activity.isFinishing)
            assertEquals(
                app.getString(R.string.shortcut_already_disconnected),
                ShadowToast.getTextOfLatestToast(),
            )
            assertEquals(0, stopAllEngineCount.get())
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectWithNoEnabledNetworkShowsToastOpensMainActivityAndFinishes() =
        runBlocking {
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))
            app.container.networksRepository.save(enabledNetwork.copy(enabled = false))
            withTimeout(5_000) {
                app.container.networksRepository.networks
                    .first { list -> list.none { it.enabled } }
            }

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing && ShadowToast.getTextOfLatestToast() == app.getString(R.string.tile_no_network)
            }
            assertEquals(app.getString(R.string.tile_no_network), ShadowToast.getTextOfLatestToast())
            val launched = shadowActivity.nextStartedActivity
            assertNotNull("Connect with no enabled networks must open MainActivity", launched)
            assertEquals(MainActivity::class.java.name, launched.component?.className)
            assertEquals(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                launched.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            assertNull("No additional activity should be launched", shadowActivity.nextStartedActivity)
            val launchedForResult = shadowActivity.nextStartedActivityForResult
            assertNotNull(launchedForResult)
            assertEquals(-1, launchedForResult.requestCode)
            assertEquals(MainActivity::class.java.name, launchedForResult.intent.component?.className)
            assertNull("Must not invoke VpnService.prepare", shadowActivity.nextStartedActivityForResult)
            assertEquals(0, startEngineCount.get())
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectWhileRunningDoesNotRestartAndShowsAlreadyConnectedToast() =
        runBlocking {
            testController.startService(listOf(enabledNetwork))
            awaitCondition { testController.serviceRunning.value && startEngineCount.get() == 1 }
            val epochBefore = readLifecycleEpoch(testController)
            ShadowToast.reset()
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.shortcut_already_connected)
            }
            assertEquals(app.getString(R.string.shortcut_already_connected), ShadowToast.getTextOfLatestToast())
            assertEquals(epochBefore, readLifecycleEpoch(testController))
            assertEquals(1, startEngineCount.get())
            assertNull(shadowActivity.nextStartedActivity)
            assertNull(shadowActivity.nextStartedActivityForResult)
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectWhileStartingDoesNotRestartAndShowsAlreadyConnectedToast() =
        runBlocking {
            setLifecycleStateForTest(testController, ServiceLifecycleState.Starting)
            val epochBefore = readLifecycleEpoch(testController)
            ShadowToast.reset()

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.shortcut_already_connected)
            }
            assertEquals(app.getString(R.string.shortcut_already_connected), ShadowToast.getTextOfLatestToast())
            assertEquals(epochBefore, readLifecycleEpoch(testController))
            assertEquals(0, startEngineCount.get())
            assertNull(shadowActivity.nextStartedActivityForResult)
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectWhileOfflineRecoveringDoesNotRestartAndShowsAlreadyConnectedToast() =
        runBlocking {
            setLifecycleStateForTest(testController, ServiceLifecycleState.Offline)
            val epochBefore = readLifecycleEpoch(testController)
            ShadowToast.reset()

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing &&
                    ShadowToast.getTextOfLatestToast() == app.getString(R.string.shortcut_already_connected)
            }
            assertEquals(app.getString(R.string.shortcut_already_connected), ShadowToast.getTextOfLatestToast())
            assertEquals(epochBefore, readLifecycleEpoch(testController))
            assertEquals(0, startEngineCount.get())
            assertNull(shadowActivity.nextStartedActivityForResult)
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectWhenOfflineShowsPreconditionErrorWithoutVpnPrepare() =
        runBlocking {
            hasPhysicalNetwork = false
            val offlineController = createTestController(enableVpn = true)
            replaceVpnController(app.container, offlineController)
            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            val monitorField = VpnController::class.java.getDeclaredField("connectivityMonitor")
            monitorField.isAccessible = true
            (monitorField.get(offlineController) as NetworkConnectivityMonitor).querySnapshot()

            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing && ShadowToast.getTextOfLatestToast() == app.getString(R.string.error_no_network)
                }
                assertEquals(app.getString(R.string.error_no_network), ShadowToast.getTextOfLatestToast())
                assertNull(shadowActivity.nextStartedActivityForResult)
                assertEquals(0, startEngineCount.get())
            } finally {
                controller.pause().stop().destroy()
                offlineController.shutdown()
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun shortcutConnectInProxyModeStartsDirectlyWithoutVpnPrepare() =
        runBlocking {
            // Even if VpnService.prepare would return a consent intent, proxy-only mode skips it
            ShadowVpnService.setPrepareResult(Intent("com.easytier.test.VPN_PREPARE"))

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing && testController.serviceRunning.value && startEngineCount.get() == 1
            }
            assertNull("Proxy-only mode must not request VPN permission", shadowActivity.nextStartedActivityForResult)
            assertTrue(testController.serviceRunning.value)
            assertEquals(1, startEngineCount.get())
            assertEquals(app.getString(R.string.shortcut_connecting), ShadowToast.getTextOfLatestToast())
            controller.pause().stop().destroy()
            Unit
        }

    @Test
    fun shortcutConnectInVpnModePromptsForPermissionWhenNotGranted() =
        runBlocking {
            val vpnController = createTestController(enableVpn = true)
            replaceVpnController(app.container, vpnController)
            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            val prepareIntent = Intent("com.easytier.test.VPN_PREPARE")
            ShadowVpnService.setPrepareResult(prepareIntent)

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    shadowActivity.nextStartedActivityForResult != null
                }
                assertFalse("Activity should stay open awaiting VPN consent", activity.isFinishing)
                assertEquals(0, startEngineCount.get())
            } finally {
                controller.pause().stop().destroy()
                vpnController.shutdown()
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun shortcutConnectInVpnModeStartsDirectlyWhenAlreadyGranted() =
        runBlocking {
            val vpnController = createTestController(enableVpn = true)
            replaceVpnController(app.container, vpnController)
            app.container.settingsRepository.setVpnEnabled(true)
            withTimeout(5_000) {
                app.container.settingsRepository.settings
                    .first { it.enableVpn }
            }
            ShadowVpnService.setPrepareResult(null)

            val intent =
                Intent(app, VpnGrantTrampolineActivity::class.java).apply {
                    action = VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT
                }
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()
            val shadowActivity = shadowOf(activity)

            try {
                awaitCondition {
                    ShadowLooper.idleMainLooper()
                    activity.isFinishing && vpnController.serviceRunning.value && startEngineCount.get() == 1
                }
                assertNull(shadowActivity.nextStartedActivityForResult)
                assertTrue(vpnController.serviceRunning.value)
                assertEquals(1, startEngineCount.get())
                assertEquals(app.getString(R.string.shortcut_connecting), ShadowToast.getTextOfLatestToast())
            } finally {
                controller.pause().stop().destroy()
                vpnController.shutdown()
                replaceVpnController(app.container, testController)
            }
        }

    @Test
    fun nonShortcutTrampolineStartDoesNotShowShortcutConnectingToast() =
        runBlocking {
            ShadowVpnService.setPrepareResult(null)
            ShadowToast.reset()

            val intent = VpnGrantTrampolineActivity.createIntent(app)
            val controller = Robolectric.buildActivity(VpnGrantTrampolineActivity::class.java, intent).setup()
            val activity = controller.get()

            awaitCondition {
                ShadowLooper.idleMainLooper()
                activity.isFinishing && testController.serviceRunning.value && startEngineCount.get() == 1
            }
            assertTrue(testController.serviceRunning.value)
            assertEquals(1, startEngineCount.get())
            assertNull(
                "Non-shortcut callers must not display shortcut connecting toast",
                ShadowToast.getTextOfLatestToast(),
            )
            controller.pause().stop().destroy()
            Unit
        }

    private fun assertShortcutsXml(
        relativePath: String,
        expectedPackage: String,
    ) {
        val doc = parseXml(resolveFile(relativePath))
        val shortcutNodes = doc.getElementsByTagName("shortcut")
        assertEquals("$relativePath must declare exactly 2 static shortcuts", 2, shortcutNodes.length)

        val byId = mutableMapOf<String, Element>()
        for (i in 0 until shortcutNodes.length) {
            val el = shortcutNodes.item(i) as Element
            byId[el.getAttributeNS(ANDROID_NS, "shortcutId")] = el
        }

        val connect = byId["connect"]
        assertNotNull("$relativePath must declare 'connect' shortcut", connect)
        assertEquals("true", connect!!.getAttributeNS(ANDROID_NS, "enabled"))
        assertEquals("@drawable/ic_shortcut_connect", connect.getAttributeNS(ANDROID_NS, "icon"))
        assertEquals("@string/shortcut_connect_short", connect.getAttributeNS(ANDROID_NS, "shortcutShortLabel"))
        assertEquals("@string/shortcut_connect_long", connect.getAttributeNS(ANDROID_NS, "shortcutLongLabel"))
        val connectIntent = connect.getElementsByTagName("intent").item(0) as Element
        assertEquals(VpnGrantTrampolineActivity.ACTION_SHORTCUT_CONNECT, connectIntent.getAttributeNS(ANDROID_NS, "action"))
        assertEquals(expectedPackage, connectIntent.getAttributeNS(ANDROID_NS, "targetPackage"))
        assertEquals(
            "com.easytier.android.core.vpn.VpnGrantTrampolineActivity",
            connectIntent.getAttributeNS(ANDROID_NS, "targetClass"),
        )

        val disconnect = byId["disconnect"]
        assertNotNull("$relativePath must declare 'disconnect' shortcut", disconnect)
        assertEquals("true", disconnect!!.getAttributeNS(ANDROID_NS, "enabled"))
        assertEquals("@drawable/ic_shortcut_disconnect", disconnect.getAttributeNS(ANDROID_NS, "icon"))
        assertEquals("@string/shortcut_disconnect_short", disconnect.getAttributeNS(ANDROID_NS, "shortcutShortLabel"))
        assertEquals("@string/shortcut_disconnect_long", disconnect.getAttributeNS(ANDROID_NS, "shortcutLongLabel"))
        val disconnectIntent = disconnect.getElementsByTagName("intent").item(0) as Element
        assertEquals(VpnGrantTrampolineActivity.ACTION_SHORTCUT_DISCONNECT, disconnectIntent.getAttributeNS(ANDROID_NS, "action"))
        assertEquals(expectedPackage, disconnectIntent.getAttributeNS(ANDROID_NS, "targetPackage"))
        assertEquals(
            "com.easytier.android.core.vpn.VpnGrantTrampolineActivity",
            disconnectIntent.getAttributeNS(ANDROID_NS, "targetClass"),
        )
    }

    private fun createTestController(enableVpn: Boolean): VpnController {
        val fakeBridge =
            object : NativeEngineBridge {
                override fun runNetworkInstance(config: String): Int = 0

                override fun retainNetworkInstance(instanceNames: Array<String>?): Int = 0

                override fun collectNetworkInfos(maxLength: Int): String = "{}"

                override fun getLastError(): String? = null
            }
        val engine =
            EasyTierEngine(
                appContext = app,
                nativeBridge = fakeBridge,
                ioDispatcher = ioDispatcher,
            )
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
                        hasPhysicalNetwork = hasPhysicalNetwork,
                        hasValidatedInternet = hasPhysicalNetwork,
                    )

                override fun registerNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) = Unit

                override fun isScreenInteractive(): Boolean = true

                override fun createMulticastLock(): NetworkConnectivityMonitor.MulticastLockHandle = lock
            }
        val sleepMonitor =
            object : ScreenSleepController {
                override var isStarted: Boolean = false
                    private set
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
        val serviceActions =
            object : VpnServiceActions {
                override fun startVpn(
                    context: Context,
                    spec: TunSpec,
                ) = Unit

                override fun stopTun(context: Context) = Unit

                override fun startForeground(
                    context: Context,
                    text: String,
                ) = Unit

                override fun stopForeground(context: Context) = Unit
            }
        return VpnController(
            context = app,
            engine = engine,
            settingsFlow = MutableStateFlow(AppSettings(enableVpn = enableVpn)),
            networksFlow = MutableStateFlow(listOf(enabledNetwork)),
            setServiceDesiredRunning = {},
            ioDispatcher = ioDispatcher,
            connectivityBridge = connectivityBridge,
            sleepMonitorFactory = { _, _ -> sleepMonitor },
            serviceActions = serviceActions,
            startEngineInstance = { _, _ ->
                startEngineCount.incrementAndGet()
                Result.success(Unit)
            },
            stopEngineInstance = {},
            stopAllEngineInstances = {
                stopAllEngineCount.incrementAndGet()
            },
        )
    }

    private fun resolveFile(relativePath: String): File =
        listOf(
            File(relativePath),
            File("app/$relativePath"),
        ).firstOrNull { it.isFile }
            ?: error("$relativePath not found from working dir: ${File(".").absolutePath}")

    private fun parseXml(file: File): Document {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
        return factory.newDocumentBuilder().parse(file)
    }

    private fun findElementByName(
        doc: Document,
        tagName: String,
        androidName: String,
    ): Element? {
        val nodes = doc.getElementsByTagName(tagName)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            if (el.getAttributeNS(ANDROID_NS, "name") == androidName) {
                return el
            }
        }
        return null
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10)
            }
        }
    }

    private fun replaceVpnController(
        container: AppContainer,
        controller: VpnController,
    ) {
        replaceVpnControllerLazy(container, lazyOf(controller))
    }

    private fun replaceVpnControllerLazy(
        container: AppContainer,
        lazyController: Lazy<VpnController>,
    ) {
        val field = AppContainer::class.java.getDeclaredField("vpnControllerLazy")
        field.isAccessible = true
        field.set(container, lazyController)
    }

    private fun readLifecycleEpoch(controller: VpnController): Long {
        val field = VpnController::class.java.getDeclaredField("lifecycleEpoch")
        field.isAccessible = true
        return (field.get(controller) as AtomicLong).get()
    }

    @Suppress("UNCHECKED_CAST")
    private fun setLifecycleStateForTest(
        controller: VpnController,
        state: ServiceLifecycleState,
    ) {
        val field = VpnController::class.java.getDeclaredField("_lifecycleState")
        field.isAccessible = true
        (field.get(controller) as MutableStateFlow<ServiceLifecycleState>).value = state
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
