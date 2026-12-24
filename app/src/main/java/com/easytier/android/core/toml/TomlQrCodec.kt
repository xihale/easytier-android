package com.easytier.android.core.toml

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.ReaderException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.EnumMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * EasyTier TOML 二维码载荷编解码器。
 *
 * - 短配置直接以纯 UTF-8 TOML 文本编码，便于与第三方扫码工具互通；
 * - 超过 [PLAIN_QR_MAX_BYTES] 字节的单网络配置自动采用版本化压缩格式（`ETQR1:` + gzip + Base64）；
 * - 解码端同时兼容纯文本 TOML 与 `ETQR1:` 压缩格式，并在解压时严格执行 [maxBytes] 上限以防 zip-bomb。
 */
object TomlQrCodec {
    /** 版本化压缩载荷前缀：EasyTier QR v1 (gzip + standard Base64)。 */
    const val COMPRESSED_PREFIX = "ETQR1:"

    /** 保留给版本化压缩前缀族的通用正则，避免未来版本被误当作纯文本 TOML。 */
    private val VERSIONED_PREFIX_REGEX = Regex("^ETQR\\d+:")

    /** 纯文本直出阈值（字节）：兼顾移动端扫码密度与通用兼容性。 */
    const val PLAIN_QR_MAX_BYTES = 1800

    /** 单个 QR 码（Version 40, EC-L 上限 2953 字节）的安全载荷上限。 */
    const val MAX_QR_PAYLOAD_BYTES = 2900

    /** 默认最大解压/导入字节数（与 TomlIoScreen.MAX_IMPORT_TOML_BYTES 保持一致，1 MiB）。 */
    const val DEFAULT_MAX_DECODED_BYTES = 1024 * 1024

    private val STANDARD_DECODE_HINTS: Map<DecodeHintType, Any> =
        Collections.unmodifiableMap(
            EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
                put(DecodeHintType.CHARACTER_SET, Charsets.UTF_8.name())
            },
        )

    private val TRY_HARDER_DECODE_HINTS: Map<DecodeHintType, Any> =
        Collections.unmodifiableMap(
            EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
                put(DecodeHintType.CHARACTER_SET, Charsets.UTF_8.name())
                put(DecodeHintType.TRY_HARDER, true)
            },
        )

    sealed interface EncodeResult {
        data object Empty : EncodeResult

        data class Success(
            val payload: String,
            val compressed: Boolean,
        ) : EncodeResult

        data class TooLarge(
            val plainBytes: Int,
            val compressedBytes: Int,
        ) : EncodeResult
    }

    class PayloadTooLargeException(
        val maxBytes: Int,
    ) : IllegalArgumentException("QR payload exceeds maximum size of $maxBytes bytes")

    class InvalidPayloadException(
        message: String,
        cause: Throwable? = null,
    ) : IllegalArgumentException(message, cause)

    @OptIn(ExperimentalEncodingApi::class)
    fun encode(toml: String): EncodeResult {
        if (toml.isBlank()) return EncodeResult.Empty
        val utf8 = toml.toByteArray(Charsets.UTF_8)
        if (utf8.size <= PLAIN_QR_MAX_BYTES) {
            return EncodeResult.Success(payload = toml, compressed = false)
        }

        val gzipped = gzip(utf8)
        val compressedPayload = COMPRESSED_PREFIX + Base64.encode(gzipped)
        val compressedSize = compressedPayload.toByteArray(Charsets.UTF_8).size

        // 若压缩后体积未缩小且原文仍在 QR 容量内，优先返回纯文本以保持互通性
        if (compressedSize >= utf8.size && utf8.size <= MAX_QR_PAYLOAD_BYTES) {
            return EncodeResult.Success(payload = toml, compressed = false)
        }
        if (compressedSize <= MAX_QR_PAYLOAD_BYTES) {
            return EncodeResult.Success(payload = compressedPayload, compressed = true)
        }
        return EncodeResult.TooLarge(plainBytes = utf8.size, compressedBytes = compressedSize)
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun decode(
        rawPayload: String,
        maxBytes: Int = DEFAULT_MAX_DECODED_BYTES,
    ): Result<String> =
        runCatching {
            require(maxBytes > 0) { "maxBytes must be positive" }
            val trimmed = rawPayload.trim()
            if (trimmed.isEmpty()) {
                throw InvalidPayloadException("QR payload is empty")
            }

            if (trimmed.startsWith(COMPRESSED_PREFIX)) {
                val encodedBody = trimmed.removePrefix(COMPRESSED_PREFIX).trim()
                if (encodedBody.isEmpty()) {
                    throw InvalidPayloadException("Compressed QR payload is empty")
                }
                val compressedBytes =
                    try {
                        Base64.decode(encodedBody)
                    } catch (e: IllegalArgumentException) {
                        throw InvalidPayloadException("Invalid Base64 in compressed QR payload", e)
                    }
                val inflated = gunzipWithLimit(compressedBytes, maxBytes)
                val decoded = inflated.toString(Charsets.UTF_8)
                if (decoded.isBlank()) {
                    throw InvalidPayloadException("Decompressed QR payload is empty")
                }
                decoded
            } else if (VERSIONED_PREFIX_REGEX.containsMatchIn(trimmed)) {
                throw InvalidPayloadException("Unsupported EasyTier QR payload version")
            } else {
                val plainSize = rawPayload.toByteArray(Charsets.UTF_8).size
                if (plainSize > maxBytes) {
                    throw PayloadTooLargeException(maxBytes)
                }
                rawPayload
            }
        }

    /** 使用 ZXing 将载荷编码为 QR 矩阵；短载荷用 EC-M 提升容错，长载荷用 EC-L 提升容量。 */
    fun encodeQrMatrix(
        payload: String,
        sizePx: Int = 768,
    ): BitMatrix {
        val byteLen = payload.toByteArray(Charsets.UTF_8).size
        val ecLevel = if (byteLen <= 1200) ErrorCorrectionLevel.M else ErrorCorrectionLevel.L
        val hints =
            EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.CHARACTER_SET, Charsets.UTF_8.name())
                put(EncodeHintType.ERROR_CORRECTION, ecLevel)
                put(EncodeHintType.MARGIN, 2)
            }
        return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    }

    /**
     * 从任意 ZXing [LuminanceSource] 解码单个 QR 码。
     *
     * 默认执行完整双通道（Hybrid + GlobalHistogram）与 `TRY_HARDER` 策略；
     * 实时相机扫描可关闭 [tryHarder] 与 [tryGlobalHistogram] 并复用 [reader] 以降低单帧开销。
     */
    fun decodeQrFromLuminance(
        source: LuminanceSource,
        tryInverted: Boolean = false,
        tryHarder: Boolean = true,
        tryGlobalHistogram: Boolean = true,
        reader: QRCodeReader = QRCodeReader(),
    ): String? {
        val hints = if (tryHarder) TRY_HARDER_DECODE_HINTS else STANDARD_DECODE_HINTS
        decodeSingle(reader, BinaryBitmap(HybridBinarizer(source)), hints)?.let { return it }
        if (tryGlobalHistogram) {
            decodeSingle(reader, BinaryBitmap(GlobalHistogramBinarizer(source)), hints)?.let { return it }
        }
        if (tryInverted) {
            val inverted = source.invert()
            decodeSingle(reader, BinaryBitmap(HybridBinarizer(inverted)), hints)?.let { return it }
            if (tryGlobalHistogram) {
                decodeSingle(reader, BinaryBitmap(GlobalHistogramBinarizer(inverted)), hints)?.let { return it }
            }
        }
        return null
    }

    private fun decodeSingle(
        reader: QRCodeReader,
        bitmap: BinaryBitmap,
        hints: Map<DecodeHintType, Any>,
    ): String? =
        try {
            val result = reader.decode(bitmap, hints)
            result.text?.takeIf { it.isNotEmpty() }
        } catch (_: NotFoundException) {
            null
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            gz.write(input)
        }
        return out.toByteArray()
    }

    private fun gunzipWithLimit(
        compressed: ByteArray,
        maxBytes: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var totalRead = 0
        try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
                while (true) {
                    val read = gz.read(buffer)
                    if (read == -1) break
                    if (read > maxBytes - totalRead) {
                        throw PayloadTooLargeException(maxBytes)
                    }
                    out.write(buffer, 0, read)
                    totalRead += read
                }
            }
        } catch (e: PayloadTooLargeException) {
            throw e
        } catch (e: Exception) {
            throw InvalidPayloadException("Invalid gzip stream in compressed QR payload", e)
        }
        return out.toByteArray()
    }
}
