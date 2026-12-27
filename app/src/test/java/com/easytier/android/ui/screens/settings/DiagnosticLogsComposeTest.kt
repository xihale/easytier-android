package com.easytier.android.ui.screens.settings

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.easytier.android.core.diagnostics.DiagnosticLogEntry
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.diagnostics.LogSourceTab
import com.easytier.android.core.diagnostics.ProcessLogcatBuffer
import com.easytier.android.core.diagnostics.ProcessLogcatReader
import com.easytier.android.ui.screens.status.StatusScreenContent
import com.easytier.android.ui.screens.status.StatusUiState
import com.easytier.android.ui.theme.EasyTierTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xhdpi")
class DiagnosticLogsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `diagnostic logs screen filters by severity and clears buffer`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Instance mesh-a started")
        store.append(DiagnosticLogLevel.WARN, "EasyTierVpnService", "Skipped invalid route")
        store.append(DiagnosticLogLevel.ERROR, "VpnController", "Public server unreachable")

        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(
                    uiState = uiState,
                    onSelectSeverity = vm::setSeverityFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onClear = vm::clearLogs,
                )
            }
        }

        composeRule.onNodeWithText("Instance mesh-a started").assertIsDisplayed()
        composeRule.onNodeWithText("Public server unreachable").assertIsDisplayed()

        // Filter to Error only
        composeRule.onNodeWithText("Error").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Public server unreachable").assertIsDisplayed()
        composeRule.onNodeWithText("Instance mesh-a started").assertDoesNotExist()
        composeRule.onNodeWithText("Skipped invalid route").assertDoesNotExist()

        // Clear logs via overflow menu (confirm dialog)
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear logs").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear diagnostic logs?").assertIsDisplayed()
        composeRule.onNodeWithText("Clear").performClick()
        composeRule.waitForIdle()
        assertEquals(0, store.snapshot().size)
        composeRule.onNodeWithText("No diagnostic logs yet").assertIsDisplayed()
    }

    @Test
    fun `status screen error state shows view logs button and triggers navigation callback`() {
        var openedLogs = false
        val rxHistory = MutableStateFlow<List<Long>>(emptyList())
        val txHistory = MutableStateFlow<List<Long>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                StatusScreenContent(
                    uiState = StatusUiState(errorMessage = "Failed to bind TUN interface"),
                    serviceRunning = false,
                    isNetworkAvailable = true,
                    rxRateHistory = rxHistory,
                    txRateHistory = txHistory,
                    onOpenLogs = { openedLogs = true },
                )
            }
        }

        composeRule.onNodeWithText("Failed to bind TUN interface").assertIsDisplayed()
        composeRule.onNodeWithText("View diagnostic logs").assertIsDisplayed().performClick()
        assertTrue(openedLogs)
    }

    @Test
    fun `status screen non-error empty state hides view logs button`() {
        val rxHistory = MutableStateFlow<List<Long>>(emptyList())
        val txHistory = MutableStateFlow<List<Long>>(emptyList())

        composeRule.setContent {
            EasyTierTheme {
                StatusScreenContent(
                    uiState = StatusUiState(errorMessage = null),
                    serviceRunning = false,
                    isNetworkAvailable = true,
                    rxRateHistory = rxHistory,
                    txRateHistory = txHistory,
                )
            }
        }

        composeRule.onNodeWithText("View diagnostic logs").assertDoesNotExist()
    }

    @Test
    fun `copy all formats entries off the main thread and copies exact formatted output`() {
        val store = DiagnosticLogStore()
        store.updateKnownSecrets(listOf("copy-secret-123"))
        store.append(
            level = DiagnosticLogLevel.INFO,
            tag = "EasyTierEngine",
            message = "Started mesh with copy-secret-123",
            timestampMs = 1_700_000_000_000L,
        )
        store.append(
            level = DiagnosticLogLevel.ERROR,
            tag = "VpnController",
            message = "Peer timeout",
            timestampMs = 1_700_000_001_000L,
        )

        val expectedText = DiagnosticLogStore.formatEntries(store.snapshot(), store.currentKnownSecrets())
        val formattingThread = AtomicReference<Thread?>(null)
        val copiedEntry = AtomicReference<ClipEntry?>(null)

        val fakeClipboard =
            object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry? = copiedEntry.get()

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    copiedEntry.set(clipEntry)
                }

                override val nativeClipboard: NativeClipboard
                    get() =
                        ApplicationProvider
                            .getApplicationContext<Context>()
                            .getSystemService(ClipboardManager::class.java)
            }

        val vm =
            object : DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined) {
                override fun formatVisibleForCopy(entries: List<DiagnosticLogEntry>): String {
                    formattingThread.set(Thread.currentThread())
                    return super.formatVisibleForCopy(entries)
                }
            }

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copy all").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { copiedEntry.get() != null }

        val mainThread = Looper.getMainLooper().thread
        val workerThread = formattingThread.get()
        assertNotNull("Expected formatVisibleForCopy to be invoked", workerThread)
        assertNotEquals("Copy All formatting must run off the main thread", mainThread, workerThread)
        val clipData = copiedEntry.get()!!.clipData
        assertEquals(expectedText, clipData.getItemAt(0).text?.toString())
        assertTrue(
            "Diagnostic log copy must mark EXTRA_IS_SENSITIVE",
            clipData.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
    }

    @Test
    fun `empty and filtered empty states guard top bar actions`() {
        val store = DiagnosticLogStore()
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(
                    uiState = uiState,
                    onSelectSeverity = vm::setSeverityFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onClear = vm::clearLogs,
                )
            }
        }

        composeRule.onNodeWithContentDescription("Save to device").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Share as file").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copy all").assertIsNotEnabled()
        composeRule.onNodeWithText("Clear logs").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()

        // Add an INFO entry, then filter to Error so visibleEntries is empty while totalCount > 0
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Started mesh")
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Save to device").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Share as file").assertIsEnabled()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copy all").assertIsEnabled()
        composeRule.onNodeWithText("Clear logs").assertIsEnabled()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Error").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Save to device").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Share as file").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copy all").assertIsNotEnabled()
        composeRule.onNodeWithText("Clear logs").assertIsEnabled()
    }

    @Test
    fun `clear confirmation dialog cancels without clearing and confirms to clear`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "First entry")
        store.append(DiagnosticLogLevel.WARN, "EasyTierVpnService", "Second entry")
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(
                    uiState = uiState,
                    onClear = vm::clearLogs,
                )
            }
        }

        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear logs").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear diagnostic logs?").assertIsDisplayed()
        composeRule.onNodeWithText("This will permanently remove all 2 buffered log entries.").assertIsDisplayed()

        // Cancel preserves buffered entries
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear diagnostic logs?").assertDoesNotExist()
        assertEquals(2, store.snapshot().size)
        composeRule.onNodeWithText("First entry").assertIsDisplayed()

        // Confirm clears buffered entries
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear logs").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear").performClick()
        composeRule.waitForIdle()
        assertEquals(0, store.snapshot().size)
    }

    @Test
    fun `warning plus filter matches warn and error entries and redaction notice is displayed`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Info message")
        store.append(DiagnosticLogLevel.WARN, "EasyTierVpnService", "Warning message")
        store.append(DiagnosticLogLevel.ERROR, "VpnController", "Error message")
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(
                    uiState = uiState,
                    onSelectSeverity = vm::setSeverityFilter,
                )
            }
        }

        composeRule
            .onNodeWithText("Known network secrets and credentials are automatically redacted")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Warning+").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Warning message").assertIsDisplayed()
        composeRule.onNodeWithText("Error message").assertIsDisplayed()
        composeRule.onNodeWithText("Info message").assertDoesNotExist()
    }

    @Test
    fun `auto scroll pauses on manual scroll up and resumes on chip tap or scrolling to bottom`() {
        val store = DiagnosticLogStore()
        repeat(40) { index ->
            store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Log entry #$index")
        }
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(uiState = uiState)
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto-scroll").assertIsSelected()

        // Programmatic scroll on new entry must not pause auto-scroll
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Log entry #40")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto-scroll").assertIsSelected()
        composeRule.onNodeWithText("Log entry #40").assertIsDisplayed()

        // Manual upward scroll pauses auto-scroll
        repeat(3) {
            composeRule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("Auto-scroll").assertIsNotSelected()

        // New entry while paused keeps auto-scroll disabled
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "Log entry #41")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto-scroll").assertIsNotSelected()

        // Tapping Auto-scroll resumes and jumps to latest entry
        composeRule.onNodeWithText("Auto-scroll").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Auto-scroll").assertIsSelected()
        composeRule.onNodeWithText("Log entry #41").assertIsDisplayed()

        // Scroll up again, then manually scroll back to the bottom to resume
        repeat(3) {
            composeRule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("Auto-scroll").assertIsNotSelected()

        repeat(6) {
            composeRule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("Auto-scroll").assertIsSelected()
    }

    @Test
    fun `tapping log row copies single formatted entry and shows snackbar`() {
        val store = DiagnosticLogStore()
        store.updateKnownSecrets(listOf("row-secret-999"))
        val first =
            store.append(
                level = DiagnosticLogLevel.INFO,
                tag = "EasyTierEngine",
                message = "Started with row-secret-999",
                timestampMs = 1_700_000_000_000L,
            )
        store.append(
            level = DiagnosticLogLevel.ERROR,
            tag = "VpnController",
            message = "Peer timeout",
            timestampMs = 1_700_000_001_000L,
        )

        val expectedText = DiagnosticLogStore.formatEntries(listOf(first), store.currentKnownSecrets())
        val copiedEntry = AtomicReference<ClipEntry?>(null)
        val fakeClipboard =
            object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry? = copiedEntry.get()

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    copiedEntry.set(clipEntry)
                }

                override val nativeClipboard: NativeClipboard
                    get() =
                        ApplicationProvider
                            .getApplicationContext<Context>()
                            .getSystemService(ClipboardManager::class.java)
            }
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithText(first.message).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { copiedEntry.get() != null }

        val clipData = copiedEntry.get()!!.clipData
        assertEquals(expectedText, clipData.getItemAt(0).text?.toString())
        assertTrue(
            "Single log row copy must mark EXTRA_IS_SENSITIVE",
            clipData.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithText("Log entry copied").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Log entry copied").assertIsDisplayed()
    }

    @Test
    fun `switching to system logcat streams redacted entries and stops immediately on switch back`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.INFO, "EasyTierEngine", "App event entry")
        val startedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fakeReader =
            object : ProcessLogcatReader {
                override suspend fun stream(
                    buffer: ProcessLogcatBuffer,
                    knownSecretsProvider: () -> Set<String>,
                    onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
                ) {
                    startedCount.incrementAndGet()
                    buffer.append(
                        DiagnosticLogEntry(
                            id = 101L,
                            timestampMs = 1_700_000_000_000L,
                            level = DiagnosticLogLevel.ERROR,
                            tag = "easytier_core",
                            message = "peer handshake timeout (secret=[REDACTED])",
                        ),
                    )
                    buffer.append(
                        DiagnosticLogEntry(
                            id = 102L,
                            timestampMs = 1_700_000_001_000L,
                            level = DiagnosticLogLevel.WARN,
                            tag = "easytier_stun",
                            message = "STUN probe retry backoff",
                        ),
                    )
                    onEntriesUpdated(buffer.snapshot())
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
            }

        val vm =
            DiagnosticLogsViewModel(
                logStore = store,
                filterDispatcher = Dispatchers.Unconfined,
                logcatReader = fakeReader,
            )

        composeRule.setContent {
            EasyTierTheme {
                DiagnosticLogsScreen(vm = vm, onBack = {})
            }
        }

        // Initially on App events: logcat must NOT start
        composeRule.onNodeWithText("App events").assertIsSelected()
        composeRule.onNodeWithText("System logcat").assertIsNotSelected()
        composeRule.onNodeWithText("App event entry").assertIsDisplayed()
        assertEquals(0, startedCount.get())

        // Switch to System logcat: reader starts and entries appear
        composeRule.onNodeWithText("System logcat").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { startedCount.get() == 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("System logcat").assertIsSelected()
        composeRule.onNodeWithText("peer handshake timeout (secret=[REDACTED])").assertIsDisplayed()
        composeRule.onNodeWithText("STUN probe retry backoff").assertIsDisplayed()

        // Severity filter applies to System logcat tab
        composeRule.onNodeWithText("Error").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("peer handshake timeout (secret=[REDACTED])").assertIsDisplayed()
        composeRule.onNodeWithText("STUN probe retry backoff").assertDoesNotExist()

        // Switch back to App events: logcat reader is cancelled immediately
        composeRule.onNodeWithText("App events").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { cancelledCount.get() == 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("App events").assertIsSelected()
        assertEquals(1, cancelledCount.get())
        assertFalse(vm.uiState.value.sourceTab == LogSourceTab.SYSTEM_LOGCAT)
    }

    @Test
    fun `save to device button invokes callback when visible entries exist`() {
        val store = DiagnosticLogStore()
        store.append(DiagnosticLogLevel.WARN, "easytier_core", "Relay fallback active")
        val vm = DiagnosticLogsViewModel(store, filterDispatcher = Dispatchers.Unconfined)
        var saveClicked = false

        composeRule.setContent {
            EasyTierTheme {
                val uiState by vm.uiState.collectAsState()
                DiagnosticLogsContent(
                    uiState = uiState,
                    onSaveFile = { saveClicked = true },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Save to device").assertIsEnabled().performClick()
        assertTrue(saveClicked)
    }

    @Test
    fun `disposing diagnostic logs screen cancels active system logcat stream immediately`() {
        val store = DiagnosticLogStore()
        val startedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fakeReader =
            object : ProcessLogcatReader {
                override suspend fun stream(
                    buffer: ProcessLogcatBuffer,
                    knownSecretsProvider: () -> Set<String>,
                    onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
                ) {
                    startedCount.incrementAndGet()
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
            }
        val vm =
            DiagnosticLogsViewModel(
                logStore = store,
                filterDispatcher = Dispatchers.Unconfined,
                logcatReader = fakeReader,
            )
        val showScreen = MutableStateFlow(true)

        composeRule.setContent {
            EasyTierTheme {
                val visible by showScreen.collectAsState()
                if (visible) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithText("System logcat").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { startedCount.get() == 1 }
        assertEquals(0, cancelledCount.get())

        // Leaving DiagnosticLogsScreen disposes the composable and stops logcat immediately
        showScreen.value = false
        composeRule.waitUntil(timeoutMillis = 5_000) { cancelledCount.get() == 1 }
        assertEquals(1, cancelledCount.get())
    }

    @Test
    fun `on stop cancels active system logcat stream while composed and on start restarts capture`() {
        val store = DiagnosticLogStore()
        val startedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fakeReader =
            object : ProcessLogcatReader {
                override suspend fun stream(
                    buffer: ProcessLogcatBuffer,
                    knownSecretsProvider: () -> Set<String>,
                    onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
                ) {
                    startedCount.incrementAndGet()
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
            }
        val vm =
            DiagnosticLogsViewModel(
                logStore = store,
                filterDispatcher = Dispatchers.Unconfined,
                logcatReader = fakeReader,
            )
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithText("System logcat").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { startedCount.get() == 1 }
        assertEquals(0, cancelledCount.get())

        // Moving to CREATED (ON_STOP) cancels the active stream while the screen stays composed
        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { cancelledCount.get() == 1 }
        assertEquals(1, startedCount.get())
        composeRule.onNodeWithText("System logcat").assertIsSelected()

        // Returning to STARTED (ON_START) restarts capture on the System logcat tab
        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { startedCount.get() == 2 }
        assertEquals(1, cancelledCount.get())
    }

    @Test
    fun `on start does not start system logcat capture when app events tab is selected`() {
        val store = DiagnosticLogStore()
        val startedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fakeReader =
            object : ProcessLogcatReader {
                override suspend fun stream(
                    buffer: ProcessLogcatBuffer,
                    knownSecretsProvider: () -> Set<String>,
                    onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
                ) {
                    startedCount.incrementAndGet()
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
            }
        val vm =
            DiagnosticLogsViewModel(
                logStore = store,
                filterDispatcher = Dispatchers.Unconfined,
                logcatReader = fakeReader,
            )
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithText("App events").assertIsSelected()
        assertEquals(0, startedCount.get())

        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitForIdle()

        assertEquals(0, startedCount.get())
        assertEquals(0, cancelledCount.get())
    }

    @Test
    fun `composing in created state prevents system logcat capture until on start`() {
        val store = DiagnosticLogStore()
        val startedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val fakeReader =
            object : ProcessLogcatReader {
                override suspend fun stream(
                    buffer: ProcessLogcatBuffer,
                    knownSecretsProvider: () -> Set<String>,
                    onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
                ) {
                    startedCount.incrementAndGet()
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
            }
        val vm =
            DiagnosticLogsViewModel(
                logStore = store,
                filterDispatcher = Dispatchers.Unconfined,
                logcatReader = fakeReader,
            )
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.CREATED)

        composeRule.setContent {
            EasyTierTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    DiagnosticLogsScreen(vm = vm, onBack = {})
                }
            }
        }

        composeRule.onNodeWithText("System logcat").performClick()
        composeRule.waitForIdle()
        assertEquals(0, startedCount.get())
        assertEquals(0, cancelledCount.get())

        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { startedCount.get() == 1 }
        assertEquals(0, cancelledCount.get())
    }

    private class FakeLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
    ) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry
    }
}
