package com.easytier.android.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.BuildConfig
import com.easytier.android.EasyTierApp
import com.easytier.android.R
import com.easytier.android.data.update.ReleaseInfo
import com.easytier.android.data.update.UpdateCheckResult
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class SettingsAboutComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeClipboard : Clipboard {
        var lastCopied: String? = null

        override suspend fun getClipEntry(): ClipEntry? = null

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            lastCopied =
                clipEntry
                    ?.clipData
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
        }

        override val nativeClipboard: NativeClipboard
            get() = error("nativeClipboard not used in test")
    }

    @Test
    fun `AboutHeader displays core version, copies metadata to clipboard, and shows snackbar`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val clipboard = FakeClipboard()
        val expectedVersionBadge =
            app.getString(
                R.string.about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.EASYTIER_CORE_VERSION,
            )
        val expectedSnackbar = app.getString(R.string.about_version_copied_snackbar)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    SettingsScreen()
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(expectedVersionBadge).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText(expectedVersionBadge).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(expectedVersionBadge).performClick()
        composeRule.waitForIdle()

        val copied = clipboard.lastCopied.orEmpty()
        assertTrue("Copied text should include app version: $copied", copied.contains(BuildConfig.VERSION_NAME))
        assertTrue(
            "Copied text should include core version: $copied",
            copied.contains(BuildConfig.EASYTIER_CORE_VERSION),
        )
        assertTrue(
            "Copied text should include Android SDK: $copied",
            copied.contains(Build.VERSION.SDK_INT.toString()),
        )
        assertEquals(formatAboutVersionCopyText(), copied)

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(expectedSnackbar).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedSnackbar).assertIsDisplayed()
    }

    @Test
    fun `ReportBug is searchable and opens GitHub new issue URL on click`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val haystacks = buildAppSettingHaystacks(app.resources)
        val matches =
            filterAppSettings(
                query = "bug",
                enableSocks5 = false,
                staticHaystacks = haystacks,
            )
        assertTrue(
            "Search for 'bug' should include AppSettingId.ReportBug",
            matches.any { it.id == AppSettingId.ReportBug },
        )

        val reportBugLabel = app.getString(R.string.settings_report_bug)
        val searchCd = app.getString(R.string.common_search)

        composeRule.setContent {
            EasyTierTheme {
                SettingsScreen()
            }
        }

        composeRule.onNodeWithContentDescription(searchCd).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("bug")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(reportBugLabel).assertIsDisplayed()
        composeRule.onNodeWithText(reportBugLabel).performClick()
        composeRule.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, startedIntent?.action)
        val expectedUri = buildReportBugUri()
        assertEquals(expectedUri, startedIntent?.data)
        assertTrue(
            "Expected GitHub new issue URL with prefilled body, got ${startedIntent?.dataString}",
            startedIntent?.dataString?.startsWith("$REPORT_BUG_URL?body=") == true,
        )
        assertEquals(formatAboutVersionCopyText(), startedIntent?.data?.getQueryParameter("body"))
    }

    @Test
    fun `ReportBug shows snackbar when no browser can handle ACTION_VIEW`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val reportBugLabel = app.getString(R.string.settings_report_bug)
        val expectedError = app.getString(R.string.settings_open_link_failed)

        composeRule.setContent {
            EasyTierTheme {
                val hostContext = LocalContext.current
                val failingContext =
                    remember(hostContext) {
                        object : ContextWrapper(hostContext) {
                            override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No browser installed")
                        }
                    }
                CompositionLocalProvider(LocalContext provides failingContext) {
                    SettingsScreen()
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(reportBugLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(reportBugLabel).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    @Test
    fun `ProjectHome shows snackbar when no browser can handle ACTION_VIEW`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val projectHomeLabel = app.getString(R.string.settings_project_home)
        val expectedError = app.getString(R.string.settings_open_link_failed)

        composeRule.setContent {
            EasyTierTheme {
                val hostContext = LocalContext.current
                val failingContext =
                    remember(hostContext) {
                        object : ContextWrapper(hostContext) {
                            override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No browser installed")
                        }
                    }
                CompositionLocalProvider(LocalContext provides failingContext) {
                    SettingsScreen()
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(projectHomeLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(projectHomeLabel).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    @Test
    fun `InAppUpdateDialog onOpenBrowser shows snackbar when no browser can handle ACTION_VIEW`() {
        val app = ApplicationProvider.getApplicationContext<EasyTierApp>()
        val checkUpdateLabel = app.getString(R.string.settings_check_update)
        val openReleaseLabel = app.getString(R.string.update_open_release)
        val expectedError = app.getString(R.string.settings_open_link_failed)
        val release =
            ReleaseInfo(
                version = "9.9.9",
                url = "https://github.com/xihale/easytier-android/releases/tag/v9.9.9",
                notes = "Test release notes",
            )
        val vm =
            SettingsViewModel(
                repoProvider = { app.container.settingsRepository },
                apkUpdaterProvider = { app.container.apkUpdater },
                checkUpdateAction = { UpdateCheckResult.Newer(release) },
                recordUpdateCheckAction = { _, _, _ -> },
                serviceRunningProvider = { MutableStateFlow(false) },
            )

        composeRule.setContent {
            EasyTierTheme {
                val hostContext = LocalContext.current
                val failingContext =
                    remember(hostContext) {
                        object : ContextWrapper(hostContext) {
                            override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No browser installed")
                        }
                    }
                CompositionLocalProvider(LocalContext provides failingContext) {
                    SettingsScreen(vm = vm)
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(checkUpdateLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(checkUpdateLabel).performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(openReleaseLabel).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(openReleaseLabel).performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
    }
}
