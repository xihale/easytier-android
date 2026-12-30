package com.easytier.android.ui.screens.settings

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.easytier.android.R
import com.easytier.android.data.store.AppLockTimeout
import com.easytier.android.ui.screens.security.AppLockGateScreen
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.SecretAuthenticator
import com.easytier.android.util.SecureWindowController
import com.easytier.android.util.SecureWindowEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SecuritySettingsScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `enabling app lock is blocked with guidance when device has no screen lock`() {
        var enabledState = false
        var authCalls = 0
        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, _ ->
                authCalls++
                onAuthenticated()
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    SecuritySettingsContent(
                        appLockEnabled = enabledState,
                        appLockTimeoutSec = AppLockTimeout.DEFAULT_SEC,
                        lockQuickControls = false,
                        screenProtectionEnabled = false,
                        onAppLockEnabledChange = { enabledState = it },
                        onAppLockTimeoutSecChange = {},
                        onLockQuickControlsChange = {},
                        onScreenProtectionEnabledChange = {},
                        onBack = {},
                        isDeviceSecureProvider = { false },
                    )
                }
            }
        }

        val appLockTitle = composeRule.activity.getString(R.string.security_app_lock_title)
        val guidanceMsg = composeRule.activity.getString(R.string.security_device_lock_required_message)
        composeRule.onNode(hasText(appLockTitle) and isToggleable()).performClick()
        composeRule.waitForIdle()

        assertFalse(enabledState)
        assertEquals(0, authCalls)
        composeRule.onNodeWithText(guidanceMsg).assertIsDisplayed()
    }

    @Test
    fun `enabling and disabling app lock require biometric verification`() {
        var enabledState by mutableStateOf(false)
        var shouldSucceed = false
        var authCalls = 0
        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                authCalls++
                if (shouldSucceed) onAuthenticated() else onCancelledOrFailed(SecretAuthFailure.UserCancelled)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    SecuritySettingsContent(
                        appLockEnabled = enabledState,
                        appLockTimeoutSec = AppLockTimeout.DEFAULT_SEC,
                        lockQuickControls = false,
                        screenProtectionEnabled = false,
                        onAppLockEnabledChange = { enabledState = it },
                        onAppLockTimeoutSecChange = {},
                        onLockQuickControlsChange = {},
                        onScreenProtectionEnabledChange = {},
                        onBack = {},
                        isDeviceSecureProvider = { true },
                    )
                }
            }
        }

        val appLockTitle = composeRule.activity.getString(R.string.security_app_lock_title)
        val appLockSwitch = hasText(appLockTitle) and isToggleable()

        // Cancelled authentication must NOT enable app lock and must stay silent
        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        assertEquals(1, authCalls)
        assertFalse(enabledState)
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_generic))
            .assertDoesNotExist()

        // Successful authentication enables app lock
        shouldSucceed = true
        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        assertEquals(2, authCalls)
        assertTrue(enabledState)

        // Cancelled authentication must NOT disable app lock
        shouldSucceed = false
        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        assertEquals(3, authCalls)
        assertTrue(enabledState)

        // Successful authentication disables app lock
        shouldSucceed = true
        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        assertEquals(4, authCalls)
        assertFalse(enabledState)
    }

    @Test
    fun `toggling lock quick controls and screen protection invokes callbacks`() {
        var lockQuickControls by mutableStateOf(false)
        var screenProtection by mutableStateOf(false)

        composeRule.setContent {
            EasyTierTheme {
                SecuritySettingsContent(
                    appLockEnabled = true,
                    appLockTimeoutSec = AppLockTimeout.DEFAULT_SEC,
                    lockQuickControls = lockQuickControls,
                    screenProtectionEnabled = screenProtection,
                    onAppLockEnabledChange = {},
                    onAppLockTimeoutSecChange = {},
                    onLockQuickControlsChange = { lockQuickControls = it },
                    onScreenProtectionEnabledChange = { screenProtection = it },
                    onBack = {},
                    isDeviceSecureProvider = { true },
                )
            }
        }

        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.security_lock_quick_controls_title))
            .performClick()
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.security_screen_protection_title))
            .performClick()
        composeRule.waitForIdle()

        assertTrue(lockQuickControls)
        assertTrue(screenProtection)
    }

    @Test
    fun `global FLAG_SECURE coexists with scoped SecureWindowEffect and survives ON_STOP`() {
        var globalEnabled by mutableStateOf(true)
        var scopedEnabled by mutableStateOf(true)
        val fakeOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
                override val lifecycle: Lifecycle get() = registry
            }

        composeRule.setContent {
            GlobalSecureWindowEffect(enabled = globalEnabled)
            SecureWindowEffect(enabled = scopedEnabled, lifecycleOwner = fakeOwner)
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window

        fun isSecure(): Boolean = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

        assertTrue(isSecure())
        assertEquals(2, SecureWindowController.activeCount(window))

        // Scoped screen stopping releases only its token; global FLAG_SECURE stays active for Recents
        composeRule.runOnIdle {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        composeRule.waitForIdle()
        assertTrue(isSecure())
        assertEquals(1, SecureWindowController.activeCount(window))

        // Disabling scoped screen leaves global active
        scopedEnabled = false
        composeRule.waitForIdle()
        assertTrue(isSecure())

        // Disabling global protection clears FLAG_SECURE
        globalEnabled = false
        composeRule.waitForIdle()
        assertFalse(isSecure())
        assertEquals(0, SecureWindowController.activeCount(window))
    }

    @Test
    fun `AppLockGateScreen unlocks when authenticator succeeds`() {
        var unlocked = false
        var shouldSucceed = false
        var promptCalls = 0
        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                promptCalls++
                if (shouldSucceed) onAuthenticated() else onCancelledOrFailed(SecretAuthFailure.UserCancelled)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    AppLockGateScreen(onUnlockSuccess = { unlocked = true })
                }
            }
        }
        composeRule.waitForIdle()

        // Initial auto-prompt cancelled -> stays locked, Unlock button visible, no error banner
        assertEquals(1, promptCalls)
        assertFalse(unlocked)
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.app_lock_gate_title))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_temporary_lockout))
            .assertDoesNotExist()

        // Tapping Unlock succeeds
        shouldSucceed = true
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.app_lock_gate_unlock_button))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, promptCalls)
        assertTrue(unlocked)
    }

    @Test
    fun `SecuritySettingsScreen shows snackbar on lockout and opens settings on AuthenticatorUnavailable`() {
        var enabledState = false
        var settingsOpened = false
        var nextFailure: SecretAuthFailure = SecretAuthFailure.TemporaryLockout
        val fakeAuth =
            SecretAuthenticator { _, _, _, _, onCancelledOrFailed ->
                onCancelledOrFailed(nextFailure)
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    SecuritySettingsContent(
                        appLockEnabled = enabledState,
                        appLockTimeoutSec = AppLockTimeout.DEFAULT_SEC,
                        lockQuickControls = false,
                        screenProtectionEnabled = false,
                        onAppLockEnabledChange = { enabledState = it },
                        onAppLockTimeoutSecChange = {},
                        onLockQuickControlsChange = {},
                        onScreenProtectionEnabledChange = {},
                        onBack = {},
                        isDeviceSecureProvider = { true },
                        openSecuritySettings = {
                            settingsOpened = true
                            true
                        },
                    )
                }
            }
        }

        val appLockSwitch =
            hasText(composeRule.activity.getString(R.string.security_app_lock_title)) and isToggleable()

        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        assertFalse(enabledState)
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_temporary_lockout))
            .assertIsDisplayed()

        nextFailure = SecretAuthFailure.AuthenticatorUnavailable
        composeRule.onNode(appLockSwitch).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.biometric_auth_error_unavailable))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.security_device_lock_required_action))
            .performClick()
        composeRule.waitForIdle()
        assertTrue(settingsOpened)
    }

    @Test
    fun `AppLockGateScreen shows recovery banner on lockout and clears it on retry`() {
        var unlocked = false
        var nextFailure: SecretAuthFailure? = SecretAuthFailure.TemporaryLockout
        var pendingOnAuthenticated: (() -> Unit)? = null
        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                val failure = nextFailure
                if (failure != null) {
                    onCancelledOrFailed(failure)
                } else {
                    pendingOnAuthenticated = onAuthenticated
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    AppLockGateScreen(onUnlockSuccess = { unlocked = true })
                }
            }
        }
        composeRule.waitForIdle()

        val lockoutMsg = composeRule.activity.getString(R.string.biometric_auth_error_temporary_lockout)
        composeRule.onNodeWithText(lockoutMsg).assertIsDisplayed()
        assertFalse(unlocked)

        // Retrying clears the banner immediately while prompt is in flight
        nextFailure = null
        composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.app_lock_gate_unlock_button))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lockoutMsg).assertDoesNotExist()

        composeRule.runOnIdle {
            pendingOnAuthenticated?.invoke()
        }
        composeRule.waitForIdle()
        assertTrue(unlocked)
    }
}
