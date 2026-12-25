package com.easytier.android.ui.screens.settings

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easytier.android.AppContainer
import com.easytier.android.R
import com.easytier.android.core.diagnostics.DiagnosticLogEntry
import com.easytier.android.core.diagnostics.DiagnosticLogExporter
import com.easytier.android.core.diagnostics.DiagnosticLogLevel
import com.easytier.android.core.diagnostics.DiagnosticLogStore
import com.easytier.android.core.diagnostics.LogSeverityFilter
import com.easytier.android.ui.components.AppSnackbarHost
import com.easytier.android.ui.components.ConfirmDialog
import com.easytier.android.ui.components.EmptyState
import com.easytier.android.ui.components.InlineSearchBar
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.theme.LocalStatusColors
import com.easytier.android.util.SensitiveClipboard
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LOG_ROW_TIME_FORMATTER: ThreadLocal<SimpleDateFormat> =
    object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

@Immutable
data class DiagnosticLogsUiState(
    val totalCount: Int = 0,
    val visibleEntries: List<DiagnosticLogEntry> = emptyList(),
    val severityFilter: LogSeverityFilter = LogSeverityFilter.ALL,
    val searchQuery: String = "",
)

/**
 * 诊断日志页 ViewModel：在后台 [Dispatchers.Default] 线程完成级别筛选与关键字匹配，
 * 确保主线程在高频日志写入与输入搜索时零阻塞。
 */
open class DiagnosticLogsViewModel(
    private val logStore: DiagnosticLogStore,
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _severityFilter = MutableStateFlow(LogSeverityFilter.ALL)
    val severityFilter: StateFlow<LogSeverityFilter> = _severityFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val uiState: StateFlow<DiagnosticLogsUiState> =
        combine(
            logStore.entries,
            _severityFilter,
            _searchQuery,
        ) { entries, filter, query ->
            DiagnosticLogsUiState(
                totalCount = entries.size,
                visibleEntries = DiagnosticLogStore.filterEntries(entries, filter, query),
                severityFilter = filter,
                searchQuery = query,
            )
        }.flowOn(filterDispatcher)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue =
                    DiagnosticLogsUiState(
                        totalCount = logStore.snapshot().size,
                        visibleEntries = logStore.snapshot(),
                    ),
            )

    fun setSeverityFilter(filter: LogSeverityFilter) {
        _severityFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearLogs() {
        logStore.clear()
    }

    open fun formatVisibleForCopy(entries: List<DiagnosticLogEntry>): String =
        DiagnosticLogStore.formatEntries(
            entries = entries,
            additionalSecrets = logStore.currentKnownSecrets(),
        )

    fun knownSecretsSnapshot(): Set<String> = logStore.currentKnownSecrets()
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
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val shareSubject = stringResource(R.string.logs_share_subject)
    val shareChooserTitle = stringResource(R.string.logs_share_chooser)

    DiagnosticLogsContent(
        uiState = uiState,
        snackbarHostState = snackbar,
        onBack = onBack,
        onSelectSeverity = vm::setSeverityFilter,
        onSearchQueryChange = vm::setSearchQuery,
        onCopyAll = {
            val entries = uiState.visibleEntries
            if (entries.isEmpty()) {
                scope.launch {
                    snackbar.showSnackbar(context.getString(R.string.logs_nothing_to_copy))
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
                    snackbar.showSnackbar(context.getString(R.string.logs_copied, entries.size))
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
                snackbar.showSnackbar(context.getString(R.string.logs_entry_copied))
            }
        },
        onClear = {
            if (uiState.totalCount > 0) {
                vm.clearLogs()
                scope.launch {
                    snackbar.showSnackbar(context.getString(R.string.logs_cleared))
                }
            }
        },
        onShareFile = {
            val entries = uiState.visibleEntries
            if (entries.isEmpty()) {
                scope.launch {
                    snackbar.showSnackbar(context.getString(R.string.logs_nothing_to_export))
                }
            } else {
                scope.launch {
                    val exportResult =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                DiagnosticLogExporter.exportToCacheFile(
                                    cacheDir = context.cacheDir,
                                    entries = entries,
                                    knownSecrets = vm.knownSecretsSnapshot(),
                                )
                            }
                        }
                    exportResult
                        .onSuccess { file ->
                            runCatching {
                                val sendIntent =
                                    DiagnosticLogExporter.createShareIntent(
                                        context = context,
                                        file = file,
                                        subject = shareSubject,
                                    )
                                context.startActivity(Intent.createChooser(sendIntent, shareChooserTitle))
                            }.onFailure { err ->
                                snackbar.showSnackbar(
                                    context.getString(
                                        R.string.logs_export_failed,
                                        err.message ?: err.javaClass.simpleName,
                                    ),
                                )
                            }
                        }.onFailure { err ->
                            snackbar.showSnackbar(
                                context.getString(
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
    onSelectSeverity: (LogSeverityFilter) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onCopyAll: () -> Unit = {},
    onCopyEntry: (DiagnosticLogEntry) -> Unit = {},
    onClear: () -> Unit = {},
    onShareFile: () -> Unit = {},
) {
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }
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
        ConfirmDialog(
            title = stringResource(R.string.logs_clear_confirm_title),
            text = stringResource(R.string.logs_clear_confirm_message, uiState.totalCount),
            confirmText = stringResource(R.string.common_clear),
            destructive = true,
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
                AnimatedContent(
                    targetState = searchActive,
                    transitionSpec = {
                        fadeIn(tween(160, easing = FastOutSlowInEasing)) togetherWith
                            fadeOut(tween(120))
                    },
                    label = "logsTopBarMode",
                ) { searching ->
                    if (searching) {
                        InlineSearchBar(
                            query = uiState.searchQuery,
                            onQueryChange = onSearchQueryChange,
                            onClose = {
                                searchActive = false
                                onSearchQueryChange("")
                            },
                            placeholder = stringResource(R.string.logs_search_placeholder),
                        )
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.common_back),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Text(
                                text = stringResource(R.string.logs_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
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
                                onClick = onCopyAll,
                                enabled = hasVisibleEntries,
                                colors = actionIconColors,
                            ) {
                                Icon(
                                    AppIcons.ContentCopy,
                                    contentDescription = stringResource(R.string.logs_copy_all),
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
                            IconButton(
                                onClick = { showClearConfirm = true },
                                enabled = hasAnyEntries,
                                colors = actionIconColors,
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.logs_clear),
                                )
                            }
                        }
                    }
                }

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
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = if (isFilteredEmpty) Icons.Filled.Search else AppIcons.Terminal,
                    title =
                        stringResource(
                            if (isFilteredEmpty) R.string.logs_filter_empty_title else R.string.logs_empty_title,
                        ),
                    hint =
                        stringResource(
                            if (isFilteredEmpty) R.string.logs_filter_empty_hint else R.string.logs_empty_hint,
                        ),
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
