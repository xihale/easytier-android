package com.easytier.android.ui.screens.toml

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class TomlIoScreenQrComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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
    fun exportModeShowsTooLargeFallbackWhenConfigExceedsQrCapacity() {
        val rng = Random(7)
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val hugePeers =
            (1..120).map { idx ->
                val token = buildString(40) { repeat(40) { append(alphabet[rng.nextInt(alphabet.length)]) } }
                "tcp://$token-$idx.example.com:11010"
            }
        val hugeNetwork =
            SavedNetwork(
                id = "net-huge",
                config =
                    NetworkConfig(
                        networkName = "huge-mesh",
                        networkingMethod = NetworkingMethod.Manual,
                        peerUrls = hugePeers,
                    ),
            )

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
    }
}
