package com.easytier.android.ui.screens.toml

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easytier.android.R
import com.easytier.android.core.toml.TomlQrCodec
import com.easytier.android.ui.icons.AppIcons
import com.easytier.android.util.SecureWindowEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

internal sealed interface QrExportUiState {
    data object Empty : QrExportUiState

    data class TooLarge(
        val plainBytes: Int,
        val compressedBytes: Int,
    ) : QrExportUiState

    data class Success(
        val compressed: Boolean,
        val bitmapResult: Result<Bitmap>,
    ) : QrExportUiState
}

internal suspend fun buildQrExportUiState(
    toml: String,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    encode: (String) -> TomlQrCodec.EncodeResult = TomlQrCodec::encode,
    renderBitmap: (String) -> Result<Bitmap> = TomlQrImageHelper::renderQrBitmap,
): QrExportUiState {
    val createdBitmap = AtomicReference<Bitmap?>(null)
    var delivered = false
    try {
        val state =
            withContext(dispatcher) {
                when (val encodeResult = encode(toml)) {
                    TomlQrCodec.EncodeResult.Empty -> {
                        QrExportUiState.Empty
                    }

                    is TomlQrCodec.EncodeResult.TooLarge -> {
                        QrExportUiState.TooLarge(
                            plainBytes = encodeResult.plainBytes,
                            compressedBytes = encodeResult.compressedBytes,
                        )
                    }

                    is TomlQrCodec.EncodeResult.Success -> {
                        val bitmapResult = renderBitmap(encodeResult.payload)
                        bitmapResult.getOrNull()?.let { bmp ->
                            createdBitmap.set(bmp)
                        }
                        QrExportUiState.Success(
                            compressed = encodeResult.compressed,
                            bitmapResult = bitmapResult,
                        )
                    }
                }
            }
        delivered = true
        return state
    } finally {
        if (!delivered) {
            createdBitmap.getAndSet(null)?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }
}

internal suspend fun prepareQrPngShareIntent(
    context: Context,
    bitmap: Bitmap,
    fileName: String,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    uriProvider: (Context, String, File) -> Uri = FileProvider::getUriForFile,
): Result<Intent> =
    withContext(dispatcher) {
        try {
            val file =
                TomlQrImageHelper
                    .writeQrPngToCacheFile(
                        context = context,
                        bitmap = bitmap,
                        fileName = fileName,
                        dispatcher = dispatcher,
                    ).getOrThrow()
            val uri = uriProvider(context, "${context.packageName}.fileprovider", file)
            val send =
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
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

/**
 * 单网络配置二维码导出底部弹窗。
 *
 * - 始终使用纯白背景渲染高对比度黑白二维码（深色主题下同样易扫）；
 * - 支持直接通过系统分享发送 PNG 图片或通过 SAF 保存 PNG 到本地；
 * - 配置超出二维码容量上限时展示清晰提示，引导用户改用 .toml 文件导出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TomlQrExportSheet(
    networkName: String,
    toml: String,
    suggestedPngFileName: String,
    palette: TomlPalette,
    onDismiss: () -> Unit,
    onSaveToml: () -> Unit = {},
    onShareToml: () -> Unit = {},
    hostLifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val exportState by produceState<QrExportUiState?>(
        initialValue = null,
        key1 = toml,
    ) {
        value = null
        val computed = buildQrExportUiState(toml)
        if (!isActive) {
            (computed as? QrExportUiState.Success)?.bitmapResult?.getOrNull()?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            return@produceState
        }
        value = computed
    }

    val currentBitmap = (exportState as? QrExportUiState.Success)?.bitmapResult?.getOrNull()
    DisposableEffect(currentBitmap) {
        onDispose {
            currentBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    val savePngLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/png"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val bitmap = currentBitmap ?: return@rememberLauncherForActivityResult
            val writeFailedMsg = context.getString(R.string.toml_write_failed)
            coroutineScope.launch {
                TomlQrImageHelper
                    .writeQrPngToStream(
                        bitmap = bitmap,
                        nullStreamErrorMessage = writeFailedMsg,
                    ) {
                        context.contentResolver.openOutputStream(uri)
                    }.fold(
                        onSuccess = {
                            toast(context.getString(R.string.toml_qr_saved, suggestedPngFileName))
                        },
                        onFailure = { e ->
                            toast(context.getString(R.string.toml_qr_save_failed, e.message ?: ""))
                        },
                    )
            }
        }

    fun sharePng() {
        val bitmap = currentBitmap ?: return
        coroutineScope.launch {
            prepareQrPngShareIntent(
                context = context,
                bitmap = bitmap,
                fileName = suggestedPngFileName,
            ).fold(
                onSuccess = { send ->
                    try {
                        context.startActivity(
                            Intent.createChooser(send, context.getString(R.string.toml_qr_share_chooser)),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast(context.getString(R.string.toml_qr_share_failed, e.message ?: ""))
                    }
                },
                onFailure = { e ->
                    toast(context.getString(R.string.toml_qr_share_failed, e.message ?: ""))
                },
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 0.dp,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        },
    ) {
        SecureWindowEffect(enabled = true, lifecycleOwner = hostLifecycleOwner)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp)
                    .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.toml_qr_export_title),
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = networkName.ifBlank { "default" },
                style =
                    MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))

            when (val state = exportState) {
                null -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(200.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                }

                is QrExportUiState.TooLarge -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(palette.errorBg)
                                .padding(horizontal = 16.dp, vertical = 18.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.toml_qr_export_too_large_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.errorFg,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.toml_qr_export_too_large_desc),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = palette.errorFg,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = onShareToml,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = palette.secondaryButtonBg,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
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
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.toml_qr_share_toml),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Button(
                            onClick = onSaveToml,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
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
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.toml_qr_save_toml),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                    ) {
                        Text(text = stringResource(R.string.common_back))
                    }
                }

                QrExportUiState.Empty -> {
                    Text(
                        text = stringResource(R.string.toml_qr_export_render_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.errorFg,
                    )
                }

                is QrExportUiState.Success -> {
                    // 高对比度纯白二维码卡片（深色模式下也保持纯白静区）
                    Surface(
                        modifier =
                            Modifier
                                .widthIn(max = 240.dp)
                                .fillMaxWidth()
                                .aspectRatio(1f),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White,
                        tonalElevation = 0.dp,
                        shadowElevation = 2.dp,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .padding(14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (currentBitmap != null) {
                                Image(
                                    bitmap = currentBitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.toml_qr_export_title),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.toml_qr_export_render_failed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.errorFg,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.toml_qr_export_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    if (state.compressed) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.toml_qr_export_compressed_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    Spacer(Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = ::sharePng,
                            enabled = currentBitmap != null,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = palette.secondaryButtonBg,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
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
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.toml_qr_share_image),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Button(
                            onClick = { savePngLauncher.launch(suggestedPngFileName) },
                            enabled = currentBitmap != null,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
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
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.toml_qr_save_image),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
