package com.easytier.android.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.diagnostics.DefaultProcessLogcatReader
import com.easytier.android.core.diagnostics.DiagnosticExportScope
import com.easytier.android.core.diagnostics.DiagnosticLogEntry
import com.easytier.android.core.diagnostics.DiagnosticLogExporter
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.diagnostics.LogSeverityFilter
import com.easytier.android.core.diagnostics.LogSourceTab
import com.easytier.android.core.diagnostics.ProcessLogcatBuffer
import com.easytier.android.core.diagnostics.ProcessLogcatReader
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.BackTopBar
import com.easytier.android.ui.components.ConfirmDialog
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.SearchableTopBar
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.SensitiveClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LOG_ROW_TIME_FORMATTER: ThreadLocal<SimpleDateFormat> =
    object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

enum class LogcatFailureReason {
    PERMISSION_DENIED,
    IO_ERROR,
    UNKNOWN,
}

@Immutable
sealed interface LogcatCaptureState {
    data object Idle : LogcatCaptureState

    data object Connecting : LogcatCaptureState

    data object Streaming : LogcatCaptureState

    data class Failed(
        val reason: LogcatFailureReason = LogcatFailureReason.UNKNOWN,
    ) : LogcatCaptureState
}

internal data class PendingLogSaveRequest(
    val entries: List<DiagnosticLogEntry>,
    val scope: DiagnosticExportScope,
    val defaultFileName: String,
)

@Immutable
data class DiagnosticLogsUiState(
    val sourceTab: LogSourceTab = LogSourceTab.APP_EVENTS,
    val totalCount: Int = 0,
    val visibleEntries: List<DiagnosticLogEntry> = emptyList(),
    val severityFilter: LogSeverityFilter = LogSeverityFilter.ALL,
    val searchQuery: String = "",
    val logcatCaptureState: LogcatCaptureState = LogcatCaptureState.Idle,
)

/**
 * 诊断日志页 ViewModel：在后台 [Dispatchers.Default] 线程完成级别筛选与关键字匹配，
 * 并仅在用户切换至「系统 Logcat」页签且页面活跃时按需启动当前进程 `logcat` 采集。
 */
open class DiagnosticLogsViewModel(
    private val logStore: DiagnosticLogStore,
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val logcatReader: ProcessLogcatReader = DefaultProcessLogcatReader(),
    logcatMaxLines: Int = ProcessLogcatBuffer.DEFAULT_MAX_LINES,
) : ViewModel() {
    private val _sourceTab = MutableStateFlow(LogSourceTab.APP_EVENTS)
    val sourceTab: StateFlow<LogSourceTab> = _sourceTab.asStateFlow()

    private val _severityFilter = MutableStateFlow(LogSeverityFilter.ALL)
    val severityFilter: StateFlow<LogSeverityFilter> = _severityFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val logcatBuffer = ProcessLogcatBuffer(maxEntries = logcatMaxLines)
    private val logcatEntries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    private val logcatCaptureState = MutableStateFlow<LogcatCaptureState>(LogcatCaptureState.Idle)
    private var logcatCaptureGeneration: Long = 0L
    private var logcatJob: Job? = null
    private var isScreenActive: Boolean = true
    private var pendingSaveRequest: PendingLogSaveRequest? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<DiagnosticLogsUiState> =
        combine(
            _sourceTab,
            _sourceTab.flatMapLatest { tab ->
                when (tab) {
                    LogSourceTab.APP_EVENTS -> logStore.entries
                    LogSourceTab.SYSTEM_LOGCAT -> logcatEntries
                }
            },
            _severityFilter,
            _searchQuery,
            logcatCaptureState,
        ) { tab, entries, filter, query, currentLogcatCaptureState ->
            DiagnosticLogsUiState(
                sourceTab = tab,
                totalCount = entries.size,
                visibleEntries = DiagnosticLogStore.filterEntries(entries, filter, query),
                severityFilter = filter,
                searchQuery = query,
                logcatCaptureState =
                    if (tab == LogSourceTab.SYSTEM_LOGCAT) {
                        currentLogcatCaptureState
                    } else {
                        LogcatCaptureState.Idle
                    },
            )
        }.flowOn(filterDispatcher)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    DiagnosticLogsUiState(
                        sourceTab = LogSourceTab.APP_EVENTS,
                        totalCount = logStore.snapshot().size,
                        visibleEntries = logStore.snapshot(),
                    ),
            )

    fun selectSourceTab(tab: LogSourceTab) {
        if (_sourceTab.value == tab) return
        _sourceTab.value = tab
        syncLogcatCapture()
    }

    fun setScreenActive(active: Boolean) {
        if (isScreenActive == active) return
        isScreenActive = active
        syncLogcatCapture()
    }

    fun retryLogcatCapture() {
        if (!isScreenActive || _sourceTab.value != LogSourceTab.SYSTEM_LOGCAT) return
        stopLogcatCapture()
        syncLogcatCapture()
    }

    private fun syncLogcatCapture() {
        val shouldCapture = isScreenActive && _sourceTab.value == LogSourceTab.SYSTEM_LOGCAT
        if (shouldCapture) {
            if (logcatJob?.isActive == true) return
            val generation = ++logcatCaptureGeneration
            logcatBuffer.clear()
            logcatEntries.value = emptyList()
            logcatCaptureState.value = LogcatCaptureState.Connecting
            logcatJob =
                viewModelScope.launch {
                    try {
                        logcatReader.stream(
                            buffer = logcatBuffer,
                            knownSecretsProvider = logStore::currentKnownSecrets,
                            onEntriesUpdated = { snapshot ->
                                if (logcatCaptureGeneration == generation) {
                                    if (logcatCaptureState.value == LogcatCaptureState.Connecting) {
                                        logcatCaptureState.value = LogcatCaptureState.Streaming
                                    }
                                    logcatEntries.value = snapshot
                                }
                            },
                            onStreamReady = {
                                if (logcatCaptureGeneration == generation) {
                                    logcatCaptureState.value = LogcatCaptureState.Streaming
                                }
                            },
                        )
                        if (
                            logcatCaptureGeneration == generation &&
                            logcatCaptureState.value == LogcatCaptureState.Connecting
                        ) {
                            logcatCaptureState.value = LogcatCaptureState.Streaming
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (logcatCaptureGeneration == generation) {
                            logcatCaptureState.value = LogcatCaptureState.Failed(mapLogcatFailureReason(e))
                        }
                    }
                }
        } else {
            stopLogcatCapture()
        }
    }

    fun stopLogcatCapture() {
        logcatCaptureGeneration++
        logcatJob?.cancel()
        logcatJob = null
        logcatCaptureState.value = LogcatCaptureState.Idle
    }

    override fun onCleared() {
        stopLogcatCapture()
        super.onCleared()
    }

    fun setSeverityFilter(filter: LogSeverityFilter) {
        _severityFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearLogs() {
        when (_sourceTab.value) {
            LogSourceTab.APP_EVENTS -> {
                logStore.clear()
            }

            LogSourceTab.SYSTEM_LOGCAT -> {
                logcatBuffer.clear()
                logcatEntries.value = emptyList()
            }
        }
    }

    open fun formatVisibleForCopy(entries: List<DiagnosticLogEntry>): String =
        DiagnosticLogStore.formatEntries(
            entries = entries,
            additionalSecrets = logStore.currentKnownSecrets(),
        )

    fun knownSecretsSnapshot(): Set<String> = logStore.currentKnownSecrets()

    internal fun prepareSaveRequest(
        entries: List<DiagnosticLogEntry>,
        sourceTab: LogSourceTab,
        severityFilter: LogSeverityFilter,
        searchActive: Boolean,
        defaultFileName: String = DiagnosticLogExporter.buildExportFileName(),
    ): PendingLogSaveRequest {
        val request =
            PendingLogSaveRequest(
                entries = entries,
                scope =
                    DiagnosticExportScope(
                        sourceTab = sourceTab,
                        severityFilter = severityFilter,
                        searchActive = searchActive,
                    ),
                defaultFileName = defaultFileName,
            )
        pendingSaveRequest = request
        return request
    }

    internal fun consumePendingSaveRequest(): PendingLogSaveRequest? {
        val request = pendingSaveRequest
        pendingSaveRequest = null
        return request
    }

    internal fun clearPendingSaveRequest() {
        pendingSaveRequest = null
    }
}

internal fun mapLogcatFailureReason(error: Throwable): LogcatFailureReason =
    when (error) {
        is SecurityException -> LogcatFailureReason.PERMISSION_DENIED
        is IOException -> LogcatFailureReason.IO_ERROR
        else -> LogcatFailureReason.UNKNOWN
    }

internal suspend fun resolveSavedDisplayName(
    context: Context,
    uri: Uri,
    fallbackFileName: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): String =
    withContext(dispatcher) {
        val queriedName =
            try {
                context.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) cursor.getString(idx) else null
                        } else {
                            null
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        queriedName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: fallbackFileName
    }

/** 诊断日志查看与导出页。 */
@Composable
fun DiagnosticLogsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val vm: DiagnosticLogsViewModel =
        viewModel {
            DiagnosticLogsViewModel(container.diagnosticLogStore)
        }
    DiagnosticLogsScreen(vm = vm, onBack = onBack)
}

@Composable
internal fun DiagnosticLogsScreen(
    vm: DiagnosticLogsViewModel,
    onBack: () -> Unit,
) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val shareSubject = stringResource(R.string.logs_share_subject)
    val shareChooserTitle = stringResource(R.string.logs_share_chooser)

    DisposableEffect(vm, lifecycleOwner) {
        vm.setScreenActive(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        vm.setScreenActive(true)
                    }

                    Lifecycle.Event.ON_STOP -> {
                        vm.setScreenActive(false)
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.setScreenActive(false)
        }
    }

    val saveFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            val request = vm.consumePendingSaveRequest()
            if (uri == null) return@rememberLauncherForActivityResult
            val entriesToSave = request?.entries ?: uiState.visibleEntries
            val exportScope =
                request?.scope ?: DiagnosticExportScope(
                    sourceTab = uiState.sourceTab,
                    severityFilter = uiState.severityFilter,
                    searchActive = uiState.searchQuery.isNotBlank(),
                )
            val defaultFileName = request?.defaultFileName ?: DiagnosticLogExporter.buildExportFileName()
            val writeFailedMessage = resources.getString(R.string.logs_write_failed)
            scope.launch {
                DiagnosticLogExporter
                    .exportToOutputStream(
                        entries = entriesToSave,
                        knownSecrets = vm.knownSecretsSnapshot(),
                        nullStreamErrorMessage = writeFailedMessage,
                        exportScope = exportScope,
                    ) {
                        context.contentResolver.openOutputStream(uri)
                    }.fold(
                        onSuccess = {
                            val displayName =
                                resolveSavedDisplayName(
                                    context = context,
                                    uri = uri,
                                    fallbackFileName = defaultFileName,
                                )
                            snackbar.showSnackbar(resources.getString(R.string.logs_saved, displayName))
                        },
                        onFailure = { err ->
                            snackbar.showSnackbar(
                                resources.getString(
                                    R.string.logs_save_failed,
                                    err.message ?: err.javaClass.simpleName,
                                ),
                            )
                        },
                    )
            }
        }

    DiagnosticLogsContent(
        uiState = uiState,
        snackbarHostState = snackbar,
        onBack = onBack,
        onSelectSourceTab = vm::selectSourceTab,
        onRetryLogcat = vm::retryLogcatCapture,
        onSelectSeverity = vm::setSeverityFilter,
        onSearchQueryChange = vm::setSearchQuery,
        onSaveFile = {
            val entries = uiState.visibleEntries
            if (entries.isEmpty()) {
                scope.launch {
                    snackbar.showSnackbar(resources.getString(R.string.logs_nothing_to_export))
                }
            } else {
                val request =
                    vm.prepareSaveRequest(
                        entries = entries,
                        sourceTab = uiState.sourceTab,
                        severityFilter = uiState.severityFilter,
                        searchActive = uiState.searchQuery.isNotBlank(),
                    )
                try {
                    saveFileLauncher.launch(request.defaultFileName)
                } catch (e: CancellationException) {
                    vm.clearPendingSaveRequest()
                    throw e
                } catch (err: Exception) {
                    vm.clearPendingSaveRequest()
                    scope.launch {
                        snackbar.showSnackbar(
                            resources.getString(
                                R.string.logs_save_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                        )
                    }
                }
            }
        },
        onCopyAll = {
            val entries = uiState.visibleEntries
            if (entries.isEmpty()) {
                scope.launch {
                    snackbar.showSnackbar(resources.getString(R.string.logs_nothing_to_copy))
                }
            } else {
                scope.launch {
                    val text =
                        withContext(Dispatchers.Default) {
                            vm.formatVisibleForCopy(entries)
                        }
                    clipboard.setClipEntry(
                        SensitiveClipboard.createSensitiveClipEntry("diagnostic_logs", text),
                    )
                    snackbar.showSnackbar(resources.getString(R.string.logs_copied, entries.size))
                }
            }
        },
        onCopyEntry = { entry ->
            scope.launch {
                val text =
                    withContext(Dispatchers.Default) {
                        vm.formatVisibleForCopy(listOf(entry))
                    }
                clipboard.setClipEntry(
                    SensitiveClipboard.createSensitiveClipEntry("diagnostic_log_entry", text),
                )
                snackbar.showSnackbar(resources.getString(R.string.logs_entry_copied))
            }
        },
        onClear = {
            if (uiState.totalCount > 0) {
                val clearedTab = uiState.sourceTab
                vm.clearLogs()
                val clearedMessageRes =
                    when (clearedTab) {
                        LogSourceTab.APP_EVENTS -> R.string.logs_cleared
                        LogSourceTab.SYSTEM_LOGCAT -> R.string.logs_logcat_cleared
                    }
                scope.launch {
                    snackbar.showSnackbar(resources.getString(clearedMessageRes))
                }
            }
        },
        onShareFile = {
            val entries = uiState.visibleEntries
            if (entries.isEmpty()) {
                scope.launch {
                    snackbar.showSnackbar(resources.getString(R.string.logs_nothing_to_export))
                }
            } else {
                val exportScope =
                    DiagnosticExportScope(
                        sourceTab = uiState.sourceTab,
                        severityFilter = uiState.severityFilter,
                        searchActive = uiState.searchQuery.isNotBlank(),
                    )
                scope.launch {
                    val shareIntentResult =
                        withContext(Dispatchers.IO) {
                            try {
                                val file =
                                    DiagnosticLogExporter.exportToCacheFile(
                                        cacheDir = context.cacheDir,
                                        entries = entries,
                                        knownSecrets = vm.knownSecretsSnapshot(),
                                        exportScope = exportScope,
                                    )
                                Result.success(
                                    DiagnosticLogExporter.createShareIntent(
                                        context = context,
                                        file = file,
                                        subject = shareSubject,
                                    ),
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                        }
                    shareIntentResult
                        .onSuccess { sendIntent ->
                            try {
                                context.startActivity(Intent.createChooser(sendIntent, shareChooserTitle))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (err: Exception) {
                                snackbar.showSnackbar(
                                    resources.getString(
                                        R.string.logs_export_failed,
                                        err.message ?: err.javaClass.simpleName,
                                    ),
                                )
                            }
                        }.onFailure { err ->
                            snackbar.showSnackbar(
                                resources.getString(
                                    R.string.logs_export_failed,
                                    err.message ?: err.javaClass.simpleName,
                                ),
                            )
                        }
                }
            }
        },
    )
}

@Composable
internal fun DiagnosticLogsContent(
    uiState: DiagnosticLogsUiState,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onBack: () -> Unit = {},
    onSelectSourceTab: (LogSourceTab) -> Unit = {},
    onRetryLogcat: () -> Unit = {},
    onSelectSeverity: (LogSeverityFilter) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSaveFile: () -> Unit = {},
    onCopyAll: () -> Unit = {},
    onCopyEntry: (DiagnosticLogEntry) -> Unit = {},
    onClear: () -> Unit = {},
    onShareFile: () -> Unit = {},
) {
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var programmaticScroll by remember { mutableStateOf(false) }
    var userScrolled by remember { mutableStateOf(false) }

    val hasVisibleEntries = uiState.visibleEntries.isNotEmpty()
    val hasAnyEntries = uiState.totalCount > 0

    BackHandler(enabled = searchActive) {
        searchActive = false
        onSearchQueryChange("")
    }

    val lastEntryId = uiState.visibleEntries.lastOrNull()?.id
    LaunchedEffect(lastEntryId, autoScroll, uiState.visibleEntries.size) {
        if (autoScroll && uiState.visibleEntries.isNotEmpty()) {
            programmaticScroll = true
            try {
                listState.scrollToItem(uiState.visibleEntries.lastIndex)
            } finally {
                programmaticScroll = false
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            Triple(
                listState.isScrollInProgress,
                info.totalItemsCount,
                info.visibleItemsInfo.lastOrNull()?.index,
            )
        }.collect { (inProgress, total, lastVisible) ->
            if (programmaticScroll) {
                return@collect
            }
            if (inProgress) {
                userScrolled = true
                if (total > 0 && lastVisible != null) {
                    val nearBottom = lastVisible >= total - 2
                    if (!nearBottom && autoScroll) {
                        autoScroll = false
                    }
                }
            } else if (userScrolled) {
                userScrolled = false
                if (total > 0 && lastVisible != null) {
                    val nearBottom = lastVisible >= total - 2
                    if (!nearBottom && autoScroll) {
                        autoScroll = false
                    } else if (nearBottom && !autoScroll) {
                        autoScroll = true
                    }
                }
            }
        }
    }

    if (showClearConfirm && hasAnyEntries) {
        val isAppEvents = uiState.sourceTab == LogSourceTab.APP_EVENTS
        ConfirmDialog(
            title =
                stringResource(
                    if (isAppEvents) {
                        R.string.logs_clear_confirm_title
                    } else {
                        R.string.logs_clear_logcat_confirm_title
                    },
                ),
            text =
                stringResource(
                    if (isAppEvents) {
                        R.string.logs_clear_confirm_message
                    } else {
                        R.string.logs_clear_logcat_confirm_message
                    },
                    uiState.totalCount,
                ),
            confirmText = stringResource(R.string.common_clear),
            destructive = isAppEvents,
            onConfirm = {
                showClearConfirm = false
                onClear()
            },
            onDismiss = { showClearConfirm = false },
        )
    }

    Scaffold(
        snackbarHost = { AppSnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth()) {
                SearchableTopBar(
                    searchActive = searchActive,
                    query = uiState.searchQuery,
                    onQueryChange = onSearchQueryChange,
                    onCloseSearch = {
                        searchActive = false
                        onSearchQueryChange("")
                    },
                    placeholder = stringResource(R.string.logs_search_placeholder),
                    label = "logsTopBarMode",
                ) {
                    BackTopBar(
                        title = stringResource(R.string.logs_title),
                        onBack = onBack,
                    ) {
                        val actionIconColors =
                            IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        IconButton(
                            onClick = { searchActive = true },
                            colors = actionIconColors,
                        ) {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = stringResource(R.string.common_search),
                            )
                        }
                        IconButton(
                            onClick = onSaveFile,
                            enabled = hasVisibleEntries,
                            colors = actionIconColors,
                        ) {
                            Icon(
                                AppIcons.Download,
                                contentDescription = stringResource(R.string.logs_save_to_device),
                            )
                        }
                        IconButton(
                            onClick = onShareFile,
                            enabled = hasVisibleEntries,
                            colors = actionIconColors,
                        ) {
                            Icon(
                                AppIcons.Share,
                                contentDescription = stringResource(R.string.logs_export_share),
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { overflowMenuExpanded = true },
                                colors = actionIconColors,
                            ) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.logs_more_options),
                                )
                            }
                            DropdownMenu(
                                expanded = overflowMenuExpanded,
                                onDismissRequest = { overflowMenuExpanded = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.logs_copy_all)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = AppIcons.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    enabled = hasVisibleEntries,
                                    onClick = {
                                        overflowMenuExpanded = false
                                        onCopyAll()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(R.string.logs_clear),
                                            color =
                                                if (hasAnyEntries) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                                },
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = null,
                                            tint =
                                                if (hasAnyEntries) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                                },
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    enabled = hasAnyEntries,
                                    onClick = {
                                        overflowMenuExpanded = false
                                        showClearConfirm = true
                                    },
                                )
                            }
                        }
                    }
                }

                // 数据源分段切换（应用事件 / 系统 Logcat）
                LogSourceSegmentedControl(
                    selectedTab = uiState.sourceTab,
                    onSelectTab = onSelectSourceTab,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                )

                // 严重级别筛选 + 自动滚动开关 + 条数统计
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SeverityFilterChip(
                        selected = uiState.severityFilter == LogSeverityFilter.ALL,
                        label = stringResource(R.string.logs_filter_all),
                        onClick = { onSelectSeverity(LogSeverityFilter.ALL) },
                    )
                    SeverityFilterChip(
                        selected = uiState.severityFilter == LogSeverityFilter.WARNING,
                        label = stringResource(R.string.logs_filter_warning),
                        onClick = { onSelectSeverity(LogSeverityFilter.WARNING) },
                    )
                    SeverityFilterChip(
                        selected = uiState.severityFilter == LogSeverityFilter.ERROR,
                        label = stringResource(R.string.logs_filter_error),
                        onClick = { onSelectSeverity(LogSeverityFilter.ERROR) },
                    )
                    FilterChip(
                        selected = autoScroll,
                        onClick = { autoScroll = !autoScroll },
                        label = { Text(stringResource(R.string.logs_auto_scroll)) },
                        leadingIcon = {
                            Icon(
                                AppIcons.ArrowDownward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                    )
                    if (uiState.totalCount > 0) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text =
                                stringResource(
                                    R.string.logs_count_summary,
                                    uiState.visibleEntries.size,
                                    uiState.totalCount,
                                ),
                            style =
                                MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AppIcons.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.logs_redaction_notice),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) { padding ->
        if (uiState.visibleEntries.isEmpty()) {
            val isFilteredEmpty = uiState.totalCount > 0
            val isSystemLogcat = uiState.sourceTab == LogSourceTab.SYSTEM_LOGCAT
            val isLogcatConnecting =
                isSystemLogcat && !isFilteredEmpty && uiState.logcatCaptureState is LogcatCaptureState.Connecting
            val logcatFailure =
                if (isSystemLogcat && !isFilteredEmpty) {
                    uiState.logcatCaptureState as? LogcatCaptureState.Failed
                } else {
                    null
                }
            val emptyTitle =
                when {
                    isFilteredEmpty -> stringResource(R.string.logs_filter_empty_title)
                    isLogcatConnecting -> stringResource(R.string.logs_logcat_connecting_title)
                    logcatFailure != null -> stringResource(R.string.logs_logcat_error_title)
                    isSystemLogcat -> stringResource(R.string.logs_logcat_empty_title)
                    else -> stringResource(R.string.logs_empty_title)
                }
            val emptyHint =
                when {
                    isFilteredEmpty -> {
                        stringResource(R.string.logs_filter_empty_hint)
                    }

                    isLogcatConnecting -> {
                        stringResource(R.string.logs_logcat_connecting_hint)
                    }

                    logcatFailure != null -> {
                        stringResource(
                            when (logcatFailure.reason) {
                                LogcatFailureReason.PERMISSION_DENIED -> R.string.logs_logcat_error_permission_hint
                                LogcatFailureReason.IO_ERROR -> R.string.logs_logcat_error_io_hint
                                LogcatFailureReason.UNKNOWN -> R.string.logs_logcat_error_unknown_hint
                            },
                        )
                    }

                    isSystemLogcat -> {
                        stringResource(R.string.logs_logcat_empty_hint)
                    }

                    else -> {
                        stringResource(R.string.logs_empty_hint)
                    }
                }
            val retryAction: (@Composable () -> Unit)? =
                if (logcatFailure != null) {
                    {
                        FilledTonalButton(onClick = onRetryLogcat) {
                            Text(stringResource(R.string.logs_logcat_retry))
                        }
                    }
                } else {
                    null
                }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = if (isFilteredEmpty) Icons.Filled.Search else AppIcons.Terminal,
                    title = emptyTitle,
                    hint = emptyHint,
                    isLoading = isLogcatConnecting,
                    action = retryAction,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(
                    items = uiState.visibleEntries,
                    key = { it.id },
                    contentType = { "log_entry" },
                ) { entry ->
                    DiagnosticLogRow(
                        entry = entry,
                        onCopy = { onCopyEntry(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LogSourceSegmentedControl(
    selectedTab: LogSourceTab,
    onSelectTab: (LogSourceTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LogSourceSegment(
                label = stringResource(R.string.logs_source_app_events),
                selected = selectedTab == LogSourceTab.APP_EVENTS,
                onClick = { onSelectTab(LogSourceTab.APP_EVENTS) },
                modifier = Modifier.weight(1f),
            )
            LogSourceSegment(
                label = stringResource(R.string.logs_source_system_logcat),
                selected = selectedTab == LogSourceTab.SYSTEM_LOGCAT,
                onClick = { onSelectTab(LogSourceTab.SYSTEM_LOGCAT) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LogSourceSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor by animateColorAsState(
        targetValue =
            if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                Color.Transparent
            },
        animationSpec = tween(160),
        label = "logSourceBg",
    )
    val textColor by animateColorAsState(
        targetValue =
            if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = tween(160),
        label = "logSourceFg",
    )
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = 40.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(bgColor)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.Tab,
                ).padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style =
                MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SeverityFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
    )
}

@Composable
private fun DiagnosticLogRow(
    entry: DiagnosticLogEntry,
    onCopy: () -> Unit,
) {
    val statusColors = LocalStatusColors.current
    val (badgeBg, badgeFg) =
        when (entry.level) {
            DiagnosticLogLevel.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
            DiagnosticLogLevel.WARN -> statusColors.warningContainer to statusColors.onWarningContainer
            DiagnosticLogLevel.INFO -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
            DiagnosticLogLevel.DEBUG -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        }
    val timeText =
        remember(entry.timestampMs) {
            requireNotNull(LOG_ROW_TIME_FORMATTER.get()).format(Date(entry.timestampMs))
        }
    val copyActionLabel = stringResource(R.string.logs_copy_entry)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onCopy,
                        onLongClick = onCopy,
                        onClickLabel = copyActionLabel,
                        onLongClickLabel = copyActionLabel,
                    ).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeBg,
                ) {
                    Text(
                        text = entry.level.shortLabel,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = timeText,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = entry.tag,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = entry.message,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 18.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
