package com.easytier.android.ui.screens.toml

import android.Manifest
import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class TomlIoScreenQrComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun buildHugeNetwork(): SavedNetwork {
        val rng = Random(7)
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val hugePeers =
            (1..120).map { idx ->
                val token = buildString(40) { repeat(40) { append(alphabet[rng.nextInt(alphabet.length)]) } }
                "tcp://$token-$idx.example.com:11010"
            }
        return SavedNetwork(
            id = "net-huge",
            config =
                NetworkConfig(
                    networkName = "huge-mesh",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls = hugePeers,
                ),
        )
    }

    @Test
    fun importModeShowsScanQrQuickActionAlongsideFileAndPaste() {
        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.toml_scan_qr)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_choose_file)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_paste)).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun importModeShowsLocalizedChineseQrAction() {
        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule.onNodeWithText("扫二维码").assertIsDisplayed()
    }

    @Test
    fun exportModeOpensQrSheetForSingleNetwork() {
        val network =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(network),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = network.id,
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_share_image)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_save_image)).assertIsDisplayed()
    }

    @Test
    fun exportModeShowsTooLargeFallbackWithInlineTomlActions() {
        val hugeNetwork = buildHugeNetwork()

        composeRule.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(hugeNetwork),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = hugeNetwork.id,
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_too_large_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_save_toml))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_share_toml))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.common_back))
            .assertIsDisplayed()
    }

    @Test
    fun tooLargeQrExportSheetInvokesSaveAndShareTomlCallbacks() {
        val hugeNetwork = buildHugeNetwork()
        val hugeToml = buildExportPayload(listOf(hugeNetwork), hugeNetwork.id).toml
        var saveClicks = 0
        var shareClicks = 0

        composeRule.setContent {
            EasyTierTheme {
                TomlQrExportSheet(
                    networkName = hugeNetwork.config.networkName,
                    toml = hugeToml,
                    suggestedPngFileName = "huge-mesh.png",
                    palette = LightTomlPalette,
                    onDismiss = {},
                    onSaveToml = { saveClicks++ },
                    onShareToml = { shareClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_save_toml))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_share_toml))
            .performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(1, saveClicks)
        assertEquals(1, shareClicks)
    }

    @Test
    fun exportCopyExcludesInternalIdentifiersInEnglish() {
        val subtitle = context.getString(R.string.toml_qr_export_subtitle)
        val compressedNote = context.getString(R.string.toml_qr_export_compressed_note)

        assertFalse(subtitle.contains("instance_id", ignoreCase = true))
        assertFalse(subtitle.contains("ETQR1", ignoreCase = true))
        assertFalse(compressedNote.contains("instance_id", ignoreCase = true))
        assertFalse(compressedNote.contains("ETQR1", ignoreCase = true))
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN")
    fun exportCopyExcludesInternalIdentifiersInChinese() {
        val subtitle = context.getString(R.string.toml_qr_export_subtitle)
        val compressedNote = context.getString(R.string.toml_qr_export_compressed_note)

        assertFalse(subtitle.contains("instance_id", ignoreCase = true))
        assertFalse(subtitle.contains("ETQR1", ignoreCase = true))
        assertFalse(compressedNote.contains("instance_id", ignoreCase = true))
        assertFalse(compressedNote.contains("ETQR1", ignoreCase = true))
    }

    @Test
    fun qrExportSheetSurvivesConfigurationChangeStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val network =
            SavedNetwork(
                id = "net-1",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        restorationTester.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = listOf(network),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Export,
                    initialNetworkId = network.id,
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_export_action))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()
    }

    @Test
    fun qrScannerDialogSurvivesConfigurationChangeStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            EasyTierTheme {
                TomlIoScreen(
                    networks = emptyList(),
                    onBack = {},
                    onImported = {},
                    initialMode = TomlIoMode.Import,
                )
            }
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_scan_qr))
            .performClick()
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_scanner_title)).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText(context.getString(R.string.toml_qr_scanner_title)).assertIsDisplayed()
    }

    @Test
    fun scannerDialogShowsOpenSettingsOnPermanentDenialAndResumesWhenGranted() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        lateinit var lifecycleRegistry: LifecycleRegistry
        val lifecycleOwner =
            object : LifecycleOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleRegistry
            }
        lifecycleRegistry =
            LifecycleRegistry.createUnsafe(lifecycleOwner).apply {
                currentState = Lifecycle.State.STARTED
            }

        composeRule.setContent {
            EasyTierTheme {
                TomlQrScannerDialog(
                    onDismiss = {},
                    onDecodedToml = {},
                    hostLifecycleOwner = lifecycleOwner,
                )
            }
        }

        // Simulate ON_RESUME after camera permission was requested and permanently denied
        // (Robolectric's default shouldShowRequestPermissionRationale returns false).
        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_open_settings))
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        val startedIntent = shadowOf(app).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, startedIntent.action)
        assertEquals("package:${context.packageName}", startedIntent.dataString)

        // Grant camera permission in App Settings and return to the app (ON_RESUME).
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        composeRule.runOnIdle {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_open_settings))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(context.getString(R.string.toml_qr_camera_permission_title))
            .assertDoesNotExist()
    }
}
