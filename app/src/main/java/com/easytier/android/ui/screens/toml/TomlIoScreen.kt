package com.easytier.android.ui.screens.toml

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.easytier.android.R
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.toml.TomlParseOutput
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/** TOML 导入/导出子页面模式。 */
enum class TomlIoMode {
    Import,
    Export,
}

@Immutable
internal data class TomlPalette(
    val codeBg: Color,
    val codeFg: Color,
    val codeMuted: Color,
    val lineNumberFg: Color,
    val sectionFg: Color,
    val stringFg: Color,
    val numberFg: Color,
    val boolFg: Color,
    val trackBg: Color,
    val activePillBg: Color,
    val secondaryButtonBg: Color,
    val validBg: Color,
    val validFg: Color,
    val warningBg: Color,
    val warningFg: Color,
    val errorBg: Color,
    val errorFg: Color,
) {
    val commentSpanStyle: SpanStyle = SpanStyle(color = codeMuted, fontStyle = FontStyle.Italic)
    val stringSpanStyle: SpanStyle = SpanStyle(color = stringFg)
    val sectionSpanStyle: SpanStyle = SpanStyle(color = sectionFg, fontWeight = FontWeight.SemiBold)
    val boolSpanStyle: SpanStyle = SpanStyle(color = boolFg, fontWeight = FontWeight.Medium)
    val numberSpanStyle: SpanStyle = SpanStyle(color = numberFg)
}

internal val LightTomlPalette =
    TomlPalette(
        codeBg = Color(0xFFF8F9FB),
        codeFg = Color(0xFF181A1F),
        codeMuted = Color(0xFF8A919E),
        lineNumberFg = Color(0xFF9CA3AF),
        sectionFg = Color(0xFF2E7CF6),
        stringFg = Color(0xFF0D9488),
        numberFg = Color(0xFFD97706),
        boolFg = Color(0xFF4F46E5),
        trackBg = Color(0xFFEAEDF2),
        activePillBg = Color(0xFFFFFFFF),
        secondaryButtonBg = Color(0xFFEAEDF2),
        validBg = Color(0xFFDCFCE7),
        validFg = Color(0xFF16A34A),
        warningBg = Color(0xFFFEF3C7),
        warningFg = Color(0xFFB45309),
        errorBg = Color(0xFFFEE2E2),
        errorFg = Color(0xFFDC2626),
    )

internal val DarkTomlPalette =
    TomlPalette(
        codeBg = Color(0xFF1C1F26),
        codeFg = Color(0xFFE5E7EB),
        codeMuted = Color(0xFF7D8594),
        lineNumberFg = Color(0xFF5A606D),
        sectionFg = Color(0xFF7CB0FF),
        stringFg = Color(0xFF5EEAD4),
        numberFg = Color(0xFFFBBF24),
        boolFg = Color(0xFFA5B4FC),
        trackBg = Color(0xFF1C1F26),
        activePillBg = Color(0xFF2B303B),
        secondaryButtonBg = Color(0xFF232730),
        validBg = Color(0xFF0D2F22),
        validFg = Color(0xFF34D399),
        warningBg = Color(0xFF33250B),
        warningFg = Color(0xFFFBBF24),
        errorBg = Color(0xFF331414),
        errorFg = Color(0xFFF87171),
    )

private val MonoCodeStyle =
    TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    )

internal const val MAX_IMPORT_TOML_BYTES = 1024 * 1024
internal const val MAX_LIVE_HIGHLIGHT_CHARS = 32_768
internal const val HIGHLIGHT_DEBOUNCE_MS = 60L

internal data class CachedTomlHighlight(
    val palette: TomlPalette,
    val annotated: AnnotatedString,
)

internal fun createLiveTomlVisualTransformation(
    cached: CachedTomlHighlight?,
    palette: TomlPalette,
    maxChars: Int = MAX_LIVE_HIGHLIGHT_CHARS,
): VisualTransformation =
    VisualTransformation { text ->
        val raw = text.text
        val styled =
            if (raw.length <= maxChars && cached != null && cached.palette == palette && cached.annotated.text == raw) {
                cached.annotated
            } else {
                AnnotatedString(raw)
            }
        TransformedText(styled, OffsetMapping.Identity)
    }

internal object LineNumberGutterCache {
    private val lock = Any()
    private val buffer = StringBuilder("1")
    private var endOffsets = IntArray(64).apply { this[0] = 1 }
    private var cachedLineCount = 1

    fun gutterText(lineCount: Int): String {
        val target = lineCount.coerceAtLeast(1)
        synchronized(lock) {
            if (target > cachedLineCount) {
                if (target > endOffsets.size) {
                    var newCap = endOffsets.size
                    while (newCap < target) newCap *= 2
                    endOffsets = endOffsets.copyOf(newCap)
                }
                for (line in (cachedLineCount + 1)..target) {
                    buffer.append('\n').append(line)
                    endOffsets[line - 1] = buffer.length
                }
                cachedLineCount = target
            }
            return buffer.substring(0, endOffsets[target - 1])
        }
    }
}

internal fun countLines(text: String): Int {
    var count = 1
    var idx = text.indexOf('\n')
    while (idx != -1) {
        count++
        idx = text.indexOf('\n', idx + 1)
    }
    return count
}

/** TOML 导入确认动作：新建网络或替换同名已保存网络。 */
sealed interface TomlImportAction {
    val config: NetworkConfig

    data class CreateNew(
        override val config: NetworkConfig,
    ) : TomlImportAction

    data class ReplaceExisting(
        override val config: NetworkConfig,
    ) : TomlImportAction
}

internal sealed interface ImportValidation {
    data object Empty : ImportValidation

    data class Valid(
        val config: NetworkConfig,
        val networkName: String,
        val warnings: List<String> = emptyList(),
    ) : ImportValidation

    data class Duplicate(
        val config: NetworkConfig,
        val networkName: String,
        val warnings: List<String> = emptyList(),
    ) : ImportValidation

    data class Invalid(
        val message: String,
    ) : ImportValidation
}

/**
 * TOML 配置导入与导出全屏子页面（DESIGN.md §5.6）。
 *
 * 无底栏、无弹窗遮罩、无水平分割线。
 * 同时支持从网络列表页打开（`initialMode = TomlIoMode.Import`）与从编辑器打开导出指定网络
 * （`initialMode = TomlIoMode.Export, initialNetworkId = net.id`）。
 */
@Composable
fun TomlIoScreen(
    networks: List<SavedNetwork>,
    onBack: () -> Unit,
    onImported: (TomlImportAction) -> Unit,
    initialMode: TomlIoMode = TomlIoMode.Import,
    initialNetworkId: String? = null,
    initialImportText: String = "",
    lockMode: Boolean = false,
    draftNetwork: SavedNetwork? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val haptics = rememberHaptics()
    val coroutineScope = rememberCoroutineScope()
    val importJobHolder =
        remember {
            object {
                var job: Job? = null
            }
        }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = if (isDark) DarkTomlPalette else LightTomlPalette

    var mode by rememberSaveable { mutableStateOf(initialMode) }
    var showQrScanner by remember { mutableStateOf(false) }
    var showQrExport by remember { mutableStateOf(false) }
    var pendingDuplicate by remember { mutableStateOf<ImportValidation.Duplicate?>(null) }

    // --- Export state ---
    val effectiveNetworks =
        remember(networks, draftNetwork) {
            mergeDraftNetwork(networks, draftNetwork)
        }
    val initialScope =
        remember(effectiveNetworks, initialNetworkId) {
            resolveInitialExportScope(effectiveNetworks, initialNetworkId)
        }
    var selectedScope by rememberSaveable { mutableStateOf(initialScope) }
    LaunchedEffect(effectiveNetworks, initialNetworkId) {
        if (effectiveNetworks.isEmpty()) return@LaunchedEffect
        if (effectiveNetworks.none { it.id == selectedScope }) {
            selectedScope = resolveInitialExportScope(effectiveNetworks, initialNetworkId)
        }
    }

    val exportPayload =
        remember(effectiveNetworks, selectedScope) {
            buildExportPayload(effectiveNetworks, selectedScope)
        }

    // --- Import state ---
    var importValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialImportText))
    }
    val existingNetworkNames =
        remember(networks) {
            networks.map { it.config.networkName.trim() }.toSet()
        }
    val parseFailedFallback = stringResource(R.string.toml_parse_failed)
    val validation by produceState<ImportValidation>(
        initialValue = ImportValidation.Empty,
        key1 = importValue.text,
        key2 = existingNetworkNames,
        key3 = parseFailedFallback,
    ) {
        val raw = importValue.text
        if (raw.isBlank()) {
            value = ImportValidation.Empty
            return@produceState
        }
        delay(200)
        val parsed =
            withContext(Dispatchers.Default) {
                TomlImporter.parseWithWarnings(raw.trim())
            }
        value =
            buildImportValidation(
                parseResult = parsed,
                existingNetworkNames = existingNetworkNames,
                fallbackError = parseFailedFallback,
            )
    }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun shareExport() {
        if (exportPayload.toml.isBlank()) return
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, exportPayload.fileName)
                putExtra(Intent.EXTRA_TEXT, exportPayload.toml)
            }
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.toml_share_chooser)),
        )
    }

    val saveFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val tomlContent = exportPayload.toml
            val fileName = exportPayload.fileName
            val writeFailedMessage = context.getString(R.string.toml_write_failed)
            coroutineScope.launch {
                writeTomlToStream(
                    content = tomlContent,
                    nullStreamErrorMessage = writeFailedMessage,
                ) {
                    context.contentResolver.openOutputStream(uri)
                }.fold(
                    onSuccess = { toast(context.getString(R.string.toml_saved, fileName)) },
                    onFailure = { e -> toast(context.getString(R.string.toml_save_failed, e.message ?: "")) },
                )
            }
        }

    val openFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            importJobHolder.job?.cancel()
            importJobHolder.job =
                coroutineScope.launch {
                    readTomlFromStream {
                        context.contentResolver.openInputStream(uri)
                    }.fold(
                        onSuccess = { content ->
                            if (content.isNullOrBlank()) {
                                haptics.reject()
                                toast(context.getString(R.string.toml_file_empty))
                            } else {
                                importValue = TextFieldValue(content)
                            }
                        },
                        onFailure = { e ->
                            haptics.reject()
                            toast(context.getString(R.string.toml_file_read_failed, e.message ?: ""))
                        },
                    )
                }
        }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TomlTopBar(
                mode = mode,
                lockMode = lockMode,
                canShare = exportPayload.toml.isNotBlank(),
                canClear = importValue.text.isNotEmpty(),
                onBack = onBack,
                onShare = ::shareExport,
                onClear = { importValue = TextFieldValue("") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            if (!lockMode) {
                TomlSegmentedControl(
                    mode = mode,
                    palette = palette,
                    onModeChange = { mode = it },
                )
                Spacer(Modifier.height(16.dp))
            }

            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                },
                label = "toml_io_mode",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { currentMode ->
                when (currentMode) {
                    TomlIoMode.Export -> {
                        ExportContent(
                            networks = effectiveNetworks,
                            selectedScope = selectedScope,
                            lockMode = lockMode,
                            payload = exportPayload,
                            palette = palette,
                            onSelectScope = { selectedScope = it },
                            onShowQr = {
                                if (!exportPayload.isSingleNetwork) {
                                    toast(context.getString(R.string.toml_qr_export_single_only))
                                } else if (exportPayload.toml.isNotBlank()) {
                                    showQrExport = true
                                }
                            },
                            onCopy = {
                                val toml = exportPayload.toml
                                if (toml.isNotBlank()) {
                                    coroutineScope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("toml", toml)))
                                        toast(context.getString(R.string.toml_copied_clipboard))
                                    }
                                }
                            },
                            onSave = {
                                if (exportPayload.toml.isNotBlank()) {
                                    saveFileLauncher.launch(exportPayload.fileName)
                                }
                            },
                        )
                    }

                    TomlIoMode.Import -> {
                        ImportContent(
                            value = importValue,
                            validation = validation,
                            palette = palette,
                            onValueChange = { importValue = it },
                            onScanQr = { showQrScanner = true },
                            onPickFile = {
                                openFileLauncher.launch(arrayOf("text/*", "application/toml", "application/octet-stream", "*/*"))
                            },
                            onPasteClipboard = {
                                coroutineScope.launch {
                                    val clipData = clipboard.getClipEntry()?.clipData
                                    val pasted =
                                        if (clipData != null && clipData.itemCount > 0) {
                                            clipData.getItemAt(0).text?.toString()
                                        } else {
                                            null
                                        }
                                    if (pasted.isNullOrBlank()) {
                                        toast(context.getString(R.string.toml_clipboard_empty))
                                    } else {
                                        importValue = TextFieldValue(pasted)
                                    }
                                }
                            },
                            onConfirmImport = {
                                when (val current = validation) {
                                    is ImportValidation.Valid -> {
                                        if (current.networkName in existingNetworkNames) {
                                            pendingDuplicate =
                                                ImportValidation.Duplicate(
                                                    config = current.config,
                                                    networkName = current.networkName,
                                                    warnings = current.warnings,
                                                )
                                        } else {
                                            onImported(
                                                TomlImportAction.CreateNew(
                                                    current.config.copy(networkName = current.networkName),
                                                ),
                                            )
                                        }
                                    }

                                    is ImportValidation.Duplicate -> {
                                        pendingDuplicate = current
                                    }

                                    ImportValidation.Empty,
                                    is ImportValidation.Invalid,
                                    -> {
                                        haptics.reject()
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showQrScanner) {
        TomlQrScannerDialog(
            onDismiss = { showQrScanner = false },
            onDecodedToml = { decoded ->
                showQrScanner = false
                importValue = TextFieldValue(decoded)
            },
        )
    }

    if (showQrExport && exportPayload.isSingleNetwork && exportPayload.toml.isNotBlank()) {
        TomlQrExportSheet(
            networkName = exportPayload.networkName,
            toml = exportPayload.toml,
            suggestedPngFileName = exportPayload.fileName.removeSuffix(".toml") + ".png",
            palette = palette,
            onDismiss = { showQrExport = false },
        )
    }

    pendingDuplicate?.let { duplicate ->
        DuplicateNetworkImportDialog(
            duplicateName = duplicate.networkName,
            existingNetworkNames = existingNetworkNames,
            onReplace = {
                pendingDuplicate = null
                onImported(
                    TomlImportAction.ReplaceExisting(
                        duplicate.config.copy(networkName = duplicate.networkName),
                    ),
                )
            },
            onRename = { newName ->
                pendingDuplicate = null
                onImported(
                    TomlImportAction.CreateNew(
                        duplicate.config.copy(networkName = newName),
                    ),
                )
            },
            onDismiss = { pendingDuplicate = null },
        )
    }
}

@Composable
private fun TomlTopBar(
    mode: TomlIoMode,
    lockMode: Boolean,
    canShare: Boolean,
    canClear: Boolean,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
) {
    val title =
        when {
            lockMode && mode == TomlIoMode.Import -> stringResource(R.string.common_import)
            lockMode && mode == TomlIoMode.Export -> stringResource(R.string.editor_export_toml)
            else -> stringResource(R.string.toml_io_title)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.common_back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = title,
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
        )
        when (mode) {
            TomlIoMode.Export -> {
                IconButton(
                    onClick = onShare,
                    enabled = canShare,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = stringResource(R.string.toml_share),
                        tint =
                            if (canShare) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                            },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            TomlIoMode.Import -> {
                IconButton(
                    onClick = onClear,
                    enabled = canClear,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.common_clear),
                        tint =
                            if (canClear) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
                            },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TomlSegmentedControl(
    mode: TomlIoMode,
    palette: TomlPalette,
    onModeChange: (TomlIoMode) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.trackBg)
                .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SegmentedPill(
            label = stringResource(R.string.common_import),
            selected = mode == TomlIoMode.Import,
            palette = palette,
            onClick = { onModeChange(TomlIoMode.Import) },
            modifier = Modifier.weight(1f),
        )
        SegmentedPill(
            label = stringResource(R.string.common_export),
            selected = mode == TomlIoMode.Export,
            palette = palette,
            onClick = { onModeChange(TomlIoMode.Export) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SegmentedPill(
    label: String,
    selected: Boolean,
    palette: TomlPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) palette.activePillBg else Color.Transparent,
        animationSpec = tween(160),
        label = "segment_bg",
    )
    val textColor by animateColorAsState(
        targetValue =
            if (selected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        animationSpec = tween(160),
        label = "segment_fg",
    )
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(bgColor)
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style =
                MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    letterSpacing = 0.sp,
                ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ExportContent(
    networks: List<SavedNetwork>,
    selectedScope: String,
    lockMode: Boolean,
    payload: ExportPayload,
    palette: TomlPalette,
    onSelectScope: (String) -> Unit,
    onShowQr: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit,
) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!lockMode && networks.size > 1) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                networks.forEach { net ->
                    ScopeChip(
                        label = net.config.networkName.ifBlank { "default" },
                        selected = selectedScope == net.id,
                        palette = palette,
                        onClick = { onSelectScope(net.id) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Filename & byte size metadata row
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = payload.fileName,
                style =
                    MonoCodeStyle.copy(
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.toml_export_meta, payload.lineCount, formatBytes(payload.byteCount)),
                style =
                    MonoCodeStyle.copy(
                        fontSize = 12.sp,
                        color = palette.codeMuted,
                    ),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(10.dp))

        // Full-height soft code surface
        Surface(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = palette.codeBg,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            if (payload.toml.isBlank()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.toml_export_empty),
                        style = MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.sp),
                        color = palette.codeMuted,
                    )
                }
            } else {
                val highlighted =
                    remember(payload.toml, palette) {
                        highlightTomlThemed(payload.toml, palette)
                    }
                val linesCount = remember(payload.toml) { payload.lineCount.coerceAtLeast(1) }
                val gutterWidth =
                    remember(linesCount) {
                        (linesCount.toString().length * 9 + 14).coerceAtLeast(32).dp
                    }
                val lineNumbers =
                    remember(linesCount) {
                        LineNumberGutterCache.gutterText(linesCount)
                    }
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 14.dp),
                ) {
                    Text(
                        text = lineNumbers,
                        style =
                            MonoCodeStyle.copy(
                                color = palette.lineNumberFg,
                                textAlign = TextAlign.End,
                            ),
                        modifier =
                            Modifier
                                .widthIn(min = gutterWidth)
                                .padding(start = 10.dp, end = 10.dp),
                    )
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState())
                                .padding(end = 14.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                text = highlighted,
                                style = MonoCodeStyle.copy(color = palette.codeFg),
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Bottom pinned action bar (QR, Copy, Save)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val qrTint =
                if (payload.isSingleNetwork && payload.toml.isNotBlank()) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                }
            Surface(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = payload.toml.isNotBlank(), onClick = onShowQr),
                shape = RoundedCornerShape(12.dp),
                color = palette.secondaryButtonBg,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = AppIcons.QrCode2,
                        contentDescription = null,
                        tint = qrTint,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.toml_qr_export_action),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.sp,
                            ),
                        color = qrTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = payload.toml.isNotBlank()) {
                            onCopy()
                            copied = true
                        },
                shape = RoundedCornerShape(12.dp),
                color = palette.secondaryButtonBg,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (copied) AppIcons.Check else AppIcons.ContentCopy,
                        contentDescription = null,
                        tint = if (copied) palette.validFg else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                        style =
                            MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.sp,
                            ),
                        color = if (copied) palette.validFg else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = onSave,
                enabled = payload.toml.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                elevation =
                    ButtonDefaults.buttonElevation(
                        defaultElevation = 0.dp,
                        pressedElevation = 0.dp,
                    ),
                modifier =
                    Modifier
                        .weight(1f)
                        .height(48.dp),
            ) {
                Icon(
                    imageVector = AppIcons.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.common_save),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.sp,
                        ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ScopeChip(
    label: String,
    selected: Boolean,
    palette: TomlPalette,
    onClick: () -> Unit,
) {
    val bgColor =
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        } else {
            palette.trackBg
        }
    val fgColor =
        if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    Box(
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .background(bgColor)
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    letterSpacing = 0.sp,
                ),
            color = fgColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun ImportContent(
    value: TextFieldValue,
    validation: ImportValidation,
    palette: TomlPalette,
    onValueChange: (TextFieldValue) -> Unit,
    onScanQr: () -> Unit,
    onPickFile: () -> Unit,
    onPasteClipboard: () -> Unit,
    onConfirmImport: () -> Unit,
) {
    val cachedHighlight by produceState<CachedTomlHighlight?>(
        initialValue = null,
        key1 = value.text,
        key2 = palette,
    ) {
        val raw = value.text
        if (raw.isEmpty() || raw.length > MAX_LIVE_HIGHLIGHT_CHARS) {
            this.value = null
            return@produceState
        }
        delay(HIGHLIGHT_DEBOUNCE_MS)
        val annotated =
            withContext(Dispatchers.Default) {
                highlightTomlThemed(raw, palette)
            }
        this.value = CachedTomlHighlight(palette = palette, annotated = annotated)
    }
    val visualTransformation =
        remember(cachedHighlight, palette) {
            createLiveTomlVisualTransformation(cachedHighlight, palette)
        }

    val lineCount =
        remember(value.text) {
            countLines(value.text)
        }
    val gutterWidth =
        remember(lineCount) {
            (lineCount.toString().length * 9 + 14).coerceAtLeast(32).dp
        }
    val lineNumbers =
        remember(lineCount) {
            LineNumberGutterCache.gutterText(lineCount)
        }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top quick actions (Scan QR, Pick file, Paste)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickActionButton(
                icon = AppIcons.QrCodeScanner,
                label = stringResource(R.string.toml_scan_qr),
                palette = palette,
                onClick = onScanQr,
                modifier = Modifier.weight(1f),
            )
            QuickActionButton(
                icon = AppIcons.FolderOpen,
                label = stringResource(R.string.toml_choose_file),
                palette = palette,
                onClick = onPickFile,
                modifier = Modifier.weight(1f),
            )
            QuickActionButton(
                icon = AppIcons.ContentCopy,
                label = stringResource(R.string.common_paste),
                palette = palette,
                onClick = onPasteClipboard,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))

        // Full-height editable monospace TOML input area
        Surface(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = palette.codeBg,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 14.dp),
            ) {
                Text(
                    text = lineNumbers,
                    style =
                        MonoCodeStyle.copy(
                            color = palette.lineNumberFg,
                            textAlign = TextAlign.End,
                        ),
                    modifier =
                        Modifier
                            .widthIn(min = gutterWidth)
                            .padding(start = 10.dp, end = 10.dp),
                )
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                            .padding(end = 14.dp),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        textStyle = MonoCodeStyle.copy(color = palette.codeFg),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = visualTransformation,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .widthIn(min = 240.dp),
                        decorationBox = { innerTextField ->
                            Box {
                                if (value.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.toml_import_placeholder),
                                        style = MonoCodeStyle.copy(color = palette.codeMuted),
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Inline validation status banner
        AnimatedVisibility(
            visible = validation !is ImportValidation.Empty,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(120)),
        ) {
            when (validation) {
                is ImportValidation.Valid -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ValidationBanner(
                            dotColor = palette.validFg,
                            bgColor = palette.validBg,
                            textColor = palette.validFg,
                            message = stringResource(R.string.toml_detected_network, validation.networkName),
                        )
                        if (validation.warnings.isNotEmpty()) {
                            ValidationBanner(
                                dotColor = palette.warningFg,
                                bgColor = palette.warningBg,
                                textColor = palette.warningFg,
                                message =
                                    stringResource(
                                        R.string.toml_import_warnings,
                                        validation.warnings.size,
                                        validation.warnings.joinToString("; "),
                                    ),
                                maxLines = 6,
                            )
                        }
                    }
                }

                is ImportValidation.Duplicate -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ValidationBanner(
                            dotColor = palette.warningFg,
                            bgColor = palette.warningBg,
                            textColor = palette.warningFg,
                            message = stringResource(R.string.toml_duplicate_banner, validation.networkName),
                        )
                        if (validation.warnings.isNotEmpty()) {
                            ValidationBanner(
                                dotColor = palette.warningFg,
                                bgColor = palette.warningBg,
                                textColor = palette.warningFg,
                                message =
                                    stringResource(
                                        R.string.toml_import_warnings,
                                        validation.warnings.size,
                                        validation.warnings.joinToString("; "),
                                    ),
                                maxLines = 6,
                            )
                        }
                    }
                }

                is ImportValidation.Invalid -> {
                    ValidationBanner(
                        dotColor = palette.errorFg,
                        bgColor = palette.errorBg,
                        textColor = palette.errorFg,
                        message = validation.message,
                    )
                }

                ImportValidation.Empty -> {
                    Unit
                }
            }
        }

        if (validation !is ImportValidation.Empty) {
            Spacer(Modifier.height(12.dp))
        }

        // Bottom full-width primary button
        Button(
            onClick = onConfirmImport,
            enabled = validation is ImportValidation.Valid || validation is ImportValidation.Duplicate,
            shape = RoundedCornerShape(12.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            elevation =
                ButtonDefaults.buttonElevation(
                    defaultElevation = 0.dp,
                    pressedElevation = 0.dp,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
                    .height(48.dp),
        ) {
            Text(
                text = stringResource(R.string.common_import),
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
            )
        }
    }
}

@Composable
private fun QuickActionButton(
    icon: ImageVector,
    label: String,
    palette: TomlPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .height(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = palette.trackBg,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ValidationBanner(
    dotColor: Color,
    bgColor: Color,
    textColor: Color,
    message: String,
    maxLines: Int = 4,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(top = 5.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = message,
            style =
                MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    letterSpacing = 0.sp,
                ),
            color = textColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Immutable
internal data class ExportPayload(
    val toml: String,
    val fileName: String,
    val byteCount: Int,
    val lineCount: Int,
    val isSingleNetwork: Boolean,
    val networkName: String,
)

internal fun mergeDraftNetwork(
    networks: List<SavedNetwork>,
    draftNetwork: SavedNetwork?,
): List<SavedNetwork> {
    if (draftNetwork == null) return networks
    val index = networks.indexOfFirst { it.id == draftNetwork.id }
    return if (index >= 0) {
        networks.toMutableList().apply { this[index] = draftNetwork }
    } else {
        networks + draftNetwork
    }
}

internal fun resolveInitialExportScope(
    networks: List<SavedNetwork>,
    initialNetworkId: String?,
): String =
    when {
        initialNetworkId != null && networks.any { it.id == initialNetworkId } -> initialNetworkId
        networks.isNotEmpty() -> networks.first().id
        else -> initialNetworkId.orEmpty()
    }

internal fun buildExportPayload(
    networks: List<SavedNetwork>,
    scope: String,
): ExportPayload {
    if (networks.isEmpty()) {
        return ExportPayload(
            toml = "",
            fileName = "easytier.toml",
            byteCount = 0,
            lineCount = 0,
            isSingleNetwork = false,
            networkName = "",
        )
    }
    val target = networks.firstOrNull { it.id == scope } ?: networks.first()
    val toml = TomlGenerator.generate(target.config, includeInstanceId = false).trimEnd()
    return ExportPayload(
        toml = toml,
        fileName = suggestedTomlFileName(target.config.networkName),
        byteCount = toml.toByteArray(Charsets.UTF_8).size,
        lineCount = if (toml.isEmpty()) 0 else toml.count { it == '\n' } + 1,
        isSingleNetwork = true,
        networkName = target.config.networkName.ifBlank { "default" },
    )
}

internal suspend fun writeTomlToStream(
    content: String,
    nullStreamErrorMessage: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openOutputStream: () -> OutputStream?,
): Result<Unit> =
    withContext(dispatcher) {
        try {
            openOutputStream()?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException(nullStreamErrorMessage)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

internal suspend fun readTomlFromStream(
    maxBytes: Int = MAX_IMPORT_TOML_BYTES,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openInputStream: () -> InputStream?,
): Result<String?> {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    return withContext(dispatcher) {
        try {
            val text =
                openInputStream()?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var totalRead = 0
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (read > maxBytes - totalRead) {
                            throw IllegalStateException("File exceeds maximum size of $maxBytes bytes")
                        }
                        out.write(buffer, 0, read)
                        totalRead += read
                    }
                    out.toString(Charsets.UTF_8.name())
                }
            Result.success(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

private enum class DuplicateImportChoice {
    Replace,
    Rename,
}

@Composable
private fun DuplicateNetworkImportDialog(
    duplicateName: String,
    existingNetworkNames: Set<String>,
    onReplace: () -> Unit,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val suggestedName =
        remember(duplicateName, existingNetworkNames) {
            suggestUniqueNetworkName(duplicateName, existingNetworkNames)
        }
    var selectedChoice by remember(duplicateName) { mutableStateOf(DuplicateImportChoice.Rename) }
    var renameField by remember(duplicateName, suggestedName) {
        mutableStateOf(TextFieldValue(suggestedName, selection = TextRange(suggestedName.length)))
    }
    var errorMessage by remember(duplicateName) { mutableStateOf<String?>(null) }

    fun validateRename(raw: String): String? {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> context.getString(R.string.editor_err_empty_name)
            trimmed in existingNetworkNames -> context.getString(R.string.toml_duplicate_name_exists, trimmed)
            else -> null
        }
    }

    fun tryConfirm() {
        when (selectedChoice) {
            DuplicateImportChoice.Replace -> {
                onReplace()
            }

            DuplicateImportChoice.Rename -> {
                val trimmed = renameField.text.trim()
                val err = validateRename(trimmed)
                if (err != null) {
                    errorMessage = err
                    haptics.reject()
                    return
                }
                onRename(trimmed)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp),
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = stringResource(R.string.toml_duplicate_dialog_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.toml_duplicate_dialog_body, duplicateName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .selectable(
                                    selected = selectedChoice == DuplicateImportChoice.Replace,
                                    onClick = {
                                        selectedChoice = DuplicateImportChoice.Replace
                                        errorMessage = null
                                    },
                                    role = Role.RadioButton,
                                ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = selectedChoice == DuplicateImportChoice.Replace,
                            onClick = null,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.toml_duplicate_replace_title, duplicateName),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.toml_duplicate_replace_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .selectable(
                                        selected = selectedChoice == DuplicateImportChoice.Rename,
                                        onClick = { selectedChoice = DuplicateImportChoice.Rename },
                                        role = Role.RadioButton,
                                    ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(
                                selected = selectedChoice == DuplicateImportChoice.Rename,
                                onClick = null,
                            )
                            Text(
                                text = stringResource(R.string.toml_duplicate_rename_title),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        if (selectedChoice == DuplicateImportChoice.Rename) {
                            OutlinedTextField(
                                value = renameField,
                                onValueChange = { next ->
                                    renameField = next
                                    if (errorMessage != null) {
                                        errorMessage = validateRename(next.text)
                                    }
                                },
                                label = { Text(stringResource(R.string.editor_name)) },
                                singleLine = true,
                                isError = errorMessage != null,
                                supportingText = {
                                    Text(
                                        text = errorMessage ?: stringResource(R.string.toml_duplicate_rename_hint),
                                    )
                                },
                                textStyle = MaterialTheme.typography.bodyLarge,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { tryConfirm() }),
                                modifier =
                                    Modifier
                                        .padding(start = 32.dp)
                                        .fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = ::tryConfirm,
                shape = RoundedCornerShape(10.dp),
                elevation =
                    ButtonDefaults.buttonElevation(
                        defaultElevation = 0.dp,
                        pressedElevation = 0.dp,
                    ),
            ) {
                Text(stringResource(R.string.common_import))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

internal fun suggestUniqueNetworkName(
    baseName: String,
    existingNetworkNames: Set<String>,
): String {
    val normalizedBase = baseName.trim().ifBlank { "default" }
    if (normalizedBase !in existingNetworkNames) return normalizedBase
    var suffix = 2
    while ("$normalizedBase-$suffix" in existingNetworkNames) {
        suffix++
    }
    return "$normalizedBase-$suffix"
}

internal fun buildImportValidation(
    parseResult: Result<TomlParseOutput>,
    existingNetworkNames: Set<String>,
    fallbackError: String,
): ImportValidation =
    parseResult.fold(
        onSuccess = { output ->
            val normalizedName =
                output.config.networkName
                    .trim()
                    .ifBlank { "default" }
            if (normalizedName in existingNetworkNames) {
                ImportValidation.Duplicate(
                    config = output.config,
                    networkName = normalizedName,
                    warnings = output.warnings,
                )
            } else {
                ImportValidation.Valid(
                    config = output.config,
                    networkName = normalizedName,
                    warnings = output.warnings,
                )
            }
        },
        onFailure = { e ->
            ImportValidation.Invalid(e.message?.takeIf { it.isNotBlank() } ?: fallbackError)
        },
    )

private val FILE_NAME_SANITIZE_REGEX = Regex("[\\\\/:*?\"<>|\\s]+")

private fun suggestedTomlFileName(networkName: String): String =
    networkName
        .replace(FILE_NAME_SANITIZE_REGEX, "_")
        .trim('_', '.')
        .ifBlank { "easytier" } + ".toml"

private fun isTripleQuoteAt(
    text: String,
    idx: Int,
    quote: Char,
): Boolean = idx + 2 < text.length && text[idx] == quote && text[idx + 1] == quote && text[idx + 2] == quote

private fun formatBytes(bytes: Int): String =
    when {
        bytes < 1024 -> "$bytes B"
        else -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
    }

/**
 * 主题感知的 TOML 语法高亮（浅色/深色双色板高对比度）。
 * 注释灰斜体、表头主蓝加粗、字符串青绿、数值琥珀、布尔靛蓝。
 */
internal fun highlightTomlThemed(
    text: String,
    palette: TomlPalette,
): AnnotatedString {
    val builder = AnnotatedString.Builder(text.length)
    builder.append(text)
    val n = text.length
    var i = 0

    fun lineEnd(from: Int): Int {
        var j = from
        while (j < n && text[j] != '\n') j++
        return j
    }

    fun isLineStart(idx: Int): Boolean {
        var j = idx - 1
        while (j >= 0 && text[j] != '\n') {
            if (text[j] != ' ' && text[j] != '\t') return false
            j--
        }
        return true
    }

    while (i < n) {
        val ch = text[i]
        when {
            ch == '#' -> {
                val end = lineEnd(i)
                builder.addStyle(palette.commentSpanStyle, i, end)
                i = end
            }

            ch == '"' || ch == '\'' -> {
                val quote = ch
                val triple = isTripleQuoteAt(text, i, quote)
                var j = i + if (triple) 3 else 1
                var end = -1
                while (j < n) {
                    if (quote == '"' && text[j] == '\\') {
                        j += 2
                        continue
                    }
                    if (text[j] == quote) {
                        if (!triple) {
                            end = j + 1
                            break
                        }
                        if (isTripleQuoteAt(text, j, quote)) {
                            end = j + 3
                            break
                        }
                    }
                    if (!triple && text[j] == '\n') break
                    j++
                }
                if (end == -1) end = if (triple) n else lineEnd(i)
                builder.addStyle(palette.stringSpanStyle, i, end)
                i = end
            }

            ch == '[' && isLineStart(i) -> {
                val close = text.indexOf(']', i)
                val end = (if (close == -1) lineEnd(i) else close + 1).coerceAtMost(n)
                builder.addStyle(palette.sectionSpanStyle, i, end)
                i = end
            }

            isTokenStartChar(ch) -> {
                var j = i
                var hasDigit = false
                while (j < n) {
                    val c = text[j]
                    if (!isTokenBodyChar(c)) break
                    if (!hasDigit && c.isDigit()) hasDigit = true
                    j++
                }
                val len = j - i
                val style =
                    when {
                        (len == 4 && text.regionMatches(i, "true", 0, 4)) ||
                            (len == 5 && text.regionMatches(i, "false", 0, 5)) -> {
                            palette.boolSpanStyle
                        }

                        hasDigit -> {
                            palette.numberSpanStyle
                        }

                        else -> {
                            null
                        }
                    }
                if (style != null) builder.addStyle(style, i, j)
                i = j
            }

            else -> {
                i++
            }
        }
    }
    return builder.toAnnotatedString()
}

private fun isTokenStartChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == ':'

private fun isTokenBodyChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == ':' || ch == '+'
