package com.easytier.android.util

import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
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
}
