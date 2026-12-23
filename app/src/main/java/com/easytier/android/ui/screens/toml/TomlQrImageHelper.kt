package com.easytier.android.ui.screens.toml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.camera.core.ImageProxy
import com.easytier.android.core.toml.TomlQrCodec
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * 二维码位图渲染、相册图片解码、CameraX YUV 帧解码与 PNG 导出工具。
 */
internal object TomlQrImageHelper {
    private const val MAX_DECODE_IMAGE_SIDE = 1600
    private const val QR_EXPORT_CACHE_DIR = "qr_exports"

    /** 将二维码载荷渲染为高对比度纯黑白位图。 */
    fun renderQrBitmap(
        payload: String,
        sizePx: Int = 768,
    ): Result<Bitmap> =
        runCatching {
            val matrix = TomlQrCodec.encodeQrMatrix(payload, sizePx)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        }

    /** 从 Bitmap 中识别单个二维码文本；未识别到时返回 null。 */
    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        return TomlQrCodec.decodeQrFromLuminance(source, tryInverted = true)
    }

    /**
     * 在后台线程从系统相册/文件 Uri 解码二维码。
     * 先读尺寸并按需下采样，避免高像素截图/照片 OOM；解码后立即回收位图。
     */
    suspend fun decodeQrFromUri(
        context: Context,
        uri: Uri,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<String?> =
        withContext(dispatcher) {
            try {
                val boundsOptions =
                    BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, boundsOptions)
                } ?: return@withContext Result.failure(IllegalStateException("Cannot open image stream"))

                val rawWidth = boundsOptions.outWidth
                val rawHeight = boundsOptions.outHeight
                if (rawWidth <= 0 || rawHeight <= 0) {
                    return@withContext Result.failure(IllegalArgumentException("Invalid image dimensions"))
                }

                var sampleSize = 1
                while (maxOf(rawWidth / sampleSize, rawHeight / sampleSize) > MAX_DECODE_IMAGE_SIDE) {
                    sampleSize *= 2
                }

                val decodeOptions =
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                val bitmap =
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        BitmapFactory.decodeStream(input, null, decodeOptions)
                    } ?: return@withContext Result.failure(IllegalStateException("Cannot decode image"))

                try {
                    Result.success(decodeQrFromBitmap(bitmap))
                } finally {
                    bitmap.recycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /**
     * 从 CameraX `ImageAnalysis` 提供的 YUV_420_888 帧提取 Y 亮度平面并解码二维码。
     * 按行拷贝去除 rowStride 末尾填充，兼容不同厂商相机最后一行的缓冲区长度差异。
     */
    fun decodeQrFromImageProxy(imageProxy: ImageProxy): String? {
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val width = imageProxy.width
        val height = imageProxy.height
        if (width <= 0 || height <= 0) return null

        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val yBytes = ByteArray(width * height)

        if (pixelStride == 1 && rowStride == width) {
            buffer.rewind()
            buffer.get(yBytes, 0, yBytes.size.coerceAtMost(buffer.remaining()))
        } else {
            val rowBuffer = ByteArray(rowStride)
            buffer.rewind()
            for (row in 0 until height) {
                val remaining = buffer.remaining()
                if (remaining <= 0) break
                val toRead =
                    if (row == height - 1) {
                        minOf(rowStride, remaining)
                    } else {
                        minOf(rowStride, remaining)
                    }
                buffer.get(rowBuffer, 0, toRead)
                val destOffset = row * width
                if (pixelStride == 1) {
                    val copyLen = minOf(width, toRead)
                    System.arraycopy(rowBuffer, 0, yBytes, destOffset, copyLen)
                } else {
                    var col = 0
                    var srcIdx = 0
                    while (col < width && srcIdx < toRead) {
                        yBytes[destOffset + col] = rowBuffer[srcIdx]
                        col++
                        srcIdx += pixelStride
                    }
                }
            }
        }

        val source =
            PlanarYUVLuminanceSource(
                yBytes,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )
        return TomlQrCodec.decodeQrFromLuminance(source, tryInverted = false)
    }

    /** 将二维码位图异步写入用户通过 SAF 选择的 PNG 输出流。 */
    suspend fun writeQrPngToStream(
        bitmap: Bitmap,
        nullStreamErrorMessage: String,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        openOutputStream: () -> OutputStream?,
    ): Result<Unit> =
        withContext(dispatcher) {
            try {
                openOutputStream()?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IllegalStateException("PNG compression failed")
                    }
                } ?: throw IllegalStateException(nullStreamErrorMessage)
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** 将二维码 PNG 写入应用缓存目录，供 FileProvider 分享使用。 */
    suspend fun writeQrPngToCacheFile(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<File> =
        withContext(dispatcher) {
            try {
                val dir = File(context.cacheDir, QR_EXPORT_CACHE_DIR).apply { mkdirs() }
                val safeName =
                    fileName
                        .substringAfterLast('/')
                        .substringAfterLast('\\')
                        .ifBlank { "easytier-qr.png" }
                val file = File(dir, safeName)
                FileOutputStream(file).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IllegalStateException("PNG compression failed")
                    }
                }
                Result.success(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
