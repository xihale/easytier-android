package com.easytier.android.util

import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceCapabilitiesTest {
    private lateinit var context: Context

    private class FakeOpenDocumentLauncher(
        private val onLaunch: (Array<String>) -> Unit,
    ) : ActivityResultLauncher<Array<String>>() {
        override fun launch(
            input: Array<String>,
            options: ActivityOptionsCompat?,
        ) {
            onLaunch(input)
        }

        override fun unregister() = Unit

        override val contract: ActivityResultContract<Array<String>, *>
            get() = throw UnsupportedOperationException("Not used in test")
    }

    private class FakeCreateDocumentLauncher(
        private val onLaunch: (String) -> Unit,
    ) : ActivityResultLauncher<String>() {
        override fun launch(
            input: String,
            options: ActivityOptionsCompat?,
        ) {
            onLaunch(input)
        }

        override fun unregister() = Unit

        override val contract: ActivityResultContract<String, *>
            get() = throw UnsupportedOperationException("Not used in test")
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val pm = Shadows.shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        pm.setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        pm.setSystemFeature(PackageManager.FEATURE_CAMERA, false)
        val uiModeManager = context.getSystemService(UiModeManager::class.java)
        Shadows.shadowOf(uiModeManager).currentModeType = Configuration.UI_MODE_TYPE_NORMAL
        context.resources.configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL
    }

    @Test
    fun isTelevisionDeviceDetectsLeanbackFeatureAndTvUiMode() {
        assertFalse(isTelevisionDevice(context))

        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        assertTrue(isTelevisionDevice(context))

        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
        context.resources.configuration.uiMode = Configuration.UI_MODE_TYPE_TELEVISION
        assertTrue(isTelevisionDevice(context))
    }

    @Test
    fun hasCameraHardwareReflectsSystemFeatures() {
        assertFalse(hasCameraHardware(context))

        Shadows.shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        assertTrue(hasCameraHardware(context))
    }

    @Test
    fun launchOpenDocumentSafelyFallsBackWhenNoHandlerExists() {
        var launched = false
        var unavailableCalled = false

        assertFalse(canHandleOpenDocument(context, arrayOf("*/*")))

        val result =
            launchOpenDocumentSafely(
                context = context,
                launcher = FakeOpenDocumentLauncher { launched = true },
                mimeTypes = arrayOf("*/*"),
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertFalse(launched)
        assertTrue(unavailableCalled)
    }

    @Test
    fun launchOpenDocumentSafelyLaunchesWhenHandlerExists() {
        registerOpenDocumentHandler(arrayOf("*/*"))
        assertTrue(canHandleOpenDocument(context, arrayOf("*/*")))

        var launched = false
        var unavailableCalled = false

        val result =
            launchOpenDocumentSafely(
                context = context,
                launcher = FakeOpenDocumentLauncher { launched = true },
                mimeTypes = arrayOf("*/*"),
                onUnavailable = { unavailableCalled = true },
            )

        assertTrue(result)
        assertTrue(launched)
        assertFalse(unavailableCalled)
    }

    @Test
    fun launchOpenDocumentSafelyCatchesActivityNotFoundException() {
        registerOpenDocumentHandler(arrayOf("*/*"))

        var unavailableCalled = false

        val result =
            launchOpenDocumentSafely(
                context = context,
                launcher = FakeOpenDocumentLauncher { throw ActivityNotFoundException("No document picker") },
                mimeTypes = arrayOf("*/*"),
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertTrue(unavailableCalled)
    }

    @Test
    fun createDocumentIntentMatchesCreateDocumentContract() {
        val intent = createDocumentIntent("application/zip", "easytier-networks.zip")

        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("application/zip", intent.type)
        assertEquals("easytier-networks.zip", intent.getStringExtra(Intent.EXTRA_TITLE))
    }

    @Test
    fun launchCreateDocumentSafelyFallsBackWhenNoHandlerExists() {
        var launched = false
        var unavailableCalled = false

        assertFalse(canHandleCreateDocument(context, "application/octet-stream", "backup.etbackup"))

        val result =
            launchCreateDocumentSafely(
                context = context,
                launcher = FakeCreateDocumentLauncher { launched = true },
                mimeType = "application/octet-stream",
                suggestedFileName = "backup.etbackup",
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertFalse(launched)
        assertTrue(unavailableCalled)
    }

    @Test
    fun launchCreateDocumentSafelyLaunchesWhenHandlerExists() {
        registerCreateDocumentHandler("text/plain", "network.toml")
        assertTrue(canHandleCreateDocument(context, "text/plain", "network.toml"))

        var launchedFileName: String? = null
        var unavailableCalled = false

        val result =
            launchCreateDocumentSafely(
                context = context,
                launcher = FakeCreateDocumentLauncher { launchedFileName = it },
                mimeType = "text/plain",
                suggestedFileName = "network.toml",
                onUnavailable = { unavailableCalled = true },
            )

        assertTrue(result)
        assertEquals("network.toml", launchedFileName)
        assertFalse(unavailableCalled)
    }

    @Test
    fun launchCreateDocumentSafelyCatchesActivityNotFoundException() {
        registerCreateDocumentHandler("application/zip", "networks.zip")

        var unavailableCalled = false

        val result =
            launchCreateDocumentSafely(
                context = context,
                launcher = FakeCreateDocumentLauncher { throw ActivityNotFoundException("No document picker") },
                mimeType = "application/zip",
                suggestedFileName = "networks.zip",
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertTrue(unavailableCalled)
    }

    @Test
    fun launchCreateDocumentSafelyCatchesSecurityException() {
        registerCreateDocumentHandler("image/png", "qr.png")

        var unavailableCalled = false

        val result =
            launchCreateDocumentSafely(
                context = context,
                launcher = FakeCreateDocumentLauncher { throw SecurityException("Stub SAF provider denied") },
                mimeType = "image/png",
                suggestedFileName = "qr.png",
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertTrue(unavailableCalled)
    }

    @Test
    fun launchCreateDocumentSafelyCatchesIllegalStateException() {
        registerCreateDocumentHandler("text/plain", "logs.txt")

        var unavailableCalled = false

        val result =
            launchCreateDocumentSafely(
                context = context,
                launcher = FakeCreateDocumentLauncher { throw IllegalStateException("Launcher not registered") },
                mimeType = "text/plain",
                suggestedFileName = "logs.txt",
                onUnavailable = { unavailableCalled = true },
            )

        assertFalse(result)
        assertTrue(unavailableCalled)
    }

    private fun registerOpenDocumentHandler(mimeTypes: Array<String>) {
        val intent = createOpenDocumentIntent(mimeTypes)
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.documentsui"
                        name = "com.android.documentsui.picker.PickActivity"
                    }
            }
        Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }

    private fun registerCreateDocumentHandler(
        mimeType: String,
        suggestedFileName: String,
    ) {
        val intent = createDocumentIntent(mimeType, suggestedFileName)
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.documentsui"
                        name = "com.android.documentsui.picker.PickActivity"
                    }
            }
        Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }
}
