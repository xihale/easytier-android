package com.easytier.android.ui.screens.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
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
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(app.packageName, false)
    }

    @After
    fun tearDown() {
        setDeviceRom(manufacturer = originalManufacturer, brand = originalBrand)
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
            .onNodeWithText(app.getString(R.string.common_turn_on))
            .performScrollTo()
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
            .onNodeWithText(app.getString(R.string.common_turn_on))
            .performScrollTo()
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
}
