package com.easytier.android.ui.screens.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.BatteryExemptionStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class ClashHelpScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var originalManufacturer: String
    private lateinit var originalBrand: String

    private class FakeActivityResultRegistry(
        private val onLaunch: (contract: ActivityResultContract<*, *>, input: Any?) -> Any?,
    ) : ActivityResultRegistry() {
        val launchedInputs = mutableListOf<Any?>()

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launchedInputs += input
            @Suppress("UNCHECKED_CAST")
            val result = onLaunch.invoke(contract, input) as O
            dispatchResult(requestCode, result)
        }
    }

    private fun registryOwner(registry: ActivityResultRegistry) =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }

    private fun registerResolvableIntent(
        app: Context,
        action: String,
    ) {
        val intent = Intent(action, "package:${app.packageName}".toUri())
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.StubActivity"
                    }
            }
        Shadows.shadowOf(app.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }

    private fun setDeviceRom(
        manufacturer: String,
        brand: String,
    ) {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", manufacturer)
        ReflectionHelpers.setStaticField(Build::class.java, "BRAND", brand)
    }

    @Before
    fun setUp() {
        originalManufacturer = Build.MANUFACTURER.orEmpty()
        originalBrand = Build.BRAND.orEmpty()
        setDeviceRom(manufacturer = "Google", brand = "google")
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val pm = app.getSystemService(PowerManager::class.java)
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(app.packageName, false)
        runBlocking {
            app.container.settingsRepository.setSocks5(enabled = false, port = 1080)
            app.container.networksRepository.networks.first().forEach {
                app.container.networksRepository.delete(it.id)
            }
        }
    }

    @After
    fun tearDown() {
        setDeviceRom(manufacturer = originalManufacturer, brand = originalBrand)
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking {
            app.container.settingsRepository.setSocks5(enabled = false, port = 1080)
            app.container.networksRepository.networks.first().forEach {
                app.container.networksRepository.delete(it.id)
            }
        }
    }

    @Test
    fun `custom-battery ROM shows manual-verification state instead of missing warning and opens App Info`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        setDeviceRom(manufacturer = "Xiaomi", brand = "Redmi")
        registerResolvableIntent(app, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_OK, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    ClashHelpScreen(onBack = {})
                }
            }
        }

        val customHint = app.getString(R.string.clash_help_battery_custom_rom_hint)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(customHint).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(customHint).performScrollTo().assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.clash_help_battery_missing))
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        composeRule
            .onNodeWithText(app.getString(R.string.clash_help_battery_custom_rom_action))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val launchedIntent = registry.launchedInputs.singleOrNull() as? Intent
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launchedIntent?.action)
    }

    @Test
    fun `standard ROM falls back to App Info when direct battery intent throws ActivityNotFoundException`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        registerResolvableIntent(app, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(app, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

        val registry =
            FakeActivityResultRegistry { _, input ->
                val intent = input as? Intent
                if (intent?.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) {
                    throw ActivityNotFoundException("direct battery intent blocked")
                }
                ActivityResult(Activity.RESULT_OK, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    ClashHelpScreen(onBack = {})
                }
            }
        }

        val missingHint = app.getString(R.string.clash_help_battery_missing)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(missingHint).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule
            .onNodeWithTag(CLASH_HELP_BATTERY_ACTION_BUTTON_TAG)
            .performScrollTo()
            .assertTextEquals(app.getString(R.string.common_turn_on))
            .performClick()
        composeRule.waitForIdle()

        val actions = registry.launchedInputs.map { (it as? Intent)?.action }
        assertEquals(
            listOf(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            actions,
        )
    }

    @Test
    fun `unresolvable battery and autostart intents show localized snackbar without crashing`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val registry =
            FakeActivityResultRegistry { _, _ ->
                ActivityResult(Activity.RESULT_CANCELED, null)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
                    ClashHelpScreen(onBack = {})
                }
            }
        }

        val missingHint = app.getString(R.string.clash_help_battery_missing)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(missingHint).fetchSemanticsNodes().isNotEmpty()
        }

        // Battery whitelist click fails gracefully with snackbar
        composeRule
            .onNodeWithTag(CLASH_HELP_BATTERY_ACTION_BUTTON_TAG)
            .performScrollTo()
            .assertTextEquals(app.getString(R.string.common_turn_on))
            .performClick()
        val failedSnackbar = app.getString(R.string.clash_help_open_settings_failed_snackbar)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(failedSnackbar).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(failedSnackbar).assertIsDisplayed()
        assertTrue(registry.launchedInputs.isEmpty())

        // Autostart row click also fails gracefully with snackbar
        composeRule
            .onNodeWithText(app.getString(R.string.clash_help_autostart_title))
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(failedSnackbar).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(failedSnackbar).assertIsDisplayed()
    }

    @Test
    fun `inline SOCKS5 turn-on button enables SOCKS5 and preserves custom port`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking {
            app.container.settingsRepository.setSocks5(enabled = false, port = 10808)
        }

        composeRule.setContent {
            EasyTierTheme {
                ClashHelpScreen(onBack = {})
            }
        }

        val offHint = app.getString(R.string.clash_help_socks5_off_hint)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(offHint).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(offHint).assertIsDisplayed()

        composeRule
            .onNodeWithTag(CLASH_HELP_SOCKS5_ENABLE_BUTTON_TAG)
            .assertTextEquals(app.getString(R.string.common_turn_on))
            .performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(offHint).fetchSemanticsNodes().isEmpty()
        }

        val updated =
            runBlocking {
                app.container.settingsRepository.settings
                    .first()
            }
        assertTrue(updated.enableSocks5)
        assertEquals(10808, updated.socks5Port)
    }

    @Test
    fun `unresolved initial battery status does not flash whitelisted badge before async lookup completes`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val batteryDeferred = CompletableDeferred<BatteryExemptionStatus>()

        composeRule.setContent {
            EasyTierTheme {
                ClashHelpScreen(
                    onBack = {},
                    loadBatteryStatus = { batteryDeferred.await() },
                )
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.clash_help_battery_badge))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.clash_help_battery_ok))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            composeRule
                .onAllNodesWithText(app.getString(R.string.clash_help_battery_missing))
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        batteryDeferred.complete(BatteryExemptionStatus.NotWhitelisted)

        val missingHint = app.getString(R.string.clash_help_battery_missing)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(missingHint).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(missingHint).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(CLASH_HELP_BATTERY_ACTION_BUTTON_TAG)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `yaml code panels display localized headers without hardcoded English literals`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking {
            app.container.networksRepository.save(
                SavedNetwork(
                    id = "test-clash-network",
                    config =
                        NetworkConfig(
                            networkName = "office",
                            virtualIpv4 = "10.144.144.1",
                            networkingMethod = NetworkingMethod.Manual,
                            peerUrls = listOf("tcp://1.2.3.4:11010"),
                        ),
                ),
            )
        }

        composeRule.setContent {
            EasyTierTheme {
                ClashHelpScreen(onBack = {})
            }
        }

        val proxiesRulesHeader = app.getString(R.string.clash_help_panel_proxies_rules)
        val directRulesHeader = app.getString(R.string.clash_help_panel_direct_rules)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(proxiesRulesHeader).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(directRulesHeader).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(proxiesRulesHeader).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(directRulesHeader).performScrollTo().assertIsDisplayed()

        // Verify hardcoded lowercase literals are no longer rendered
        assertTrue(
            composeRule.onAllNodesWithText("proxies & rules").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("direct rules").fetchSemanticsNodes().isEmpty(),
        )

        // Verify Chinese resources resolve to localized Chinese headers
        val zhConfig = Configuration(app.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        val zhContext = app.createConfigurationContext(zhConfig)
        assertEquals("代理与规则", zhContext.getString(R.string.clash_help_panel_proxies_rules))
        assertEquals("直连规则", zhContext.getString(R.string.clash_help_panel_direct_rules))
    }

    @Test
    fun `repeated copy taps dismiss active snackbar and show the latest message immediately`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        runBlocking {
            app.container.networksRepository.save(
                SavedNetwork(
                    id = "test-clash-copy-network",
                    config =
                        NetworkConfig(
                            networkName = "office",
                            virtualIpv4 = "10.144.144.1",
                            networkingMethod = NetworkingMethod.Manual,
                            peerUrls = listOf("tcp://1.2.3.4:11010"),
                        ),
                ),
            )
        }

        composeRule.setContent {
            EasyTierTheme {
                ClashHelpScreen(onBack = {})
            }
        }

        val proxiesRulesHeader = app.getString(R.string.clash_help_panel_proxies_rules)
        val directRulesHeader = app.getString(R.string.clash_help_panel_direct_rules)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(proxiesRulesHeader).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(directRulesHeader).fetchSemanticsNodes().isNotEmpty()
        }

        val copyLabel = app.getString(R.string.common_copy)
        val copyButtons = composeRule.onAllNodesWithText(copyLabel)
        assertEquals(2, copyButtons.fetchSemanticsNodes().size)
        copyButtons[0].performScrollTo().performClick()

        val copiedSnippet = app.getString(R.string.clash_help_copied_snippet)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(copiedSnippet).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(copiedSnippet).assertIsDisplayed()

        // Tap the second panel's copy button while the first snackbar is still active
        composeRule
            .onAllNodesWithText(copyLabel)[0]
            .performScrollTo()
            .performClick()

        val copiedRules = app.getString(R.string.clash_help_copied_rules)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(copiedRules).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(copiedRules).assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText(copiedSnippet).fetchSemanticsNodes().isEmpty(),
        )
    }
}
