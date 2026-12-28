package com.easytier.android.ui.components

import android.content.Context
import android.os.Looper
import android.os.StrictMode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class LicenseDialogsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun licenseTextDialog_loadsRawResourceOnBackgroundDispatcherWithoutStrictModeViolations() {
        val dispatchedOnWorker = AtomicBoolean(false)
        val workerThreadName = AtomicReference<String>()
        val backingExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "license-io-worker").apply { isDaemon = true }
            }
        val backingDispatcher = backingExecutor.asCoroutineDispatcher()
        val trackingDispatcher =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    backingDispatcher.dispatch(context) {
                        workerThreadName.set(Thread.currentThread().name)
                        assertNotEquals(Looper.getMainLooper().thread, Thread.currentThread())
                        dispatchedOnWorker.set(true)
                        block.run()
                    }
                }
            }

        val previousPolicy = StrictMode.getThreadPolicy()
        var backClicked = false
        try {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectAll()
                    .penaltyDeath()
                    .build(),
            )
            val entry =
                OssLicense(
                    nameRes = R.string.lic_app_name,
                    license = "MIT",
                    url = "github.com/xihale/easytier-android",
                    textRes = R.raw.license_mit,
                )

            composeRule.setContent {
                EasyTierTheme {
                    LicenseTextDialog(
                        entry = entry,
                        onBack = { backClicked = true },
                        ioDispatcher = trackingDispatcher,
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 15_000) {
                composeRule
                    .onAllNodesWithText("MIT License", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.waitForIdle()

            assertTrue("Expected license read to dispatch on background worker", dispatchedOnWorker.get())
            assertTrue(
                "Expected worker thread prefix 'license-io-worker', got '${workerThreadName.get()}'",
                workerThreadName.get()?.startsWith("license-io-worker") == true,
            )
            composeRule.onNodeWithText(context.getString(R.string.lic_app_name)).assertIsDisplayed()
            composeRule.onNodeWithText("MIT").assertIsDisplayed()
            composeRule.onNodeWithText("MIT License", substring = true).assertIsDisplayed()

            composeRule.onNodeWithText(context.getString(R.string.common_back)).performClick()
            assertTrue(backClicked)
        } finally {
            StrictMode.setThreadPolicy(previousPolicy)
            backingDispatcher.close()
        }
    }

    @Test
    fun licenseTextDialog_handlesMissingResourceWithoutCrashing() {
        val backingDispatcher =
            Executors
                .newSingleThreadExecutor { runnable ->
                    Thread(runnable, "license-missing-worker").apply { isDaemon = true }
                }.asCoroutineDispatcher()
        try {
            val missingEntry =
                OssLicense(
                    nameRes = R.string.lic_app_name,
                    license = "MIT",
                    url = "github.com/xihale/easytier-android",
                    textRes = 0,
                )

            composeRule.setContent {
                EasyTierTheme {
                    LicenseTextDialog(
                        entry = missingEntry,
                        onBack = {},
                        ioDispatcher = backingDispatcher,
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(context.getString(R.string.lic_app_name)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.common_back)).assertIsDisplayed()
        } finally {
            backingDispatcher.close()
        }
    }

    @Test
    fun loadRawTextResource_readsValidResourceAndReturnsEmptyOnMissingResource() =
        runBlocking {
            val dispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "license-helper-worker").apply { isDaemon = true }
                    }.asCoroutineDispatcher()
            try {
                val mitText = loadRawTextResource(context.resources, R.raw.license_mit, dispatcher = dispatcher)
                assertTrue(mitText.contains("MIT License"))

                val missingText = loadRawTextResource(context.resources, 0, dispatcher = dispatcher)
                assertEquals("", missingText)
            } finally {
                dispatcher.close()
            }
        }
}
