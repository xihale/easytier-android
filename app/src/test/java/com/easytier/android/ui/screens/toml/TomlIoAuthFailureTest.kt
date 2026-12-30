package com.easytier.android.ui.screens.toml

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.SecretAuthenticator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TomlIoAuthFailureTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun secretNetwork(): SavedNetwork =
        SavedNetwork(
            id = "net-1",
            config =
                NetworkConfig(
                    instanceId = "net-1",
                    networkName = "mesh-secret",
                    networkSecret = "s3cr3t-pass",
                ),
        )

    @Test
    fun `shows localized toast on non-cancellation export auth failure`() {
        ShadowToast.reset()
        val fakeAuth =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                onCancelledOrFailed(SecretAuthFailure.TemporaryLockout)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    TomlIoScreen(
                        networks = listOf(secretNetwork()),
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = "net-1",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.toml_secret_unlock))
            .performClick()
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            composeRule.activity.getString(R.string.biometric_auth_error_temporary_lockout),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun `stays silent when user cancels export authentication`() {
        ShadowToast.reset()
        val fakeAuth =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                onCancelledOrFailed(SecretAuthFailure.UserCancelled)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    TomlIoScreen(
                        networks = listOf(secretNetwork()),
                        onBack = {},
                        onImported = {},
                        initialMode = TomlIoMode.Export,
                        initialNetworkId = "net-1",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.toml_secret_unlock))
            .performClick()
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, ShadowToast.shownToastCount())
        assertNull(ShadowToast.getTextOfLatestToast())
    }
}
