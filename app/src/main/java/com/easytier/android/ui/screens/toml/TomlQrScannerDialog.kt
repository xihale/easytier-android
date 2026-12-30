package com.easytier.android.ui.screens.toml

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easytier.android.R
import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.toml.TomlQrCodec
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.GlobalSecureWindowEffect
import com.easytier.android.util.runIgnoringExceptions
import com.easytier.android.util.withGlobalSecurePolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val LIVE_DECODE_MIN_INTERVAL_MS = 120L
private const val THOROUGH_DECODE_EVERY_N_FRAMES = 4
internal const val INVALID_ERROR_CLEAR_MIN_EMPTY_FRAMES = 4
internal const val INVALID_ERROR_CLEAR_DEBOUNCE_MS = 600L

internal sealed interface LiveQrFrameAction {
    data object None : LiveQrFrameAction

    data class EmitPayload(
        val raw: String,
    ) : LiveQrFrameAction

    data object ClearError : LiveQrFrameAction
}

internal class LiveQrScanTracker(
    private val minEmptyFrames: Int = INVALID_ERROR_CLEAR_MIN_EMPTY_FRAMES,
    private val clearDebounceMs: Long = INVALID_ERROR_CLEAR_DEBOUNCE_MS,
) {
    private var lastInvalidRaw: String? = null
    private var consecutiveEmptyFrames: Int = 0
    private var firstEmptyFrameMs: Long = 0L

    fun onFrame(
        raw: String?,
        nowMs: Long,
    ): LiveQrFrameAction {
        if (raw != null) {
            consecutiveEmptyFrames = 0
            firstEmptyFrameMs = 0L
            if (raw != lastInvalidRaw) {
                lastInvalidRaw = raw
                return LiveQrFrameAction.EmitPayload(raw)
            }
            return LiveQrFrameAction.None
        }

        if (lastInvalidRaw == null) {
            consecutiveEmptyFrames = 0
            firstEmptyFrameMs = 0L
            return LiveQrFrameAction.None
        }

        if (consecutiveEmptyFrames == 0) {
            firstEmptyFrameMs = nowMs
        }
        consecutiveEmptyFrames++
        if (consecutiveEmptyFrames >= minEmptyFrames && nowMs - firstEmptyFrameMs >= clearDebounceMs) {
            lastInvalidRaw = null
            consecutiveEmptyFrames = 0
            firstEmptyFrameMs = 0L
            return LiveQrFrameAction.ClearError
        }
        return LiveQrFrameAction.None
    }
}

private fun isCameraPermanentlyDenied(activity: Activity?): Boolean {
    if (activity == null) return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
}

private fun openAppSettings(context: Context) {
    val intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    runIgnoringExceptions { context.startActivity(intent) }
}

internal sealed interface QrDecodeOutcome {
    data class Success(
        val decodedToml: String,
    ) : QrDecodeOutcome

    data object PayloadTooLarge : QrDecodeOutcome

    data object InvalidPayload : QrDecodeOutcome
}

private suspend fun decodeValidatedQrPayload(
    raw: String,
    maxBytes: Int,
    dispatcher: CoroutineDispatcher,
    decodePayload: (String, Int) -> Result<String>,
    parseToml: (String) -> Result<*>,
): QrDecodeOutcome =
    withContext(dispatcher) {
        decodePayload(raw, maxBytes).fold(
            onSuccess = { decodedToml ->
                if (parseToml(decodedToml).isSuccess) {
                    QrDecodeOutcome.Success(decodedToml)
                } else {
                    QrDecodeOutcome.InvalidPayload
                }
            },
            onFailure = { err ->
                when (err) {
                    is TomlQrCodec.PayloadTooLargeException -> QrDecodeOutcome.PayloadTooLarge
                    else -> QrDecodeOutcome.InvalidPayload
                }
            },
        )
    }

internal suspend fun decodeGalleryQrPayload(
    raw: String,
    maxBytes: Int = MAX_IMPORT_TOML_BYTES,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    decodePayload: (String, Int) -> Result<String> = { payload, limit ->
        TomlQrCodec.decode(payload, maxBytes = limit)
    },
    parseToml: (String) -> Result<*> = TomlImporter::parse,
): QrDecodeOutcome =
    decodeValidatedQrPayload(
        raw = raw,
        maxBytes = maxBytes,
        dispatcher = dispatcher,
        decodePayload = decodePayload,
        parseToml = parseToml,
    )

internal suspend fun decodeLiveQrPayload(
    raw: String,
    maxBytes: Int = MAX_IMPORT_TOML_BYTES,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    decodePayload: (String, Int) -> Result<String> = { payload, limit ->
        TomlQrCodec.decode(payload, maxBytes = limit)
    },
    parseToml: (String) -> Result<*> = TomlImporter::parse,
): QrDecodeOutcome =
    decodeValidatedQrPayload(
        raw = raw,
        maxBytes = maxBytes,
        dispatcher = dispatcher,
        decodePayload = decodePayload,
        parseToml = parseToml,
    )

/**
 * 全屏二维码扫描器弹窗。
 *
 * - 仅在打开本界面时按需请求 CAMERA 权限；
 * - 实时相机识别到首个合法 EasyTier TOML 二维码后立即停止扫描并回传；
 * - 无论相机权限是否授予，均可直接通过系统照片选择器导入已保存的二维码截图。
 */
@Composable
internal fun TomlQrScannerDialog(
    onDismiss: () -> Unit,
    onDecodedToml: (String) -> Unit,
    hostLifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
    decodeQrFromUri: suspend (Context, Uri) -> Result<String?> = { ctx, uri ->
        TomlQrImageHelper.decodeQrFromUri(ctx, uri)
    },
    cameraPreview: @Composable (
        hasCompleted: AtomicBoolean,
        onCameraError: () -> Unit,
        onLiveQrPayload: (String) -> Unit,
        onClearInlineError: () -> Unit,
    ) -> Unit = { hasCompleted, onCameraError, onLiveQrPayload, onClearInlineError ->
        CameraQrPreview(
            hasCompleted = hasCompleted,
            onCameraError = onCameraError,
            onLiveQrPayload = onLiveQrPayload,
            onClearInlineError = onClearInlineError,
        )
    },
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val coroutineScope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var cameraBindAttempt by remember { mutableIntStateOf(0) }
    var inlineError by remember { mutableStateOf<String?>(null) }
    var isDecodingImage by remember { mutableStateOf(false) }
    var liveDecodeJob by remember { mutableStateOf<Job?>(null) }
    val hasCompleted = remember { AtomicBoolean(false) }

    val invalidPayloadMsg = stringResource(R.string.toml_qr_invalid_payload)
    val payloadTooLargeMsg = stringResource(R.string.toml_qr_payload_too_large)
    val imageNotFoundMsg = stringResource(R.string.toml_qr_image_not_found)
    val imageReadFailedMsg = stringResource(R.string.toml_qr_image_read_failed)
    val cameraUnavailableMsg = stringResource(R.string.toml_qr_camera_unavailable)

    DisposableEffect(hostLifecycleOwner, context, activity) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val wasGranted = hasCameraPermission
                    val granted =
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
                    hasCameraPermission = granted
                    if (granted) {
                        permanentlyDenied = false
                        if (!wasGranted) {
                            cameraError = null
                        }
                    } else if (permissionRequested) {
                        permanentlyDenied = isCameraPermanentlyDenied(activity)
                    }
                }
            }
        hostLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            hostLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            hasCameraPermission = granted
            permissionRequested = true
            if (granted) {
                permanentlyDenied = false
                cameraError = null
            } else {
                permanentlyDenied = isCameraPermanentlyDenied(activity)
            }
        }

    val pickImageLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
            if (uri == null || isDecodingImage || hasCompleted.get()) return@rememberLauncherForActivityResult
            inlineError = null
            isDecodingImage = true
            coroutineScope.launch {
                try {
                    val rawResult = decodeQrFromUri(context, uri)
                    if (!isActive || hasCompleted.get()) return@launch
                    rawResult.fold(
                        onSuccess = { raw ->
                            if (raw.isNullOrBlank()) {
                                if (!hasCompleted.get()) {
                                    inlineError = imageNotFoundMsg
                                }
                                return@fold
                            }
                            val outcome =
                                decodeGalleryQrPayload(
                                    raw = raw,
                                    maxBytes = MAX_IMPORT_TOML_BYTES,
                                )
                            if (!isActive || hasCompleted.get()) return@fold
                            when (outcome) {
                                is QrDecodeOutcome.Success -> {
                                    if (hasCompleted.compareAndSet(false, true)) {
                                        liveDecodeJob?.cancel()
                                        onDecodedToml(outcome.decodedToml)
                                    }
                                }

                                QrDecodeOutcome.PayloadTooLarge -> {
                                    inlineError = payloadTooLargeMsg
                                }

                                QrDecodeOutcome.InvalidPayload -> {
                                    inlineError = invalidPayloadMsg
                                }
                            }
                        },
                        onFailure = {
                            if (!hasCompleted.get()) {
                                inlineError = imageReadFailedMsg
                            }
                        },
                    )
                } finally {
                    isDecodingImage = false
                }
            }
        }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !permissionRequested) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val filePickerUnavailableHint = stringResource(R.string.import_file_picker_unavailable_hint)

    fun launchGalleryPicker() {
        if (isDecodingImage || hasCompleted.get()) return
        runCatching {
            pickImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }.onFailure {
            inlineError = filePickerUnavailableHint
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ).withGlobalSecurePolicy(),
    ) {
        GlobalSecureWindowEffect()
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black),
        ) {
            if (hasCameraPermission && cameraError == null) {
                key(cameraBindAttempt) {
                    cameraPreview(
                        hasCompleted,
                        { cameraError = cameraUnavailableMsg },
                        { raw ->
                            if (!hasCompleted.get()) {
                                liveDecodeJob?.cancel()
                                liveDecodeJob =
                                    coroutineScope.launch {
                                        val outcome =
                                            decodeLiveQrPayload(
                                                raw = raw,
                                                maxBytes = MAX_IMPORT_TOML_BYTES,
                                            )
                                        if (!isActive || hasCompleted.get()) return@launch
                                        when (outcome) {
                                            is QrDecodeOutcome.Success -> {
                                                if (hasCompleted.compareAndSet(false, true)) {
                                                    onDecodedToml(outcome.decodedToml)
                                                }
                                            }

                                            QrDecodeOutcome.PayloadTooLarge -> {
                                                inlineError = payloadTooLargeMsg
                                            }

                                            QrDecodeOutcome.InvalidPayload -> {
                                                inlineError = invalidPayloadMsg
                                            }
                                        }
                                    }
                            }
                        },
                        { inlineError = null },
                    )
                }

                // 取景框
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.size(256.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Transparent,
                        border = BorderStroke(2.dp, Color.White.copy(alpha = 0.9f)),
                    ) {}
                }
            } else {
                // 相机权限被拒绝或设备无可用相机时的回退视图
                val isCameraUnavailable = hasCameraPermission && cameraError != null
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = 28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = AppIcons.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text =
                            stringResource(
                                if (isCameraUnavailable) {
                                    R.string.toml_qr_camera_unavailable_title
                                } else {
                                    R.string.toml_qr_camera_permission_title
                                },
                            ),
                        style =
                            MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text =
                            if (isCameraUnavailable) {
                                cameraError.orEmpty()
                            } else {
                                stringResource(R.string.toml_qr_camera_permission_desc)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(
                        onClick = ::launchGalleryPicker,
                        enabled = !isDecodingImage,
                        shape = RoundedCornerShape(12.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                    ) {
                        Icon(
                            imageVector = AppIcons.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = stringResource(R.string.toml_qr_pick_image))
                    }
                    if (!hasCameraPermission) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                if (permanentlyDenied) {
                                    openAppSettings(context)
                                } else {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (permanentlyDenied) {
                                            R.string.toml_qr_open_settings
                                        } else {
                                            R.string.toml_qr_grant_camera
                                        },
                                    ),
                            )
                        }
                    } else if (isCameraUnavailable) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                cameraError = null
                                cameraBindAttempt++
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                        ) {
                            Text(text = stringResource(R.string.toml_qr_camera_retry))
                        }
                    }
                }
            }

            // 顶部导航栏
            val darkOverlay = hasCameraPermission && cameraError == null
            val topFg = if (darkOverlay) Color.White else MaterialTheme.colorScheme.onSurface
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(if (darkOverlay) Color.Black.copy(alpha = 0.45f) else Color.Transparent)
                        .statusBarsPadding()
                        .height(56.dp)
                        .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.common_back),
                        tint = topFg,
                    )
                }
                Text(
                    text = stringResource(R.string.toml_qr_scanner_title),
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    color = topFg,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            // 底部提示、错误信息与相册导入入口
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (isDecodingImage) {
                    CircularProgressIndicator(
                        color = if (darkOverlay) Color.White else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.5.dp,
                    )
                    Spacer(Modifier.height(12.dp))
                }

                inlineError?.let { errText ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xE6B91C1C))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                if (darkOverlay) {
                    Text(
                        text = stringResource(R.string.toml_qr_scanner_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.88f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = ::launchGalleryPicker,
                        enabled = !isDecodingImage,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.18f),
                                contentColor = Color.White,
                                disabledContainerColor = Color.White.copy(alpha = 0.08f),
                                disabledContentColor = Color.White.copy(alpha = 0.45f),
                            ),
                    ) {
                        Icon(
                            imageVector = AppIcons.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = stringResource(R.string.toml_qr_pick_image))
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraQrPreview(
    hasCompleted: AtomicBoolean,
    onCameraError: () -> Unit,
    onLiveQrPayload: (String) -> Unit,
    onClearInlineError: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView =
        remember {
            PreviewView(context).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
        }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    DisposableEffect(lifecycleOwner) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null
        val listener =
            Runnable {
                try {
                    val provider = cameraProviderFuture.get()
                    boundProvider = provider

                    val preview =
                        Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                    val imageAnalysis =
                        ImageAnalysis
                            .Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()

                    val decoderState = TomlQrImageHelper.YuvQrDecoderState()
                    val scanTracker = LiveQrScanTracker()
                    var lastAnalyzeElapsedMs = 0L
                    var analyzedFrameCount = 0

                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            if (hasCompleted.get()) return@setAnalyzer
                            val nowMs = SystemClock.elapsedRealtime()
                            if (analyzedFrameCount > 0 && nowMs - lastAnalyzeElapsedMs < LIVE_DECODE_MIN_INTERVAL_MS) {
                                return@setAnalyzer
                            }
                            lastAnalyzeElapsedMs = nowMs
                            analyzedFrameCount++
                            val useThoroughFallback = analyzedFrameCount % THOROUGH_DECODE_EVERY_N_FRAMES == 0
                            val raw =
                                TomlQrImageHelper.decodeQrFromImageProxy(
                                    imageProxy = imageProxy,
                                    decoderState = decoderState,
                                    tryHarder = useThoroughFallback,
                                    tryGlobalHistogram = useThoroughFallback,
                                )
                            when (val action = scanTracker.onFrame(raw, nowMs)) {
                                LiveQrFrameAction.None -> {}

                                is LiveQrFrameAction.EmitPayload -> {
                                    mainExecutor.execute {
                                        if (!hasCompleted.get()) {
                                            onLiveQrPayload(action.raw)
                                        }
                                    }
                                }

                                LiveQrFrameAction.ClearError -> {
                                    mainExecutor.execute {
                                        if (!hasCompleted.get()) {
                                            onClearInlineError()
                                        }
                                    }
                                }
                            }
                        } finally {
                            imageProxy.close()
                        }
                    }

                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageAnalysis,
                    )
                } catch (_: Exception) {
                    onCameraError()
                }
            }

        cameraProviderFuture.addListener(listener, mainExecutor)

        onDispose {
            boundProvider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize(),
    )
}
