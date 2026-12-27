package com.easytier.android.ui.screens.networks

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.R
import com.easytier.android.data.network.RemoteTomlFetchError
import com.easytier.android.data.network.RemoteTomlFetchResult
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class UrlImportDialogComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `dialog defers validation while typing and validates non-https URL on submit`() {
        var fetchCalls = 0

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = {},
                    fetchToml = {
                        fetchCalls++
                        RemoteTomlFetchResult.Success("")
                    },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.url_import_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("url_import_input").assertIsFocused()
        composeRule.onNodeWithTag("url_import_submit").assertIsNotEnabled()

        composeRule.onNodeWithTag("url_import_input").performTextInput("http://example.com/net.toml")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("url_import_error").assertDoesNotExist()
        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled()

        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_https_required))
            .assertIsDisplayed()
        assertEquals(0, fetchCalls)

        composeRule.onNodeWithTag("url_import_input").performTextInput("x")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("url_import_error").assertDoesNotExist()
    }

    @Test
    fun `paste button shows validation error immediately for invalid URL and clears on edit`() {
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.setPrimaryClip(
            ClipData.newPlainText("url", "http://insecure.example.com/net.toml"),
        )

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = {},
                    fetchToml = { RemoteTomlFetchResult.Success("") },
                )
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(R.string.url_import_paste_cd)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("url_import_input")
            .assertTextContains("http://insecure.example.com/net.toml")
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_https_required))
            .assertIsDisplayed()

        composeRule.onNodeWithTag("url_import_input").performTextInput("s")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("url_import_error").assertDoesNotExist()
    }

    @Test
    fun `paste button populates URL from clipboard and enables Fetch`() {
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.setPrimaryClip(
            ClipData.newPlainText("url", "https://config.example.com/office-mesh.toml"),
        )

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = {},
                    fetchToml = { RemoteTomlFetchResult.Success("network_name = \"office-mesh\"") },
                )
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(R.string.url_import_paste_cd)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("url_import_input")
            .assertTextContains("https://config.example.com/office-mesh.toml")
        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled()
    }

    @Test
    fun `successful fetch passes downloaded TOML to onFetched`() {
        val fetchedToml = "[network_identity]\nnetwork_name = \"office-mesh\""
        var receivedToml: String? = null
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            EasyTierTheme {
                if (showDialog) {
                    UrlImportDialog(
                        onDismiss = { showDialog = false },
                        onFetched = { toml ->
                            showDialog = false
                            receivedToml = toml
                        },
                        fetchToml = { RemoteTomlFetchResult.Success(fetchedToml) },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag("url_import_input")
            .performTextInput("https://config.example.com/office-mesh.toml")
        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(fetchedToml, receivedToml)
        assertFalse(showDialog)
    }

    @Test
    fun `fetch error keeps dialog open with actionable message and allows retry`() {
        var attempt = 0
        var receivedToml: String? = null

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = { receivedToml = it },
                    fetchToml = {
                        attempt++
                        if (attempt == 1) {
                            RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(502))
                        } else {
                            RemoteTomlFetchResult.Success("network_name = \"recovered\"")
                        }
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("url_import_input")
            .performTextInput("https://config.example.com/office-mesh.toml")
        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_http, 502))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_action_retry))
            .assertIsDisplayed()
        assertNull(receivedToml)

        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        assertEquals("network_name = \"recovered\"", receivedToml)
        assertEquals(2, attempt)
    }

    @Test
    fun `canceling mid-request cancels coroutine, keeps dialog and URL, and second cancel dismisses`() {
        val gate = CompletableDeferred<RemoteTomlFetchResult>()
        var cancelled = false
        var receivedToml: String? = null
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            EasyTierTheme {
                if (showDialog) {
                    UrlImportDialog(
                        onDismiss = { showDialog = false },
                        onFetched = { receivedToml = it },
                        fetchToml = {
                            try {
                                gate.await()
                            } catch (e: CancellationException) {
                                cancelled = true
                                throw e
                            }
                        },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag("url_import_input")
            .performTextInput("https://config.example.com/slow.toml")
        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("url_import_loading").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        composeRule.waitForIdle()

        gate.complete(RemoteTomlFetchResult.Success("network_name = \"late\""))
        composeRule.waitForIdle()

        assertTrue(showDialog)
        assertTrue(cancelled)
        assertNull(receivedToml)
        composeRule.onNodeWithTag("url_import_loading").assertDoesNotExist()
        composeRule
            .onNodeWithTag("url_import_input")
            .assertIsEnabled()
            .assertTextContains("https://config.example.com/slow.toml")
        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled()

        composeRule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        composeRule.waitForIdle()

        assertFalse(showDialog)
    }

    @Test
    fun `state restoration preserves typed URL, validation error, and retryable fetch error`() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = {},
                    fetchToml = { RemoteTomlFetchResult.Failure(RemoteTomlFetchError.HttpError(503)) },
                )
            }
        }

        composeRule
            .onNodeWithTag("url_import_input")
            .performTextInput("https://config.example.com/restore.toml")
        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_http, 503))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_action_retry))
            .assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("url_import_input")
            .assertTextContains("https://config.example.com/restore.toml")
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_http, 503))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_action_retry))
            .assertIsDisplayed()
    }

    @Test
    fun `state restoration preserves validation error after invalid submit`() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    onDismiss = {},
                    onFetched = {},
                    fetchToml = { RemoteTomlFetchResult.Success("") },
                )
            }
        }

        composeRule
            .onNodeWithTag("url_import_input")
            .performTextInput("http://config.example.com/restore.toml")
        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_https_required))
            .assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("url_import_input")
            .assertTextContains("http://config.example.com/restore.toml")
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_https_required))
            .assertIsDisplayed()
    }

    @Test
    fun `initialUrl pre-fills valid https URL without auto-fetching until user taps Fetch`() {
        val sharedUrl = "https://config.example.com/shared-office.toml"
        val fetchedToml = "[network_identity]\nnetwork_name = \"shared-office\""
        var fetchCalls = 0
        var receivedToml: String? = null

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    initialUrl = sharedUrl,
                    onDismiss = {},
                    onFetched = { receivedToml = it },
                    fetchToml = { requestedUrl ->
                        fetchCalls++
                        assertEquals(sharedUrl, requestedUrl)
                        RemoteTomlFetchResult.Success(fetchedToml)
                    },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("url_import_input").assertTextContains(sharedUrl)
        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled()
        assertEquals(0, fetchCalls)
        assertNull(receivedToml)

        composeRule.onNodeWithTag("url_import_submit").performClick()
        composeRule.waitForIdle()

        assertEquals(1, fetchCalls)
        assertEquals(fetchedToml, receivedToml)
    }

    @Test
    fun `initialUrl with http scheme immediately shows https required error and allows editing to https`() {
        val httpUrl = "http://example.com/net.toml"
        val httpsUrl = "https://example.com/net.toml"
        var fetchCalls = 0
        var receivedToml: String? = null

        composeRule.setContent {
            EasyTierTheme {
                UrlImportDialog(
                    initialUrl = httpUrl,
                    onDismiss = {},
                    onFetched = { receivedToml = it },
                    fetchToml = { requestedUrl ->
                        fetchCalls++
                        assertEquals(httpsUrl, requestedUrl)
                        RemoteTomlFetchResult.Success("network_name = \"edited\"")
                    },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("url_import_input").assertTextContains(httpUrl)
        composeRule
            .onNodeWithText(context.getString(R.string.url_import_error_https_required))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("url_import_submit").assertIsNotEnabled()
        assertEquals(0, fetchCalls)

        composeRule.onNodeWithTag("url_import_input").performTextReplacement(httpsUrl)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("url_import_submit").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(1, fetchCalls)
        assertEquals("network_name = \"edited\"", receivedToml)
    }
}
