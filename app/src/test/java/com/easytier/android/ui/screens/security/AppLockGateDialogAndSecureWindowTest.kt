package com.easytier.android.ui.screens.security

import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.easytier.android.AppLockGateDialog
import com.easytier.android.R
import com.easytier.android.ui.components.AppModalBottomSheet
import com.easytier.android.ui.components.ConfirmDialog
import com.easytier.android.ui.theme.EasyTierTheme
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.LocalGlobalSecureWindowEnabled
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecretAuthFailure
import com.easytier.android.util.SecretAuthenticator
import com.easytier.android.util.SecureWindowController
import com.easytier.android.util.SecureWindowEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class AppLockGateDialogAndSecureWindowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun Window.hasFlagSecure(): Boolean = (attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    @Test
    fun `AppLockGateDialog covers open AppModalBottomSheet in secure Dialog and preserves state after unlock`() {
        var isLocked by mutableStateOf(false)
        var showSheet by mutableStateOf(false)
        var shouldSucceed by mutableStateOf(false)
        var sheetWindow: Window? = null
        var sheetCounterValue = 0

        val fakeAuth =
            SecretAuthenticator { _, _, _, onAuthenticated, onCancelledOrFailed ->
                if (shouldSucceed) onAuthenticated() else onCancelledOrFailed(SecretAuthFailure.UserCancelled)
            }

        composeRule.setContent {
            val globalSecure = isLocked
            GlobalSecureWindowEffect(enabled = globalSecure)
            CompositionLocalProvider(
                LocalGlobalSecureWindowEnabled provides globalSecure,
                LocalSecretAuthenticator provides fakeAuth,
            ) {
                EasyTierTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showSheet) {
                            AppModalBottomSheet(onDismissRequest = { showSheet = false }) {
                                val view = LocalView.current
                                SideEffect {
                                    sheetWindow = (view.parent as? DialogWindowProvider)?.window
                                }
                                val preservedCounter = remember { mutableIntStateOf(42) }
                                sheetCounterValue = preservedCounter.intValue
                                Text("Sheet draft ${preservedCounter.intValue}")
                            }
                        }
                        if (isLocked) {
                            AppLockGateDialog(
                                onUnlockSuccess = { isLocked = false },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        showSheet = true
        composeRule.waitForIdle()

        val capturedSheetWindow = sheetWindow
        assertNotNull("Expected AppModalBottomSheet to have a Dialog window", capturedSheetWindow)
        assertNotEquals(composeRule.activity.window, capturedSheetWindow)
        assertFalse(capturedSheetWindow!!.hasFlagSecure())
        composeRule.onNodeWithText("Sheet draft 42").assertIsDisplayed()

        // Lock engages while sheet is open
        isLocked = true
        composeRule.waitForIdle()

        val lockTitle = composeRule.activity.getString(R.string.app_lock_gate_title)
        val unlockButton = composeRule.activity.getString(R.string.app_lock_gate_unlock_button)
        composeRule.onNodeWithText(lockTitle).assertIsDisplayed()
        val lockDialog = ShadowDialog.getLatestDialog()
        val lockWindow = lockDialog?.window
        assertNotNull("Expected AppLockGateDialog to open a Dialog window", lockWindow)
        assertNotEquals(composeRule.activity.window, lockWindow)
        assertNotEquals(capturedSheetWindow, lockWindow)
        assertTrue(lockWindow!!.hasFlagSecure())
        assertTrue(SecureWindowController.activeCount(lockWindow) >= 1)
        assertTrue(composeRule.activity.window.hasFlagSecure())
        assertTrue(capturedSheetWindow.hasFlagSecure())
        assertTrue(SecureWindowController.activeCount(capturedSheetWindow) >= 1)

        // Pressing back inside the lock Dialog must not dismiss it
        composeRule.runOnIdle {
            (lockDialog as? androidx.activity.ComponentDialog)?.onBackPressedDispatcher?.onBackPressed()
        }
        composeRule.waitForIdle()
        assertTrue(isLocked)
        assertTrue(lockDialog.isShowing)
        composeRule.onNodeWithText(lockTitle).assertIsDisplayed()

        // Unlock succeeds -> lock dialog dismisses and sheet state remains intact
        shouldSucceed = true
        composeRule.onNodeWithText(unlockButton).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertFalse(isLocked)
        composeRule.onNodeWithText(lockTitle).assertDoesNotExist()
        composeRule.onNodeWithText("Sheet draft 42").assertIsDisplayed()
        assertEquals(42, sheetCounterValue)
        assertFalse(composeRule.activity.window.hasFlagSecure())
        assertFalse(capturedSheetWindow.hasFlagSecure())
        assertEquals(0, SecureWindowController.activeCount(capturedSheetWindow))
    }

    @Test
    fun `AppModalBottomSheet propagates global FLAG_SECURE on live toggle`() {
        var screenProtection by mutableStateOf(true)
        var showSheet by mutableStateOf(false)
        var sheetWindow: Window? = null

        composeRule.setContent {
            GlobalSecureWindowEffect(enabled = screenProtection)
            CompositionLocalProvider(LocalGlobalSecureWindowEnabled provides screenProtection) {
                EasyTierTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showSheet) {
                            AppModalBottomSheet(onDismissRequest = { showSheet = false }) {
                                val view = LocalView.current
                                SideEffect {
                                    sheetWindow = (view.parent as? DialogWindowProvider)?.window
                                }
                                Text("Peer details sheet")
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        showSheet = true
        composeRule.waitForIdle()

        val dialogWindow = sheetWindow
        assertNotNull(dialogWindow)
        assertTrue(composeRule.activity.window.hasFlagSecure())
        assertTrue(dialogWindow!!.hasFlagSecure())
        assertEquals(1, SecureWindowController.activeCount(dialogWindow))

        // Toggling screen protection off clears FLAG_SECURE on both Activity and sheet windows
        screenProtection = false
        composeRule.waitForIdle()

        assertFalse(composeRule.activity.window.hasFlagSecure())
        assertFalse(dialogWindow.hasFlagSecure())
        assertEquals(0, SecureWindowController.activeCount(dialogWindow))

        // Toggling screen protection back on re-secures the open sheet immediately
        screenProtection = true
        composeRule.waitForIdle()

        assertTrue(composeRule.activity.window.hasFlagSecure())
        assertTrue(dialogWindow.hasFlagSecure())
        assertEquals(1, SecureWindowController.activeCount(dialogWindow))
    }

    @Test
    fun `AppModalBottomSheet keeps FLAG_SECURE when global protection turns off while local SecureWindowEffect is active`() {
        var screenProtection by mutableStateOf(true)
        var localSecure by mutableStateOf(true)
        var showSheet by mutableStateOf(false)
        var sheetWindow: Window? = null
        val fakeOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
                override val lifecycle: Lifecycle get() = registry
            }

        composeRule.setContent {
            GlobalSecureWindowEffect(enabled = screenProtection)
            CompositionLocalProvider(LocalGlobalSecureWindowEnabled provides screenProtection) {
                EasyTierTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showSheet) {
                            AppModalBottomSheet(onDismissRequest = { showSheet = false }) {
                                val view = LocalView.current
                                SideEffect {
                                    sheetWindow = (view.parent as? DialogWindowProvider)?.window
                                }
                                SecureWindowEffect(enabled = localSecure, lifecycleOwner = fakeOwner)
                                Text("Sensitive export sheet")
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        showSheet = true
        composeRule.waitForIdle()

        val dialogWindow = sheetWindow
        assertNotNull(dialogWindow)
        assertTrue(dialogWindow!!.hasFlagSecure())
        assertEquals(2, SecureWindowController.activeCount(dialogWindow))

        // Disabling global screen protection releases only the global token; local token keeps FLAG_SECURE
        screenProtection = false
        composeRule.waitForIdle()

        assertTrue(dialogWindow.hasFlagSecure())
        assertEquals(1, SecureWindowController.activeCount(dialogWindow))

        // Disabling local SecureWindowEffect clears FLAG_SECURE
        localSecure = false
        composeRule.waitForIdle()

        assertFalse(dialogWindow.hasFlagSecure())
        assertEquals(0, SecureWindowController.activeCount(dialogWindow))
    }

    @Test
    fun `ConfirmDialog propagates global FLAG_SECURE on live toggle`() {
        var screenProtection by mutableStateOf(true)
        var showDialog by mutableStateOf(false)

        composeRule.setContent {
            GlobalSecureWindowEffect(enabled = screenProtection)
            CompositionLocalProvider(LocalGlobalSecureWindowEnabled provides screenProtection) {
                EasyTierTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showDialog) {
                            ConfirmDialog(
                                title = "Confirm title",
                                text = "Confirm body",
                                onConfirm = {},
                                onDismiss = { showDialog = false },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        showDialog = true
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Confirm title").assertIsDisplayed()
        val dialogWindow = ShadowDialog.getLatestDialog()?.window
        assertNotNull(dialogWindow)
        assertTrue(composeRule.activity.window.hasFlagSecure())
        assertTrue(dialogWindow!!.hasFlagSecure())
        assertEquals(1, SecureWindowController.activeCount(dialogWindow))

        screenProtection = false
        composeRule.waitForIdle()

        assertFalse(composeRule.activity.window.hasFlagSecure())
        assertFalse(dialogWindow.hasFlagSecure())
        assertEquals(0, SecureWindowController.activeCount(dialogWindow))
    }
}
