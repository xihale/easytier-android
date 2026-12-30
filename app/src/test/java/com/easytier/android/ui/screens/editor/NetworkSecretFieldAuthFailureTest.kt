package com.easytier.android.ui.screens.editor

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.SecretAuthenticator
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class NetworkSecretFieldAuthFailureTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `shows localized supporting error on non-cancellation auth failure and clears on retry`() {
        var nextFailure: SecretAuthFailure? = SecretAuthFailure.PermanentLockout
        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                val failure = nextFailure
                if (failure != null) {
                    onCancelledOrFailed(failure)
                } else {
                    onAuthenticated()
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    NetworkSecretField(
                        networkSecret = "top-secret-value",
                        update = {},
                    )
                }
            }
        }

        val showLabel = composeRule.activity.getString(R.string.editor_show)
        val lockoutMsg = composeRule.activity.getString(R.string.biometric_auth_error_permanent_lockout)

        composeRule.onNodeWithContentDescription(showLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lockoutMsg).assertIsDisplayed()

        // Succeeding on retry clears the supporting error
        nextFailure = null
        composeRule.onNodeWithContentDescription(showLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lockoutMsg).assertDoesNotExist()
    }

    @Test
    fun `stays quiet when user cancels secret reveal authentication`() {
        val fakeAuth =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                onCancelledOrFailed(SecretAuthFailure.UserCancelled)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    NetworkSecretField(
                        networkSecret = "top-secret-value",
                        update = {},
                    )
                }
            }
        }

        val showLabel = composeRule.activity.getString(R.string.editor_show)
        composeRule.onNodeWithContentDescription(showLabel).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_generic))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_unavailable))
            .assertDoesNotExist()
    }
}
