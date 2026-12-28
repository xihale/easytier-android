package com.easytier.android.ui.screens.toml

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.screens.editor.NetworkSecretField
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthenticator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SecretLockComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @org.junit.Before
    fun clearFileProviderCache() {
        val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        field.isAccessible = true
        val cache = field.get(null) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle
            get() = registry
    }

    private class FakeSecretAuthenticator(
        var allow: Boolean = true,
    ) : SecretAuthenticator {
        var promptCount: Int = 0

        override fun authenticate(
            context: Context,
            title: String,
            subtitle: String?,
            onAuthenticated: () -> Unit,
            onCancelledOrFailed: () -> Unit,
        ) {
            promptCount++
            if (allow) onAuthenticated() else onCancelledOrFailed()
        }
    }

    private class RecordingClipboard : Clipboard {
        var lastEntry: ClipEntry? = null
        var setCalls: Int = 0

        override suspend fun getClipEntry(): ClipEntry? = lastEntry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            setCalls++
            lastEntry = clipEntry
        }

        override val nativeClipboard: NativeClipboard
            get() =
                ApplicationProvider
                    .getApplicationContext<Context>()
                    .getSystemService(ClipboardManager::class.java)
    }

    private fun isActivityWindowSecure(): Boolean =
        (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    private fun sampleNetworkWithSecret(): SavedNetwork =
        SavedNetwork(
            id = "net-secret",
            config =
                NetworkConfig(
                    networkName = "home-mesh",
                    networkSecret = "et_9f4a2c8b1d7e",
                    networkingMethod = NetworkingMethod.Standalone,
                ),
        )

    @Test
    fun `redactTomlSecrets masks non-empty network_secret and preserves empty`() {
        val toml =
            """
            [network_identity]
            network_name = "home-mesh"
            network_secret = "super\"secret"
            """.trimIndent()
        assertTrue(hasTomlSecret(toml))
        val redacted = redactTomlSecrets(toml)
        assertFalse(redacted.contains("super"))
        assertTrue(redacted.contains("network_secret = \"$REDACTED_SECRET_PLACEHOLDER\""))

        val emptySecretToml =
            """
            [network_identity]
            network_name = "open-mesh"
            network_secret = ""
            """.trimIndent()
        assertFalse(hasTomlSecret(emptySecretToml))
        assertEquals(emptySecretToml, redactTomlSecrets(emptySecretToml))
    }

    @Test
    fun `NetworkSecretField gates reveal behind auth, sets FLAG_SECURE, and resets on ON_STOP`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val fakeLifecycle = FakeLifecycleOwner()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val showCd = context.getString(R.string.editor_show)
        val hideCd = context.getString(R.string.editor_hide)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalSecretAuthenticator provides fakeAuth,
                    LocalLifecycleOwner provides fakeLifecycle,
                ) {
                    NetworkSecretField(
                        networkSecret = "my-mesh-secret",
                        update = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(isActivityWindowSecure())

        // Cancelled auth keeps field masked and window un-flagged
        composeRule.onNodeWithContentDescription(showCd).performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeAuth.promptCount)
        composeRule.onNodeWithContentDescription(showCd).assertIsDisplayed()
        assertFalse(isActivityWindowSecure())

        // Successful auth reveals secret and enables FLAG_SECURE
        fakeAuth.allow = true
        composeRule.onNodeWithContentDescription(showCd).performClick()
        composeRule.waitForIdle()
        assertEquals(2, fakeAuth.promptCount)
        composeRule.onNodeWithContentDescription(hideCd).assertIsDisplayed()
        assertTrue(isActivityWindowSecure())

        // ON_STOP resets secret to masked and clears FLAG_SECURE
        composeRule.runOnUiThread {
            fakeLifecycle.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(showCd).assertIsDisplayed()
        assertFalse(isActivityWindowSecure())
    }

    @Test
    fun `NetworkSecretField allows toggling empty secret without prompting`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val showCd = context.getString(R.string.editor_show)
        val hideCd = context.getString(R.string.editor_hide)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                    NetworkSecretField(
                        networkSecret = null,
                        update = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(showCd).performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeAuth.promptCount)
        composeRule.onNodeWithContentDescription(hideCd).assertIsDisplayed()
        assertTrue(isActivityWindowSecure())

        // Hiding clears FLAG_SECURE without prompting
        composeRule.onNodeWithContentDescription(hideCd).performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeAuth.promptCount)
        assertFalse(isActivityWindowSecure())
    }

    @Test
    fun `TomlIoScreen masks secret by default, gates export once per session, sets FLAG_SECURE and EXTRA_IS_SENSITIVE`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val fakeLifecycle = FakeLifecycleOwner()
        val clipboard = RecordingClipboard()
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalSecretAuthenticator provides fakeAuth,
                    LocalLifecycleOwner provides fakeLifecycle,
                    LocalClipboard provides clipboard,
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = listOf(sampleNetworkWithSecret()),
                            onBack = {},
                            onImported = {},
                            initialMode = TomlIoMode.Export,
                            initialNetworkId = "net-secret",
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("home-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // Default state: secret masked, lock banner shown, FLAG_SECURE off
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertIsDisplayed()
        composeRule.onNodeWithText(REDACTED_SECRET_PLACEHOLDER, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("et_9f4a2c8b1d7e", substring = true).assertDoesNotExist()
        assertFalse(isActivityWindowSecure())

        // Denied auth on Copy blocks clipboard write and keeps Copy label unchanged
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeAuth.promptCount)
        assertEquals(0, clipboard.setCalls)
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertIsDisplayed()
        assertFalse(isActivityWindowSecure())

        // Denied auth on QR blocks opening QR sheet
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).performClick()
        composeRule.waitForIdle()
        assertEquals(2, fakeAuth.promptCount)
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertDoesNotExist()

        // Allow auth -> Unlock reveals plaintext and sets FLAG_SECURE
        fakeAuth.allow = true
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_unlock)).performClick()
        composeRule.waitForIdle()
        assertEquals(3, fakeAuth.promptCount)
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_unlocked_title)).assertIsDisplayed()
        composeRule.onNodeWithText("et_9f4a2c8b1d7e", substring = true).assertIsDisplayed()
        assertTrue(isActivityWindowSecure())

        // Session already unlocked -> Copy executes without re-prompting and marks EXTRA_IS_SENSITIVE
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).performClick()
        composeRule.waitForIdle()
        assertEquals(3, fakeAuth.promptCount)
        assertEquals(1, clipboard.setCalls)
        val clipData = clipboard.lastEntry?.clipData
        assertNotNull(clipData)
        assertTrue(
            clipData!!
                .getItemAt(0)
                .text
                .toString()
                .contains("et_9f4a2c8b1d7e"),
        )
        assertTrue(clipData.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)

        // Session already unlocked -> QR sheet opens without re-prompting
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).performClick()
        composeRule.waitForIdle()
        assertEquals(3, fakeAuth.promptCount)
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()
        assertTrue(isActivityWindowSecure())

        // ON_STOP -> ON_START -> ON_RESUME resets exportUnlocked, dismisses QR sheet, and clears FLAG_SECURE
        fakeAuth.allow = false
        composeRule.runOnUiThread {
            fakeLifecycle.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            fakeLifecycle.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            fakeLifecycle.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertFalse(isActivityWindowSecure())
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertIsDisplayed()
        composeRule.onNodeWithText("et_9f4a2c8b1d7e", substring = true).assertDoesNotExist()

        // Tapping QR export again requires re-authentication and stays closed when denied
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).performClick()
        composeRule.waitForIdle()
        assertEquals(4, fakeAuth.promptCount)
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertDoesNotExist()
    }

    @Test
    fun `TomlIoScreen gates bulk ZIP share behind export unlock before writing cache or launching chooser`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val fakeLifecycle = FakeLifecycleOwner()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zipCacheDir = File(context.cacheDir, ZIP_EXPORT_CACHE_DIR)
        zipCacheDir.deleteRecursively()

        val secondNetwork =
            SavedNetwork(
                id = "net-secret-2",
                config =
                    NetworkConfig(
                        networkName = "office-mesh",
                        networkSecret = "et_office_secret_42",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        try {
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(
                        LocalSecretAuthenticator provides fakeAuth,
                        LocalLifecycleOwner provides fakeLifecycle,
                    ) {
                        Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                            TomlIoScreen(
                                networks = listOf(sampleNetworkWithSecret(), secondNetwork),
                                onBack = {},
                                onImported = {},
                                initialMode = TomlIoMode.Export,
                                initialNetworkId = "net-secret",
                            )
                        }
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText("home-mesh.toml").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // Switch to bulk ZIP export mode and wait for archive generation
            composeRule.onNodeWithText(context.getString(R.string.toml_export_all)).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule
                    .onAllNodesWithText("office-mesh.toml")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.waitForIdle()

            // ZIP scope with secrets shows ExportSecretLockBanner and Share/Save bottom bar
            composeRule.onNodeWithText(context.getString(R.string.toml_zip_secret_locked_title)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.toml_share)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.common_save)).assertIsDisplayed()
            composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.common_copy)).assertDoesNotExist()

            val shadowActivity = Shadows.shadowOf(composeRule.activity)
            val shareCd = context.getString(R.string.toml_share)

            // Denied auth: prompts once, writes zero .zip files, launches no intent, keeps FLAG_SECURE off
            composeRule.onNodeWithContentDescription(shareCd).performClick()
            composeRule.waitForIdle()
            assertEquals(1, fakeAuth.promptCount)
            val deniedZipFiles = zipCacheDir.listFiles { file -> file.extension == "zip" }.orEmpty()
            assertTrue("Expected no ZIP files written when auth is denied", deniedZipFiles.isEmpty())
            assertNull(shadowActivity.nextStartedActivity)
            assertFalse(isActivityWindowSecure())

            // Allowed auth via bottom-bar Share: unlocks session, writes ZIP cache file, and launches ACTION_CHOOSER
            fakeAuth.allow = true
            composeRule.onNodeWithText(shareCd).performClick()
            var chooserIntent: Intent? = null
            val firstDeadlineMs = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < firstDeadlineMs) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                chooserIntent = shadowActivity.nextStartedActivity
                if (chooserIntent != null) break
                Thread.sleep(25L)
            }
            composeRule.waitForIdle()

            assertEquals(2, fakeAuth.promptCount)
            assertTrue(isActivityWindowSecure())
            composeRule.onNodeWithText(context.getString(R.string.toml_zip_secret_unlocked_title)).assertIsDisplayed()
            val allowedZipFiles = zipCacheDir.listFiles { file -> file.extension == "zip" }.orEmpty()
            assertTrue("Expected ZIP file written after auth succeeds", allowedZipFiles.isNotEmpty())
            assertEquals(Intent.ACTION_CHOOSER, chooserIntent?.action)
            val targetIntent = chooserIntent?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_INTENT, Intent::class.java) }
            assertNotNull(targetIntent)
            assertEquals(Intent.ACTION_SEND, targetIntent?.action)
            assertEquals("application/zip", targetIntent?.type)
            val streamUri = targetIntent?.let { IntentCompat.getParcelableExtra(it, Intent.EXTRA_STREAM, Uri::class.java) }
            assertNotNull(streamUri)

            // Already unlocked in same session: sharing again via top bar does not re-prompt
            composeRule.onNodeWithContentDescription(shareCd).performClick()
            var secondChooserIntent: Intent? = null
            val secondDeadlineMs = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < secondDeadlineMs) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                secondChooserIntent = shadowActivity.nextStartedActivity
                if (secondChooserIntent != null) break
                Thread.sleep(25L)
            }
            composeRule.waitForIdle()
            assertEquals(2, fakeAuth.promptCount)
            assertEquals(Intent.ACTION_CHOOSER, secondChooserIntent?.action)
        } finally {
            zipCacheDir.deleteRecursively()
        }
    }

    @Test
    fun `TomlIoScreen exports secret-free single network without lock banner or biometric prompt`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val clipboard = RecordingClipboard()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val openNetwork =
            SavedNetwork(
                id = "net-open",
                config =
                    NetworkConfig(
                        networkName = "open-mesh",
                        networkSecret = null,
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
            )

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(
                    LocalSecretAuthenticator provides fakeAuth,
                    LocalClipboard provides clipboard,
                ) {
                    Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                        TomlIoScreen(
                            networks = listOf(openNetwork),
                            onBack = {},
                            onImported = {},
                            initialMode = TomlIoMode.Export,
                            initialNetworkId = openNetwork.id,
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("open-mesh.toml").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // No lock banner and FLAG_SECURE off
        composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertDoesNotExist()
        assertFalse(isActivityWindowSecure())

        // Copy completes immediately without biometric prompt
        composeRule.onNodeWithText(context.getString(R.string.common_copy)).performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeAuth.promptCount)
        assertEquals(1, clipboard.setCalls)
        assertFalse(isActivityWindowSecure())

        // Share launches chooser immediately without biometric prompt
        val shadowActivity = Shadows.shadowOf(composeRule.activity)
        composeRule.onNodeWithContentDescription(context.getString(R.string.toml_share)).performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeAuth.promptCount)
        assertEquals(Intent.ACTION_CHOOSER, shadowActivity.nextStartedActivity?.action)

        // QR Code opens sheet immediately without biometric prompt
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_action)).performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeAuth.promptCount)
        composeRule.onNodeWithText(context.getString(R.string.toml_qr_export_title)).assertIsDisplayed()
    }

    @Test
    fun `TomlIoScreen exports secret-free bulk ZIP without lock banner or biometric prompt`() {
        val fakeAuth = FakeSecretAuthenticator(allow = false)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val zipCacheDir = File(context.cacheDir, ZIP_EXPORT_CACHE_DIR)
        zipCacheDir.deleteRecursively()

        val openNetworks =
            listOf(
                SavedNetwork(
                    id = "open-1",
                    config = NetworkConfig(networkName = "open-a", networkSecret = null),
                ),
                SavedNetwork(
                    id = "open-2",
                    config = NetworkConfig(networkName = "open-b", networkSecret = ""),
                ),
            )

        try {
            composeRule.setContent {
                EasyTierTheme {
                    CompositionLocalProvider(LocalSecretAuthenticator provides fakeAuth) {
                        Box(Modifier.size(width = 400.dp, height = 800.dp)) {
                            TomlIoScreen(
                                networks = openNetworks,
                                onBack = {},
                                onImported = {},
                                initialMode = TomlIoMode.Export,
                                initialNetworkId = "open-1",
                            )
                        }
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText("open-a.toml").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(context.getString(R.string.toml_export_all)).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText("open-b.toml").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // No lock banner shown when archive has no secrets
            composeRule.onNodeWithText(context.getString(R.string.toml_zip_secret_locked_title)).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(R.string.toml_secret_locked_title)).assertDoesNotExist()
            assertFalse(isActivityWindowSecure())

            // Bottom-bar Share exports ZIP immediately with zero biometric prompts
            val shadowActivity = Shadows.shadowOf(composeRule.activity)
            composeRule.onNodeWithText(context.getString(R.string.toml_share)).performClick()
            var chooserIntent: Intent? = null
            val deadlineMs = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadlineMs) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                chooserIntent = shadowActivity.nextStartedActivity
                if (chooserIntent != null) break
                Thread.sleep(25L)
            }
            composeRule.waitForIdle()

            assertEquals(0, fakeAuth.promptCount)
            assertFalse(isActivityWindowSecure())
            assertEquals(Intent.ACTION_CHOOSER, chooserIntent?.action)
        } finally {
            zipCacheDir.deleteRecursively()
        }
    }
}
