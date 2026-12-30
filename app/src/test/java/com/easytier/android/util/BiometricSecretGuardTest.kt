package com.easytier.android.util

import android.app.KeyguardManager
import android.content.Context
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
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
        var failed = false
        BiometricSecretGuard.authenticate(
            context = context,
            title = "Unlock",
            subtitle = "Verify identity",
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failed = true },
        )

        assertTrue(authenticated)
        assertFalse(failed)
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
    fun `fails closed when device is secure but context is not a FragmentActivity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = context.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setIsDeviceSecure(true)

        var authenticated = false
        var failed = false
        BiometricSecretGuard.authenticate(
            context = context,
            title = "Unlock",
            subtitle = null,
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { failed = true },
        )

        assertFalse(authenticated)
        assertTrue(failed)
    }

    @Test
    @Config(sdk = [34])
    fun `fails closed on API 34 when device is secure but authenticators are unavailable`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        shadowOf(activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        val fbm = activity.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(fbm!!).setCanAuthenticate(false)

        var authenticated = false
        var cancelledOrFailed = false
        BiometricSecretGuard.authenticate(
            context = activity,
            title = "Unlock",
            subtitle = "Verify identity",
            onAuthenticated = { authenticated = true },
            onCancelledOrFailed = { cancelledOrFailed = true },
        )

        assertFalse(authenticated)
        assertTrue(cancelledOrFailed)
        assertNull(BiometricSecretGuard.resolveAllowedAuthenticators(activity))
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
