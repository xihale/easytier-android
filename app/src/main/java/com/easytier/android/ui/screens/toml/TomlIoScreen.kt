package com.easytier.android.ui.screens.toml

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easytier.android.R
import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.toml.TomlParseOutput
import com.easytier.android.core.toml.TomlZipCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.SavedNetwork
import com.easytier.android.isSafeExternalImportUri
import com.easytier.android.ui.components.rememberHaptics
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.ui.screens.networks.DirectImportReviewReason
import com.easytier.android.util.Format
import com.easytier.android.util.LocalSecretAuthenticator
import com.easytier.android.util.SecureWindowEffect
import com.easytier.android.util.SensitiveClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream

/** TOML 导入/导出子页面模式。 */
enum class TomlIoMode {
    Import,
    Export,
}

/** ZIP 批量导入时回调给上层持久化的单条网络配置及其启用状态。 */
data class BatchImportNetwork(
    val config: NetworkConfig,
    val enabled: Boolean = true,
    val replaceExisting: Boolean = false,
)

internal const val EXPORT_SCOPE_ALL = "__ALL_ZIP__"
internal const val ZIP_EXPORT_CACHE_DIR = "zip_exports"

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

internal val LocalExportPayloadBuilder =
    staticCompositionLocalOf<(List<SavedNetwork>, String) -> ExportPayload> {
        ::buildExportPayload
    }

internal val LocalZipShareIntentPreparer =
    staticCompositionLocalOf<suspend (Context, ByteArray, String) -> Result<Intent>> {
        { context, bytes, fileName ->
            prepareZipShareIntent(
                context = context,
                bytes = bytes,
                fileName = fileName,
            )
        }
    }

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

internal enum class BatchDuplicatePolicy {
    Skip,
    Replace,
    Rename,
}

internal enum class BatchDuplicateSource {
    ExistingDevice,
    IntraArchive,
}

internal sealed interface BatchImportItemStatus {
    val isSelectable: Boolean
        get() = this is Ready || this is Replace || this is Rename

    val isConflict: Boolean
        get() = this is Duplicate || this is Replace || this is Rename

    data object Ready : BatchImportItemStatus

    data class Replace(
        val targetName: String,
    ) : BatchImportItemStatus

    data class Rename(
        val targetName: String,
        val source: BatchDuplicateSource,
    ) : BatchImportItemStatus

    data class Duplicate(
        val source: BatchDuplicateSource = BatchDuplicateSource.ExistingDevice,
    ) : BatchImportItemStatus

    data class Error(
        val message: String,
    ) : BatchImportItemStatus
}

@Immutable
internal data class BatchImportItem(
    val entryName: String,
    val networkName: String,
    val enabled: Boolean,
    val status: BatchImportItemStatus,
    val config: NetworkConfig?,
    val warnings: List<String> = emptyList(),
)

internal sealed interface OpenedImportFile {
    data class SingleToml(
        val content: String?,
    ) : OpenedImportFile

    data class ZipArchive(
        val archive: TomlZipCodec.ImportArchive,
    ) : OpenedImportFile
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
    selectedExportNetworkIds: List<String>? = null,
    initialImportText: String = "",
    initialReviewReason: DirectImportReviewReason? = null,
    initialBatchArchive: TomlZipCodec.ImportArchive? = null,
    initialBatchArchiveName: String = "",
    externalImportUri: Uri? = null,
    externalImportText: String? = null,
    externalImportRequestId: Long = 0L,
    onConsumeExternalImport: (Long) -> Unit = {},
    lockMode: Boolean = false,
    draftNetwork: SavedNetwork? = null,
    onBatchImported: (List<BatchImportNetwork>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val secretAuthenticator = LocalSecretAuthenticator.current
    val hostLifecycleOwner = LocalLifecycleOwner.current
    val haptics = rememberHaptics()
    val coroutineScope = rememberCoroutineScope()
    val importJobHolder =
        remember {
            object {
                var job: Job? = null
                var requestId: Long = 0L
            }
        }
    val zipShareIntentPreparer = LocalZipShareIntentPreparer.current
    var isImportingFile by remember { mutableStateOf(false) }
    var isSharingExport by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = if (isDark) DarkTomlPalette else LightTomlPalette

    var mode by rememberSaveable { mutableStateOf(initialMode) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
    var showQrExport by remember { mutableStateOf(false) }
    // 单次页面会话内解锁状态；退到后台（ON_STOP）自动重新锁定
    var exportUnlocked by remember { mutableStateOf(false) }

    SecureWindowEffect(
        enabled = exportUnlocked && (mode == TomlIoMode.Export || showQrExport),
        onStop = {
            exportUnlocked = false
            showQrExport = false
        },
    )
    var pendingDuplicate by remember { mutableStateOf<ImportValidation.Duplicate?>(null) }

    // --- Export state ---
    val effectiveNetworks =
        remember(networks, draftNetwork) {
            mergeDraftNetwork(networks, draftNetwork)
        }
    val exportTargetNetworks =
        remember(effectiveNetworks, selectedExportNetworkIds) {
            if (selectedExportNetworkIds.isNullOrEmpty()) {
                effectiveNetworks
            } else {
                val idSet = selectedExportNetworkIds.toSet()
                effectiveNetworks.filter { it.id in idSet }
            }
        }
    val isSelectiveZipExport = !selectedExportNetworkIds.isNullOrEmpty() && exportTargetNetworks.size > 1
    val canExportZip = isSelectiveZipExport || (!lockMode && exportTargetNetworks.size > 1)
    val initialScope =
        remember(exportTargetNetworks, initialNetworkId, isSelectiveZipExport) {
            if (isSelectiveZipExport) {
                EXPORT_SCOPE_ALL
            } else {
                resolveInitialExportScope(exportTargetNetworks, initialNetworkId)
            }
        }
    var selectedScope by rememberSaveable { mutableStateOf(initialScope) }
    LaunchedEffect(exportTargetNetworks, initialNetworkId, lockMode, isSelectiveZipExport) {
        if (exportTargetNetworks.isEmpty()) return@LaunchedEffect
        val validZipScope = canExportZip && selectedScope == EXPORT_SCOPE_ALL
        if (isSelectiveZipExport) {
            if (selectedScope != EXPORT_SCOPE_ALL) {
                selectedScope = EXPORT_SCOPE_ALL
            }
        } else if (!validZipScope && exportTargetNetworks.none { it.id == selectedScope }) {
            selectedScope = resolveInitialExportScope(exportTargetNetworks, initialNetworkId)
        }
    }

    val isZipExport = canExportZip && selectedScope == EXPORT_SCOPE_ALL
    val exportPayloadBuilder = LocalExportPayloadBuilder.current
    val exportPayload by produceState<ExportPayload?>(
        initialValue = if (mode == TomlIoMode.Export && exportTargetNetworks.isEmpty()) EmptyExportPayload else null,
        keys = arrayOf(mode, exportTargetNetworks, selectedScope, isZipExport, exportPayloadBuilder),
    ) {
        if (mode != TomlIoMode.Export || isZipExport) {
            value = null
            return@produceState
        }
        if (exportTargetNetworks.isEmpty()) {
            value = EmptyExportPayload
            return@produceState
        }
        value = null
        value =
            withContext(Dispatchers.Default) {
                exportPayloadBuilder(exportTargetNetworks, selectedScope)
            }
    }
    val zipArchive by produceState<TomlZipCodec.ExportArchive?>(
        initialValue = null,
        key1 = mode,
        key2 = exportTargetNetworks,
        key3 = isZipExport,
    ) {
        if (mode != TomlIoMode.Export || !isZipExport || exportTargetNetworks.isEmpty()) {
            value = null
            return@produceState
        }
        value = null
        value =
            withContext(Dispatchers.Default) {
                TomlZipCodec.encode(exportTargetNetworks)
            }
    }
    val zipFileName =
        remember(isZipExport) {
            TomlZipCodec.suggestedZipFileName()
        }
    val currentScopeHasSecret =
        if (isZipExport) {
            zipArchive?.hasSecret == true
        } else {
            exportPayload?.hasSecret == true
        }

    // --- Import state ---
    var importValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialImportText))
    }
    var reviewBannerDismissed by rememberSaveable(initialReviewReason) {
        mutableStateOf(false)
    }
    var batchArchive by remember { mutableStateOf(initialBatchArchive) }
    var batchArchiveName by remember {
        mutableStateOf(
            initialBatchArchiveName.takeIf { it.isNotBlank() }
                ?: if (initialBatchArchive != null) TomlZipCodec.suggestedZipFileName() else "",
        )
    }
    var batchDuplicatePolicy by remember { mutableStateOf(BatchDuplicatePolicy.Skip) }
    var selectedBatchEntries by remember { mutableStateOf<Set<String>>(emptySet()) }
    var previousSelectableEntries by remember(batchArchive) { mutableStateOf<Set<String>?>(null) }
    var lastPolicyForSelection by remember(batchArchive) { mutableStateOf(BatchDuplicatePolicy.Skip) }

    val existingNetworkNames =
        remember(networks) {
            networks.map { it.config.networkName.trim() }.toSet()
        }
    val parseFailedFallback = stringResource(R.string.toml_parse_failed)
    val batchItems =
        remember(batchArchive, existingNetworkNames, parseFailedFallback, batchDuplicatePolicy) {
            batchArchive
                ?.let { archive ->
                    buildBatchImportItems(
                        archive = archive,
                        existingNetworkNames = existingNetworkNames,
                        fallbackError = parseFailedFallback,
                        duplicatePolicy = batchDuplicatePolicy,
                    )
                }.orEmpty()
        }
    LaunchedEffect(batchArchive, batchDuplicatePolicy, batchItems) {
        val currentSelectable =
            batchItems
                .filter { it.status.isSelectable }
                .map { it.entryName }
                .toSet()
        val prevSelectable = previousSelectableEntries
        selectedBatchEntries =
            when {
                batchArchive == null -> {
                    emptySet()
                }

                prevSelectable == null -> {
                    currentSelectable
                }

                lastPolicyForSelection != batchDuplicatePolicy -> {
                    val newlySelectable = currentSelectable - prevSelectable
                    (selectedBatchEntries intersect currentSelectable) + newlySelectable
                }

                else -> {
                    selectedBatchEntries intersect currentSelectable
                }
            }
        previousSelectableEntries = currentSelectable
        lastPolicyForSelection = batchDuplicatePolicy
    }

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

    fun toast(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        } else {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun runWithExportUnlock(action: () -> Unit) {
        if (!currentScopeHasSecret || exportUnlocked) {
            action()
            return
        }
        secretAuthenticator.authenticate(
            context = context,
            title = resources.getString(R.string.biometric_export_title),
            subtitle = resources.getString(R.string.biometric_export_subtitle),
            onAuthenticated = {
                exportUnlocked = true
                action()
            },
            onCancelledOrFailed = {},
        )
    }

    fun shareExport() {
        if (isSharingExport) return
        if (isZipExport) {
            val archive = zipArchive ?: return
            if (archive.networkCount == 0) return
            runWithExportUnlock {
                if (isSharingExport) return@runWithExportUnlock
                isSharingExport = true
                coroutineScope.launch {
                    try {
                        zipShareIntentPreparer(context, archive.zipBytes, zipFileName).fold(
                            onSuccess = { send ->
                                try {
                                    context.startActivity(
                                        Intent.createChooser(send, resources.getString(R.string.toml_zip_share_chooser)),
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    toast(resources.getString(R.string.toml_zip_share_failed, e.message ?: ""))
                                }
                            },
                            onFailure = { e ->
                                toast(resources.getString(R.string.toml_zip_share_failed, e.message ?: ""))
                            },
                        )
                    } finally {
                        isSharingExport = false
                    }
                }
            }
            return
        }
        val payload = exportPayload ?: return
        if (payload.toml.isBlank()) return
        runWithExportUnlock {
            if (isSharingExport) return@runWithExportUnlock
            isSharingExport = true
            try {
                val send =
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, payload.fileName)
                        putExtra(Intent.EXTRA_TEXT, payload.toml)
                    }
                context.startActivity(
                    Intent.createChooser(send, resources.getString(R.string.toml_share_chooser)),
                )
            } finally {
                isSharingExport = false
            }
        }
    }

    fun saveBytesToUri(
        uri: Uri,
        bytes: ByteArray,
        fileName: String,
    ) {
        val writeFailedMessage = resources.getString(R.string.toml_write_failed)
        coroutineScope.launch {
            writeBytesToStream(
                bytes = bytes,
                nullStreamErrorMessage = writeFailedMessage,
            ) {
                context.contentResolver.openOutputStream(uri)
            }.fold(
                onSuccess = { toast(resources.getString(R.string.toml_saved, fileName)) },
                onFailure = { e -> toast(resources.getString(R.string.toml_save_failed, e.message ?: "")) },
            )
        }
    }

    val saveFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val payload = exportPayload ?: return@rememberLauncherForActivityResult
            saveBytesToUri(
                uri = uri,
                bytes = payload.toml.toByteArray(Charsets.UTF_8),
                fileName = payload.fileName,
            )
        }

    val saveZipLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val bytes = zipArchive?.zipBytes ?: return@rememberLauncherForActivityResult
            saveBytesToUri(
                uri = uri,
                bytes = bytes,
                fileName = zipFileName,
            )
        }

    val saveQrPngLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/png"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val payload = exportPayload ?: return@rememberLauncherForActivityResult
            if (!payload.isSingleNetwork || payload.toml.isBlank()) return@rememberLauncherForActivityResult
            val suggestedPngFileName = payload.fileName.removeSuffix(".toml") + ".png"
            val writeFailedMessage = resources.getString(R.string.toml_write_failed)
            val renderFailedMessage = resources.getString(R.string.toml_qr_export_render_failed)
            coroutineScope.launch {
                val qrState = buildQrExportUiState(payload.toml)
                val bitmap = (qrState as? QrExportUiState.Success)?.bitmapResult?.getOrNull()
                if (bitmap == null) {
                    toast(resources.getString(R.string.toml_qr_save_failed, renderFailedMessage))
                    return@launch
                }
                try {
                    TomlQrImageHelper
                        .writeQrPngToStream(
                            bitmap = bitmap,
                            nullStreamErrorMessage = writeFailedMessage,
                        ) {
                            context.contentResolver.openOutputStream(uri)
                        }.fold(
                            onSuccess = {
                                toast(resources.getString(R.string.toml_qr_saved, suggestedPngFileName))
                            },
                            onFailure = { e ->
                                toast(resources.getString(R.string.toml_qr_save_failed, e.message ?: ""))
                            },
                        )
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
        }

    fun importFromUri(uri: Uri) {
        if (!isSafeExternalImportUri(context, uri)) {
            haptics.reject()
            toast(resources.getString(R.string.toml_import_uri_blocked))
            return
        }
        importJobHolder.job?.cancel()
        val requestId = ++importJobHolder.requestId
        isImportingFile = true
        importJobHolder.job =
            coroutineScope.launch {
                try {
                    val (mimeType, displayName) = queryImportMetadata(context, uri)
                    readImportFileFromStream(
                        mimeType = mimeType,
                        fileName = displayName,
                    ) {
                        context.contentResolver.openInputStream(uri)
                    }.fold(
                        onSuccess = { opened ->
                            when (opened) {
                                is OpenedImportFile.ZipArchive -> {
                                    if (opened.archive.entries.isEmpty()) {
                                        haptics.reject()
                                        toast(resources.getString(R.string.toml_zip_no_configs))
                                    } else {
                                        batchArchiveName =
                                            displayName?.takeIf { it.isNotBlank() } ?: TomlZipCodec.suggestedZipFileName()
                                        batchDuplicatePolicy = BatchDuplicatePolicy.Skip
                                        batchArchive = opened.archive
                                        importValue = TextFieldValue("")
                                    }
                                }

                                is OpenedImportFile.SingleToml -> {
                                    if (opened.content.isNullOrBlank()) {
                                        haptics.reject()
                                        toast(resources.getString(R.string.toml_file_empty))
                                    } else {
                                        batchArchive = null
                                        batchArchiveName = ""
                                        batchDuplicatePolicy = BatchDuplicatePolicy.Skip
                                        selectedBatchEntries = emptySet()
                                        importValue = TextFieldValue(opened.content)
                                    }
                                }
                            }
                        },
                        onFailure = { e ->
                            haptics.reject()
                            toast(resolveImportReadErrorMessage(resources, e))
                        },
                    )
                } finally {
                    if (importJobHolder.requestId == requestId) {
                        isImportingFile = false
                    }
                }
            }
    }

    fun importFromText(rawText: String) {
        importJobHolder.job?.cancel()
        ++importJobHolder.requestId
        isImportingFile = false
        if (rawText.isBlank()) {
            haptics.reject()
            toast(resources.getString(R.string.toml_shared_text_empty))
            return
        }
        if (
            rawText.length > MAX_IMPORT_TOML_BYTES ||
            rawText.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_TOML_BYTES
        ) {
            haptics.reject()
            toast(resources.getString(R.string.toml_shared_text_too_large))
            return
        }
        batchArchive = null
        batchArchiveName = ""
        batchDuplicatePolicy = BatchDuplicatePolicy.Skip
        selectedBatchEntries = emptySet()
        importValue = TextFieldValue(rawText)
    }

    LaunchedEffect(externalImportUri, externalImportText, externalImportRequestId) {
        val uri = externalImportUri
        val text = externalImportText
        if (uri == null && text == null) return@LaunchedEffect
        onConsumeExternalImport(externalImportRequestId)
        if (uri != null) {
            importFromUri(uri)
        } else if (text != null) {
            importFromText(text)
        }
    }

    val openFileLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            importFromUri(uri)
        }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TomlTopBar(
                mode = mode,
                lockMode = lockMode,
                canShare =
                    !isSharingExport &&
                        if (isZipExport) {
                            (zipArchive?.networkCount ?: 0) > 0
                        } else {
                            exportPayload?.toml?.isNotBlank() == true
                        },
                canClear = !isImportingFile && (importValue.text.isNotEmpty() || batchArchive != null),
                onBack = onBack,
                onShare = ::shareExport,
                onClear = {
                    importValue = TextFieldValue("")
                    batchArchive = null
                    batchArchiveName = ""
                    batchDuplicatePolicy = BatchDuplicatePolicy.Skip
                    selectedBatchEntries = emptySet()
                },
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
                            networks = exportTargetNetworks,
                            selectedScope = selectedScope,
                            isZipScope = isZipExport,
                            lockMode = lockMode,
                            payload = exportPayload,
                            zipArchive = zipArchive,
                            zipFileName = zipFileName,
                            hasSecret = currentScopeHasSecret,
                            palette = palette,
                            exportUnlocked = exportUnlocked,
                            onSelectScope = { selectedScope = it },
                            onToggleUnlock = {
                                if (exportUnlocked) {
                                    exportUnlocked = false
                                    showQrExport = false
                                } else {
                                    runWithExportUnlock {}
                                }
                            },
                            onShowQr = {
                                if (isZipExport) {
                                    toast(resources.getString(R.string.toml_qr_export_single_only))
                                } else {
                                    val payload = exportPayload ?: return@ExportContent
                                    if (!payload.isSingleNetwork) {
                                        toast(resources.getString(R.string.toml_qr_export_single_only))
                                    } else if (payload.toml.isNotBlank()) {
                                        runWithExportUnlock {
                                            showQrExport = true
                                        }
                                    }
                                }
                            },
                            onCopy = { onCopied ->
                                val toml = exportPayload?.toml ?: return@ExportContent
                                if (toml.isNotBlank()) {
                                    runWithExportUnlock {
                                        coroutineScope.launch {
                                            clipboard.setClipEntry(
                                                SensitiveClipboard.createSensitiveClipEntry("toml", toml),
                                            )
                                            onCopied()
                                            toast(resources.getString(R.string.toml_copied_clipboard))
                                        }
                                    }
                                }
                            },
                            onShare = ::shareExport,
                            onSave = {
                                if (isZipExport) {
                                    if ((zipArchive?.networkCount ?: 0) > 0) {
                                        runWithExportUnlock {
                                            saveZipLauncher.launch(zipFileName)
                                        }
                                    }
                                } else {
                                    val payload = exportPayload ?: return@ExportContent
                                    if (payload.toml.isNotBlank()) {
                                        runWithExportUnlock {
                                            saveFileLauncher.launch(payload.fileName)
                                        }
                                    }
                                }
                            },
                        )
                    }

                    TomlIoMode.Import -> {
                        ImportContent(
                            value = importValue,
                            validation = validation,
                            reviewReason = if (reviewBannerDismissed || batchArchive != null) null else initialReviewReason,
                            onDismissReviewBanner = { reviewBannerDismissed = true },
                            batchArchiveName = batchArchiveName,
                            batchItems = batchItems,
                            selectedBatchEntries = selectedBatchEntries,
                            batchDuplicatePolicy = batchDuplicatePolicy,
                            isImportingFile = isImportingFile,
                            palette = palette,
                            onValueChange = { importValue = it },
                            onToggleBatchEntry = { entryName ->
                                selectedBatchEntries =
                                    if (entryName in selectedBatchEntries) {
                                        selectedBatchEntries - entryName
                                    } else {
                                        selectedBatchEntries + entryName
                                    }
                            },
                            onToggleAllBatchEntries = { selectAll ->
                                selectedBatchEntries =
                                    if (selectAll) {
                                        batchItems
                                            .filter { it.status.isSelectable }
                                            .map { it.entryName }
                                            .toSet()
                                    } else {
                                        emptySet()
                                    }
                            },
                            onBatchDuplicatePolicyChange = { policy ->
                                batchDuplicatePolicy = policy
                            },
                            onScanQr = { showQrScanner = true },
                            onPickFile = {
                                openFileLauncher.launch(
                                    arrayOf(
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "text/*",
                                        "application/toml",
                                        "application/octet-stream",
                                        "*/*",
                                    ),
                                )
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
                                        toast(resources.getString(R.string.toml_clipboard_empty))
                                    } else {
                                        batchArchive = null
                                        batchArchiveName = ""
                                        batchDuplicatePolicy = BatchDuplicatePolicy.Skip
                                        selectedBatchEntries = emptySet()
                                        importValue = TextFieldValue(pasted)
                                    }
                                }
                            },
                            onConfirmImport = {
                                if (batchArchive != null) {
                                    val chosen =
                                        batchItems
                                            .filter {
                                                it.status.isSelectable &&
                                                    it.entryName in selectedBatchEntries &&
                                                    it.config != null
                                            }.map { item ->
                                                val targetName =
                                                    when (val status = item.status) {
                                                        is BatchImportItemStatus.Replace -> status.targetName
                                                        is BatchImportItemStatus.Rename -> status.targetName
                                                        else -> item.networkName
                                                    }
                                                BatchImportNetwork(
                                                    config = item.config!!.copy(networkName = targetName),
                                                    enabled = item.enabled,
                                                    replaceExisting = item.status is BatchImportItemStatus.Replace,
                                                )
                                            }
                                    if (chosen.isNotEmpty()) {
                                        onBatchImported(chosen)
                                    } else {
                                        haptics.reject()
                                    }
                                    return@ImportContent
                                }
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
                batchArchive = null
                batchArchiveName = ""
                batchDuplicatePolicy = BatchDuplicatePolicy.Skip
                selectedBatchEntries = emptySet()
                importValue = TextFieldValue(decoded)
            },
            hostLifecycleOwner = hostLifecycleOwner,
        )
    }

    val qrPayload = exportPayload
    if (
        showQrExport &&
        !isZipExport &&
        qrPayload != null &&
        (!qrPayload.hasSecret || exportUnlocked) &&
        qrPayload.isSingleNetwork &&
        qrPayload.toml.isNotBlank()
    ) {
        TomlQrExportSheet(
            networkName = qrPayload.networkName,
            toml = qrPayload.toml,
            suggestedPngFileName = qrPayload.fileName.removeSuffix(".toml") + ".png",
            palette = palette,
            onDismiss = { showQrExport = false },
            onSavePng = {
                val currentPayload = exportPayload
                if (currentPayload != null && currentPayload.isSingleNetwork && currentPayload.toml.isNotBlank()) {
                    runWithExportUnlock {
                        saveQrPngLauncher.launch(currentPayload.fileName.removeSuffix(".toml") + ".png")
                    }
                }
            },
            onSaveToml = {
                val currentPayload = exportPayload
                if (currentPayload != null && currentPayload.toml.isNotBlank()) {
                    runWithExportUnlock {
                        saveFileLauncher.launch(currentPayload.fileName)
                    }
                }
            },
            onShareToml = ::shareExport,
            hostLifecycleOwner = hostLifecycleOwner,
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
    isZipScope: Boolean,
    lockMode: Boolean,
    payload: ExportPayload?,
    zipArchive: TomlZipCodec.ExportArchive?,
    zipFileName: String,
    hasSecret: Boolean,
    palette: TomlPalette,
    exportUnlocked: Boolean,
    onSelectScope: (String) -> Unit,
    onToggleUnlock: () -> Unit,
    onShowQr: () -> Unit,
    onCopy: (onCopied: () -> Unit) -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }
    val isZipExport = isZipScope && zipArchive != null
    val isPayloadReady = payload != null && payload.toml.isNotBlank()

    val previewToml =
        remember(payload, exportUnlocked) {
            if (payload == null) {
                ""
            } else if (exportUnlocked) {
                payload.toml
            } else {
                payload.redactedToml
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
                ScopeChip(
                    label = stringResource(R.string.toml_export_all),
                    selected = selectedScope == EXPORT_SCOPE_ALL,
                    palette = palette,
                    onClick = { onSelectScope(EXPORT_SCOPE_ALL) },
                )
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
                text = if (isZipScope) zipFileName else payload?.fileName.orEmpty(),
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
                text =
                    when {
                        isZipExport -> {
                            stringResource(
                                R.string.toml_zip_export_meta,
                                zipArchive.networkCount,
                                Format.bytes(zipArchive.zipBytes.size.toLong()),
                            )
                        }

                        !isZipScope && payload != null -> {
                            stringResource(
                                R.string.toml_export_meta,
                                payload.lineCount,
                                Format.bytes(payload.byteCount.toLong()),
                            )
                        }

                        else -> {
                            ""
                        }
                    },
                style =
                    MonoCodeStyle.copy(
                        fontSize = 12.sp,
                        color = palette.codeMuted,
                    ),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(10.dp))

        if (hasSecret) {
            ExportSecretLockBanner(
                unlocked = exportUnlocked,
                isZipScope = isZipScope,
                onToggleUnlock = onToggleUnlock,
            )
            Spacer(Modifier.height(10.dp))
        }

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
            if (isZipExport) {
                ZipExportPreviewCard(
                    archive = zipArchive,
                    palette = palette,
                )
            } else if (isZipScope || payload == null) {
                val exportLoadingDesc = stringResource(R.string.toml_export_loading)
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .semantics { contentDescription = exportLoadingDesc },
                    )
                }
            } else if (previewToml.isBlank()) {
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
                val primaryColor = MaterialTheme.colorScheme.primary
                val redactedHighlightColor = if (!exportUnlocked) primaryColor else null
                val highlighted by produceState(
                    initialValue = AnnotatedString(previewToml),
                    key1 = previewToml,
                    key2 = palette,
                    key3 = redactedHighlightColor,
                ) {
                    val plain = AnnotatedString(previewToml)
                    value = plain
                    if (previewToml.isEmpty() || previewToml.length > MAX_LIVE_HIGHLIGHT_CHARS) {
                        return@produceState
                    }
                    value =
                        withContext(Dispatchers.Default) {
                            highlightTomlExport(
                                text = previewToml,
                                palette = palette,
                                redactedHighlightColor = redactedHighlightColor,
                            )
                        }
                }
                val linesCount = remember(payload.lineCount) { payload.lineCount.coerceAtLeast(1) }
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

        // Bottom pinned action bar (ZIP: Share + Save; Single network: QR + Copy + Save)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isZipScope) {
                val zipReady = (zipArchive?.networkCount ?: 0) > 0
                val shareTint =
                    if (zipReady) {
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
                            .clickable(enabled = zipReady, onClick = onShare),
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
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                            tint = shareTint,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.toml_share),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 0.sp,
                                ),
                            color = shareTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                val qrActive = payload != null && payload.isSingleNetwork && payload.toml.isNotBlank()
                val qrTint =
                    if (qrActive) {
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
                            .clickable(enabled = isPayloadReady, onClick = onShowQr),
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

                val copyActive = isPayloadReady
                val copyTint =
                    when {
                        copied && copyActive -> palette.validFg
                        copyActive -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    }
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = isPayloadReady) {
                                onCopy {
                                    if (copyActive) {
                                        copied = true
                                    }
                                }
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
                            imageVector = if (copied && copyActive) AppIcons.Check else AppIcons.ContentCopy,
                            contentDescription = null,
                            tint = copyTint,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(if (copied && copyActive) R.string.common_copied else R.string.common_copy),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 0.sp,
                                ),
                            color = copyTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Button(
                onClick = onSave,
                enabled = if (isZipScope) (zipArchive?.networkCount ?: 0) > 0 else isPayloadReady,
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
private fun ZipExportPreviewCard(
    archive: TomlZipCodec.ExportArchive,
    palette: TomlPalette,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Icon(
                    imageVector = AppIcons.FolderZip,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.toml_zip_contents_title),
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.toml_zip_excludes_instance_id),
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        letterSpacing = 0.sp,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
        ) {
            archive.entries.forEachIndexed { index, entry ->
                if (index > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        thickness = 1.dp,
                    )
                }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.fileName,
                            style =
                                MonoCodeStyle.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        val subtitle =
                            when {
                                entry.isManifest -> stringResource(R.string.toml_zip_manifest_desc)
                                entry.enabled == true -> stringResource(R.string.toml_zip_entry_enabled)
                                else -> stringResource(R.string.toml_zip_entry_disabled)
                            }
                        val subtitleColor =
                            if (!entry.isManifest && entry.enabled == false) {
                                palette.codeMuted
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        Text(
                            text = subtitle,
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp,
                                    letterSpacing = 0.sp,
                                ),
                            color = subtitleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = Format.bytes(entry.byteSize.toLong()),
                        style =
                            MonoCodeStyle.copy(
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExportSecretLockBanner(
    unlocked: Boolean,
    isZipScope: Boolean,
    onToggleUnlock: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bannerBg = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.14f else 0.09f)
    val bannerBorder = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.28f else 0.18f)
    val iconBoxBg = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = if (isDark) 0.9f else 0.85f)
    val titleRes =
        when {
            isZipScope && unlocked -> R.string.toml_zip_secret_unlocked_title
            isZipScope -> R.string.toml_zip_secret_locked_title
            unlocked -> R.string.toml_secret_unlocked_title
            else -> R.string.toml_secret_locked_title
        }
    val subtitleRes =
        when {
            isZipScope && unlocked -> R.string.toml_zip_secret_unlocked_subtitle
            isZipScope -> R.string.toml_zip_secret_locked_subtitle
            unlocked -> R.string.toml_secret_unlocked_subtitle
            else -> R.string.toml_secret_locked_subtitle
        }
    val actionRes =
        when {
            !unlocked -> R.string.toml_secret_unlock
            isZipScope -> R.string.toml_secret_lock
            else -> R.string.toml_secret_hide
        }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = bannerBg,
        border = BorderStroke(1.dp, bannerBorder),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = RoundedCornerShape(12.dp),
                color = iconBoxBg,
                border = BorderStroke(1.dp, bannerBorder),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (unlocked) AppIcons.LockOpen else AppIcons.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(titleRes),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(subtitleRes),
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            lineHeight = 16.sp,
                            letterSpacing = 0.sp,
                        ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Button(
                onClick = onToggleUnlock,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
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
                modifier = Modifier.defaultMinSize(minHeight = 36.dp),
            ) {
                Text(
                    text = stringResource(actionRes),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.sp,
                        ),
                    maxLines = 1,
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
internal fun ImportContent(
    value: TextFieldValue,
    validation: ImportValidation,
    batchArchiveName: String,
    batchItems: List<BatchImportItem>,
    selectedBatchEntries: Set<String>,
    palette: TomlPalette,
    onValueChange: (TextFieldValue) -> Unit,
    onToggleBatchEntry: (String) -> Unit,
    onToggleAllBatchEntries: (Boolean) -> Unit,
    onScanQr: () -> Unit,
    onPickFile: () -> Unit,
    onPasteClipboard: () -> Unit,
    onConfirmImport: () -> Unit,
    reviewReason: DirectImportReviewReason? = null,
    onDismissReviewBanner: () -> Unit = {},
    batchDuplicatePolicy: BatchDuplicatePolicy = BatchDuplicatePolicy.Skip,
    onBatchDuplicatePolicyChange: (BatchDuplicatePolicy) -> Unit = {},
    isImportingFile: Boolean = false,
) {
    val isBatchMode = batchItems.isNotEmpty()
    val readyItems =
        remember(batchItems) {
            batchItems.filter { it.status.isSelectable }
        }
    val selectedReadyCount =
        remember(readyItems, selectedBatchEntries) {
            readyItems.count { it.entryName in selectedBatchEntries }
        }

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
        AnimatedVisibility(
            visible = reviewReason != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(120)),
        ) {
            reviewReason?.let { reason ->
                Column {
                    DirectImportReviewBanner(
                        reason = reason,
                        palette = palette,
                        onDismiss = onDismissReviewBanner,
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }
        }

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

        if (isImportingFile) {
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
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.toml_import_loading),
                        style = MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.sp),
                        color = palette.codeMuted,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        } else if (isBatchMode) {
            BatchImportReviewCard(
                archiveName = batchArchiveName,
                items = batchItems,
                selectedEntries = selectedBatchEntries,
                readyCount = readyItems.size,
                selectedReadyCount = selectedReadyCount,
                duplicatePolicy = batchDuplicatePolicy,
                palette = palette,
                onDuplicatePolicyChange = onBatchDuplicatePolicyChange,
                onToggleEntry = onToggleBatchEntry,
                onToggleAll = onToggleAllBatchEntries,
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
        } else {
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

                    ImportValidation.Empty -> {}
                }
            }

            if (validation !is ImportValidation.Empty) {
                Spacer(Modifier.height(12.dp))
            }
        }

        // Bottom full-width primary button
        Button(
            onClick = onConfirmImport,
            enabled =
                !isImportingFile &&
                    if (isBatchMode) {
                        selectedReadyCount > 0
                    } else {
                        validation is ImportValidation.Valid ||
                            validation is ImportValidation.Duplicate
                    },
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
                text =
                    if (isBatchMode) {
                        stringResource(R.string.toml_zip_import_action, selectedReadyCount)
                    } else {
                        stringResource(R.string.common_import)
                    },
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
private fun BatchImportReviewCard(
    archiveName: String,
    items: List<BatchImportItem>,
    selectedEntries: Set<String>,
    readyCount: Int,
    selectedReadyCount: Int,
    duplicatePolicy: BatchDuplicatePolicy,
    palette: TomlPalette,
    onDuplicatePolicyChange: (BatchDuplicatePolicy) -> Unit,
    onToggleEntry: (String) -> Unit,
    onToggleAll: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasConflicts =
        remember(items) {
            items.any { it.status.isConflict }
        }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = palette.codeBg,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = AppIcons.FolderZip,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = archiveName.ifBlank { TomlZipCodec.suggestedZipFileName() },
                            style =
                                MonoCodeStyle.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.toml_zip_batch_summary, selectedReadyCount, readyCount),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (readyCount > 1) {
                    val allSelected = selectedReadyCount == readyCount
                    TextButton(
                        onClick = { onToggleAll(!allSelected) },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (allSelected) R.string.toml_zip_deselect_all else R.string.toml_zip_select_all,
                                ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (hasConflicts) {
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.toml_zip_conflict_policy_label),
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.sp,
                            ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                            label = stringResource(R.string.toml_zip_policy_skip),
                            selected = duplicatePolicy == BatchDuplicatePolicy.Skip,
                            palette = palette,
                            onClick = { onDuplicatePolicyChange(BatchDuplicatePolicy.Skip) },
                            modifier = Modifier.weight(1f),
                        )
                        SegmentedPill(
                            label = stringResource(R.string.toml_zip_policy_replace),
                            selected = duplicatePolicy == BatchDuplicatePolicy.Replace,
                            palette = palette,
                            onClick = { onDuplicatePolicyChange(BatchDuplicatePolicy.Replace) },
                            modifier = Modifier.weight(1f),
                        )
                        SegmentedPill(
                            label = stringResource(R.string.toml_zip_policy_rename),
                            selected = duplicatePolicy == BatchDuplicatePolicy.Rename,
                            palette = palette,
                            onClick = { onDuplicatePolicyChange(BatchDuplicatePolicy.Rename) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
            ) {
                items.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            thickness = 1.dp,
                        )
                    }
                    val isSelectable = item.status.isSelectable
                    val isChecked = isSelectable && item.entryName in selectedEntries
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .clickable(enabled = isSelectable) { onToggleEntry(item.entryName) }
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = if (isSelectable) ({ onToggleEntry(item.entryName) }) else null,
                            enabled = isSelectable,
                        )
                        Spacer(Modifier.width(4.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.networkName,
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.sp,
                                    ),
                                color =
                                    if (isSelectable) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.entryName,
                                style =
                                    MonoCodeStyle.copy(
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            when (val status = item.status) {
                                is BatchImportItemStatus.Error -> {
                                    Text(
                                        text = status.message,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = palette.errorFg,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                is BatchImportItemStatus.Rename -> {
                                    Text(
                                        text = stringResource(R.string.toml_zip_rename_target, status.targetName),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                is BatchImportItemStatus.Replace -> {
                                    Text(
                                        text = stringResource(R.string.toml_zip_replace_hint),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = palette.warningFg,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                is BatchImportItemStatus.Duplicate -> {
                                    if (status.source == BatchDuplicateSource.IntraArchive) {
                                        Text(
                                            text = stringResource(R.string.toml_zip_intra_duplicate_hint),
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                            color = palette.warningFg,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                BatchImportItemStatus.Ready -> {}
                            }
                            if (isSelectable && !item.enabled) {
                                Text(
                                    text = stringResource(R.string.toml_zip_entry_disabled),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = palette.codeMuted,
                                    maxLines = 1,
                                )
                            }
                            if (item.warnings.isNotEmpty()) {
                                Box(
                                    modifier =
                                        Modifier
                                            .padding(top = 2.dp)
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.warningBg)
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.toml_import_warnings,
                                                item.warnings.size,
                                                item.warnings.joinToString("; "),
                                            ),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = palette.warningFg,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        val (badgeText, badgeBg, badgeFg) =
                            when (item.status) {
                                BatchImportItemStatus.Ready -> {
                                    Triple(
                                        stringResource(R.string.toml_zip_status_ready),
                                        palette.validBg,
                                        palette.validFg,
                                    )
                                }

                                is BatchImportItemStatus.Replace -> {
                                    Triple(
                                        stringResource(R.string.toml_zip_status_replace),
                                        palette.warningBg,
                                        palette.warningFg,
                                    )
                                }

                                is BatchImportItemStatus.Rename -> {
                                    Triple(
                                        stringResource(R.string.toml_zip_status_rename),
                                        palette.validBg,
                                        palette.validFg,
                                    )
                                }

                                is BatchImportItemStatus.Duplicate -> {
                                    Triple(
                                        stringResource(R.string.toml_zip_status_duplicate),
                                        palette.warningBg,
                                        palette.warningFg,
                                    )
                                }

                                is BatchImportItemStatus.Error -> {
                                    Triple(
                                        stringResource(R.string.toml_zip_status_error),
                                        palette.errorBg,
                                        palette.errorFg,
                                    )
                                }
                            }
                        Box(
                            modifier =
                                Modifier
                                    .clip(CircleShape)
                                    .background(badgeBg)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = badgeText,
                                style =
                                    MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 0.sp,
                                    ),
                                color = badgeFg,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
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
private fun DirectImportReviewBanner(
    reason: DirectImportReviewReason,
    palette: TomlPalette,
    onDismiss: () -> Unit,
) {
    val isError = reason == DirectImportReviewReason.ParseError
    val bgColor = if (isError) palette.errorBg else palette.warningBg
    val fgColor = if (isError) palette.errorFg else palette.warningFg
    val message =
        when (reason) {
            DirectImportReviewReason.ParseError -> stringResource(R.string.toml_review_banner_parse_error)
            DirectImportReviewReason.Warnings -> stringResource(R.string.toml_review_banner_warnings)
            DirectImportReviewReason.DuplicateName -> stringResource(R.string.toml_review_banner_duplicate_name)
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fgColor),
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
            color = fgColor,
            modifier =
                Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
        )
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = AppIcons.Close,
                contentDescription = stringResource(R.string.common_close),
                tint = fgColor,
                modifier = Modifier.size(18.dp),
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
    val redactedToml: String,
    val hasSecret: Boolean,
    val fileName: String,
    val byteCount: Int,
    val lineCount: Int,
    val isSingleNetwork: Boolean,
    val networkName: String,
)

internal const val REDACTED_SECRET_PLACEHOLDER = "••••••••••••"

internal fun hasTomlSecret(toml: String): Boolean = TomlGenerator.hasSecret(toml)

internal fun redactTomlSecrets(toml: String): String = TomlGenerator.redactSecrets(toml, REDACTED_SECRET_PLACEHOLDER)

private fun highlightTomlExport(
    text: String,
    palette: TomlPalette,
    redactedHighlightColor: Color?,
): AnnotatedString {
    val base = highlightTomlThemed(text, palette)
    if (redactedHighlightColor == null) return base
    val placeholderToken = "\"$REDACTED_SECRET_PLACEHOLDER\""
    if (!text.contains(placeholderToken)) return base
    val builder = AnnotatedString.Builder(base)
    val redactedSpan = SpanStyle(color = redactedHighlightColor, fontWeight = FontWeight.Medium)
    var searchFrom = 0
    while (true) {
        val idx = text.indexOf(placeholderToken, searchFrom)
        if (idx == -1) break
        builder.addStyle(redactedSpan, idx, idx + placeholderToken.length)
        searchFrom = idx + placeholderToken.length
    }
    return builder.toAnnotatedString()
}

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

private val EmptyExportPayload =
    ExportPayload(
        toml = "",
        redactedToml = "",
        hasSecret = false,
        fileName = "easytier.toml",
        byteCount = 0,
        lineCount = 0,
        isSingleNetwork = false,
        networkName = "",
    )

internal fun buildExportPayload(
    networks: List<SavedNetwork>,
    scope: String,
): ExportPayload {
    if (networks.isEmpty()) {
        return EmptyExportPayload
    }
    val target = networks.firstOrNull { it.id == scope } ?: networks.first()
    val toml = TomlGenerator.generate(target.config, includeInstanceId = false).trimEnd()
    val hasSecret = hasTomlSecret(toml)
    return ExportPayload(
        toml = toml,
        redactedToml = if (hasSecret) redactTomlSecrets(toml) else toml,
        hasSecret = hasSecret,
        fileName = suggestedTomlFileName(target.config.networkName),
        byteCount = toml.toByteArray(Charsets.UTF_8).size,
        lineCount = if (toml.isEmpty()) 0 else toml.count { it == '\n' } + 1,
        isSingleNetwork = true,
        networkName = target.config.networkName.ifBlank { "default" },
    )
}

internal suspend fun writeBytesToStream(
    bytes: ByteArray,
    nullStreamErrorMessage: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openOutputStream: () -> OutputStream?,
): Result<Unit> =
    withContext(dispatcher) {
        try {
            openOutputStream()?.use { out ->
                out.write(bytes)
            } ?: throw IllegalStateException(nullStreamErrorMessage)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

internal suspend fun writeZipBytesToCacheFile(
    context: Context,
    bytes: ByteArray,
    fileName: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Result<File> =
    withContext(dispatcher) {
        try {
            val dir = File(context.cacheDir, ZIP_EXPORT_CACHE_DIR).apply { mkdirs() }
            val safeName =
                fileName
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .ifBlank { TomlZipCodec.suggestedZipFileName() }
            val file = File(dir, safeName)
            FileOutputStream(file).use { out ->
                out.write(bytes)
            }
            Result.success(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

internal suspend fun readImportFileFromStream(
    mimeType: String? = null,
    fileName: String? = null,
    maxTomlBytes: Int = MAX_IMPORT_TOML_BYTES,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openInputStream: () -> InputStream?,
): Result<OpenedImportFile> {
    require(maxTomlBytes >= 0) { "maxTomlBytes must be non-negative" }
    return withContext(dispatcher) {
        try {
            val rawStream = openInputStream() ?: return@withContext Result.success(OpenedImportFile.SingleToml(null))
            PushbackInputStream(rawStream, 4).use { pushback ->
                val header = ByteArray(4)
                var headerRead = 0
                while (headerRead < header.size) {
                    ensureActive()
                    val r = pushback.read(header, headerRead, header.size - headerRead)
                    if (r == -1) break
                    headerRead += r
                }
                if (headerRead > 0) {
                    pushback.unread(header, 0, headerRead)
                }
                val actualHeader = if (headerRead == header.size) header else header.copyOf(headerRead)
                if (TomlZipCodec.isZipData(actualHeader, mimeType = mimeType, fileName = fileName)) {
                    val decoded = TomlZipCodec.decode(pushback).getOrThrow()
                    Result.success(OpenedImportFile.ZipArchive(decoded))
                } else {
                    Result.success(OpenedImportFile.SingleToml(readBoundedUtf8(pushback, maxTomlBytes)))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

internal fun buildBatchImportItems(
    archive: TomlZipCodec.ImportArchive,
    existingNetworkNames: Set<String>,
    fallbackError: String,
    duplicatePolicy: BatchDuplicatePolicy = BatchDuplicatePolicy.Skip,
): List<BatchImportItem> {
    val reservedNames = HashSet<String>(existingNetworkNames.size + archive.entries.size)
    reservedNames.addAll(existingNetworkNames)
    for (entry in archive.entries) {
        entry.parseResult.getOrNull()?.let { output ->
            val normalizedName =
                output.config.networkName
                    .trim()
                    .ifBlank { "default" }
            reservedNames.add(normalizedName)
        }
    }
    val seenBatchNames = HashSet<String>(archive.entries.size)
    return archive.entries.map { entry ->
        entry.parseResult.fold(
            onSuccess = { output ->
                val normalizedName =
                    output.config.networkName
                        .trim()
                        .ifBlank { "default" }
                val isIntraArchiveDup = !seenBatchNames.add(normalizedName)
                val isDeviceDup = normalizedName in existingNetworkNames
                val status =
                    when {
                        !isIntraArchiveDup && !isDeviceDup -> {
                            BatchImportItemStatus.Ready
                        }

                        isIntraArchiveDup -> {
                            when (duplicatePolicy) {
                                BatchDuplicatePolicy.Skip,
                                BatchDuplicatePolicy.Replace,
                                -> {
                                    BatchImportItemStatus.Duplicate(BatchDuplicateSource.IntraArchive)
                                }

                                BatchDuplicatePolicy.Rename -> {
                                    val uniqueName = suggestUniqueNetworkName(normalizedName, reservedNames)
                                    reservedNames.add(uniqueName)
                                    BatchImportItemStatus.Rename(
                                        targetName = uniqueName,
                                        source = BatchDuplicateSource.IntraArchive,
                                    )
                                }
                            }
                        }

                        else -> {
                            when (duplicatePolicy) {
                                BatchDuplicatePolicy.Skip -> {
                                    BatchImportItemStatus.Duplicate(BatchDuplicateSource.ExistingDevice)
                                }

                                BatchDuplicatePolicy.Replace -> {
                                    BatchImportItemStatus.Replace(targetName = normalizedName)
                                }

                                BatchDuplicatePolicy.Rename -> {
                                    val uniqueName = suggestUniqueNetworkName(normalizedName, reservedNames)
                                    reservedNames.add(uniqueName)
                                    BatchImportItemStatus.Rename(
                                        targetName = uniqueName,
                                        source = BatchDuplicateSource.ExistingDevice,
                                    )
                                }
                            }
                        }
                    }
                BatchImportItem(
                    entryName = entry.entryName,
                    networkName = normalizedName,
                    enabled = entry.enabled,
                    status = status,
                    config = output.config,
                    warnings = output.warnings,
                )
            },
            onFailure = { e ->
                val fallbackName =
                    entry.entryName
                        .substringAfterLast('/')
                        .removeSuffix(".toml")
                        .ifBlank { entry.entryName }
                BatchImportItem(
                    entryName = entry.entryName,
                    networkName = fallbackName,
                    enabled = entry.enabled,
                    status = BatchImportItemStatus.Error(e.message?.takeIf { it.isNotBlank() } ?: fallbackError),
                    config = null,
                )
            },
        )
    }
}

internal suspend fun prepareZipShareIntent(
    context: Context,
    bytes: ByteArray,
    fileName: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    uriProvider: (Context, String, File) -> Uri = FileProvider::getUriForFile,
): Result<Intent> =
    withContext(dispatcher) {
        try {
            val file =
                writeZipBytesToCacheFile(
                    context = context,
                    bytes = bytes,
                    fileName = fileName,
                    dispatcher = dispatcher,
                ).getOrThrow()
            val uri = uriProvider(context, "${context.packageName}.fileprovider", file)
            val send =
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, fileName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            Result.success(send)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

internal suspend fun queryImportMetadata(
    context: Context,
    uri: Uri,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Pair<String?, String?> =
    withContext(dispatcher) {
        val mimeType =
            try {
                context.contentResolver.getType(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val displayName = queryDisplayName(context, uri, dispatcher)
        mimeType to displayName
    }

internal suspend fun queryDisplayName(
    context: Context,
    uri: Uri,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): String? =
    withContext(dispatcher) {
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
                } ?: uri.lastPathSegment
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

internal class ImportFileTooLargeException(
    val maxBytes: Int,
) : IllegalStateException("File exceeds maximum size of $maxBytes bytes")

internal fun resolveImportReadErrorMessage(
    resources: Resources,
    throwable: Throwable,
): String =
    when (throwable) {
        is ImportFileTooLargeException -> {
            resources.getString(R.string.toml_file_too_large)
        }

        is TomlZipCodec.ZipLimitExceededException -> {
            when (throwable.reason) {
                TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_COUNT -> {
                    resources.getString(R.string.toml_zip_error_too_many_entries, TomlZipCodec.MAX_ENTRIES)
                }

                TomlZipCodec.ZipLimitExceededException.LimitReason.ENTRY_SIZE -> {
                    resources.getString(R.string.toml_zip_error_entry_too_large)
                }

                TomlZipCodec.ZipLimitExceededException.LimitReason.TOTAL_SIZE -> {
                    resources.getString(R.string.toml_zip_error_total_too_large)
                }

                null -> {
                    resources.getString(R.string.toml_file_read_failed_generic)
                }
            }
        }

        is TomlZipCodec.ZipSecurityException -> {
            resources.getString(R.string.toml_zip_error_unsafe_path)
        }

        is TomlZipCodec.InvalidZipArchiveException -> {
            resources.getString(R.string.toml_zip_error_invalid_archive)
        }

        else -> {
            resources.getString(R.string.toml_file_read_failed_generic)
        }
    }

private fun CoroutineScope.readBoundedUtf8(
    input: InputStream,
    maxBytes: Int,
): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalRead = 0
    while (true) {
        ensureActive()
        val read = input.read(buffer)
        if (read == -1) break
        if (read > maxBytes - totalRead) {
            throw ImportFileTooLargeException(maxBytes)
        }
        out.write(buffer, 0, read)
        totalRead += read
    }
    return out.toString(Charsets.UTF_8.name())
}

internal suspend fun writeTomlToStream(
    content: String,
    nullStreamErrorMessage: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    openOutputStream: () -> OutputStream?,
): Result<Unit> =
    writeBytesToStream(
        bytes = content.toByteArray(Charsets.UTF_8),
        nullStreamErrorMessage = nullStreamErrorMessage,
        dispatcher = dispatcher,
        openOutputStream = openOutputStream,
    )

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
                    readBoundedUtf8(input, maxBytes)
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
    val resources = LocalResources.current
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
            trimmed.isEmpty() -> resources.getString(R.string.editor_err_empty_name)
            trimmed in existingNetworkNames -> resources.getString(R.string.toml_duplicate_name_exists, trimmed)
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
