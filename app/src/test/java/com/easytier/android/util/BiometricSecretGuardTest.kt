package com.easytier.android.util

import android.app.KeyguardManager
import android.content.Context
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

@RunWith(RobolectricTestRunner::class)
class BiometricSecretGuardTest {
    @Test
    @Config(sdk = [34])
    fun `passes through gracefully when no screen lock is configured on API 34`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(false)

        var authenticated = false
        var failure: SecretAuthFailure? = null
        BiometricSecretGuard.authenticate(
            context = context,
            title = "Unlock",
            subtitle = "Verify identity",
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failure = it },
        )

        assertTrue(authenticated)
        assertNull(failure)
        assertNull(BiometricSecretGuard.resolveAllowedAuthenticators(context))
    }

    @Test
    @Config(sdk = [29])
    fun `passes through gracefully when no screen lock is configured on API 29`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(false)

        var authenticated = false
        BiometricSecretGuard.authenticate(
            context = context,
            title = "Unlock",
            subtitle = null,
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = {},
        )

        assertTrue(authenticated)
    }

    @Test
    @Config(sdk = [24])
    fun `resolves device credential fallback on API 24 when screen lock is configured`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(true)

        val expected =
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        assertEquals(expected, BiometricSecretGuard.resolveAllowedAuthenticators(context))
    }

    @Test
    @Config(sdk = [34])
    fun `fails closed with AuthenticatorUnavailable when device is secure but context is not a FragmentActivity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(true)

        var authenticated = false
        var failure: SecretAuthFailure? = null
        BiometricSecretGuard.authenticate(
            context = context,
            title = "Unlock",
            subtitle = null,
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failure = it },
        )

        assertFalse(authenticated)
        assertEquals(SecretAuthFailure.AuthenticatorUnavailable, failure)
    }

    @Test
    @Config(sdk = [34])
    fun `fails closed with AuthenticatorUnavailable on API 34 when device is secure but authenticators are unavailable`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val fbm = activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(fbm!!).setCanAuthenticate(false)

        var authenticated = false
        var failure: SecretAuthFailure? = null
        BiometricSecretGuard.authenticate(
            context = activity,
            title = "Unlock",
            subtitle = "Verify identity",
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failure = it },
        )

        assertFalse(authenticated)
        assertEquals(SecretAuthFailure.AuthenticatorUnavailable, failure)
        assertNull(BiometricSecretGuard.resolveAllowedAuthenticators(activity))
    }

    @Test
    @Config(sdk = [34])
    fun `maps prompt launch exception to generic Error without leaking exception details`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val fbm = activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(fbm!!).setCanAuthenticate(true)

        var authenticated = false
        var failure: SecretAuthFailure? = null
        BiometricSecretGuard.authenticateWithLauncher(
            context = activity,
            title = "Unlock",
            subtitle = "Verify identity",
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failure = it },
            promptLauncher = { _, _, _, _ ->
                throw IllegalStateException("java.lang.RuntimeException: internal crash\n\tat Foo.bar(Foo.kt:1)")
            },
        )

        assertFalse(authenticated)
        assertEquals(SecretAuthFailure.Error(detail = null), failure)
    }

    @Test
    @Config(sdk = [34])
    fun `classifies BiometricPrompt error codes into distinct SecretAuthFailure values`() {
        assertEquals(
            SecretAuthFailure.UserCancelled,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_USER_CANCELED, "Canceled"),
        )
        assertEquals(
            SecretAuthFailure.UserCancelled,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_NEGATIVE_BUTTON, "Cancel"),
        )
        assertEquals(
            SecretAuthFailure.UserCancelled,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_CANCELED, "Canceled"),
        )
        assertEquals(
            SecretAuthFailure.TemporaryLockout,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_LOCKOUT, "Too many attempts"),
        )
        assertEquals(
            SecretAuthFailure.PermanentLockout,
            BiometricSecretGuard.classifyAuthenticationError(
                BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                "Biometrics locked",
            ),
        )
        assertEquals(
            SecretAuthFailure.AuthenticatorUnavailable,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_HW_UNAVAILABLE, "HW unavailable"),
        )
        assertEquals(
            SecretAuthFailure.AuthenticatorUnavailable,
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_NO_BIOMETRICS, "No biometrics"),
        )
        assertEquals(
            SecretAuthFailure.AuthenticatorUnavailable,
            BiometricSecretGuard.classifyAuthenticationError(
                BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                "No credential",
            ),
        )
        assertEquals(
            SecretAuthFailure.Error(detail = "Sensor dirty"),
            BiometricSecretGuard.classifyAuthenticationError(BiometricPrompt.ERROR_TIMEOUT, "  Sensor dirty  "),
        )
        assertEquals(
            SecretAuthFailure.Error(detail = null),
            BiometricSecretGuard.classifyAuthenticationError(
                BiometricPrompt.ERROR_VENDOR,
                "java.lang.IllegalStateException: boom\n\tat com.example.Foo(Foo.kt:1)",
            ),
        )
    }

    @Test
    @Config(sdk = [34])
    fun `toUserMessage returns null for UserCancelled and localized messages for failures`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources

        assertNull(SecretAuthFailure.UserCancelled.toUserMessage(resources))
        assertEquals(
            resources.getString(R.string.biometric_auth_error_temporary_lockout),
            SecretAuthFailure.TemporaryLockout.toUserMessage(resources),
        )
        assertEquals(
            resources.getString(R.string.biometric_auth_error_permanent_lockout),
            SecretAuthFailure.PermanentLockout.toUserMessage(resources),
        )
        assertEquals(
            resources.getString(R.string.biometric_auth_error_unavailable),
            SecretAuthFailure.AuthenticatorUnavailable.toUserMessage(resources),
        )
        assertEquals(
            resources.getString(R.string.biometric_auth_error_generic),
            SecretAuthFailure.Error(detail = null).toUserMessage(resources),
        )
        assertEquals(
            resources.getString(R.string.biometric_auth_error_generic_with_detail, "Sensor busy"),
            SecretAuthFailure.Error(detail = "Sensor busy").toUserMessage(resources),
        )
    }

    @Test
    @Config(sdk = [34])
    fun `SecureWindowController reference counts FLAG_SECURE across overlapping tokens`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val window = activity.window
        val tokenA = Any()
        val tokenB = Any()

        fun isSecure(): Boolean = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

        assertFalse(isSecure())

        SecureWindowController.acquire(window, tokenA)
        assertTrue(isSecure())
        assertEquals(1, SecureWindowController.activeCount(window))

        SecureWindowController.acquire(window, tokenB)
        assertTrue(isSecure())
        assertEquals(2, SecureWindowController.activeCount(window))

        // Releasing one token must keep FLAG_SECURE active for the remaining token
        SecureWindowController.release(window, tokenA)
        assertTrue(isSecure())
        assertEquals(1, SecureWindowController.activeCount(window))

        // Releasing the last token clears FLAG_SECURE
        SecureWindowController.release(window, tokenB)
        assertFalse(isSecure())
        assertEquals(0, SecureWindowController.activeCount(window))
    }
}
