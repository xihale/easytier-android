package com.easytier.android.core.toml

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.ui.screens.toml.MAX_IMPORT_TOML_BYTES
import com.easytier.android.ui.screens.toml.TomlQrImageHelper
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class TomlQrCodecTest {
    @Test
    fun plainTomlRoundTripsWithoutInstanceId() {
        val original =
            NetworkConfig(
                instanceId = "11111111-2222-3333-4444-555555555555",
                networkName = "office-mesh",
                networkSecret = "s3cr3t-pass",
                hostname = "pixel-9",
                networkingMethod = NetworkingMethod.PublicServer,
                publicServerUrl = "tcp://public.easytier.cn:11010",
                dhcp = true,
            )
        val exportedToml = TomlGenerator.generate(original, includeInstanceId = false).trimEnd()
        assertFalse(exportedToml.contains("instance_id"))

        val encoded = TomlQrCodec.encode(exportedToml)
        assertTrue(encoded is TomlQrCodec.EncodeResult.Success)
        val success = encoded as TomlQrCodec.EncodeResult.Success
        assertFalse(success.compressed)
        assertEquals(exportedToml, success.payload)

        val decoded = TomlQrCodec.decode(success.payload, maxBytes = MAX_IMPORT_TOML_BYTES).getOrThrow()
        assertEquals(exportedToml, decoded)

        val imported = TomlImporter.parse(decoded).getOrThrow()
        assertNull(imported.instanceId)
        assertEquals("office-mesh", imported.networkName)
        assertEquals("s3cr3t-pass", imported.networkSecret)
        assertEquals("pixel-9", imported.hostname)
    }

    @Test
    fun largeTomlUsesCompressedFormatAndRoundTrips() {
        val manyPeers = (1..45).map { idx -> "tcp://node-$idx.mesh.example.internal:${11010 + idx}" }
        val original =
            NetworkConfig(
                instanceId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                networkName = "large-campus-mesh",
                networkSecret = "campus-secret-key",
                networkingMethod = NetworkingMethod.Manual,
                peerUrls = manyPeers,
                proxyCidrs = (1..20).map { "10.100.$it.0/24" },
            )
        val exportedToml = TomlGenerator.generate(original, includeInstanceId = false).trimEnd()
        assertTrue(
            "Expected exported TOML to exceed PLAIN_QR_MAX_BYTES (${TomlQrCodec.PLAIN_QR_MAX_BYTES}), was ${exportedToml.toByteArray().size}",
            exportedToml.toByteArray(Charsets.UTF_8).size > TomlQrCodec.PLAIN_QR_MAX_BYTES,
        )

        val encoded = TomlQrCodec.encode(exportedToml)
        assertTrue("Expected Success, got $encoded", encoded is TomlQrCodec.EncodeResult.Success)
        val success = encoded as TomlQrCodec.EncodeResult.Success
        assertTrue(success.compressed)
        assertTrue(success.payload.startsWith(TomlQrCodec.COMPRESSED_PREFIX))
        assertTrue(success.payload.length <= TomlQrCodec.MAX_QR_PAYLOAD_BYTES)

        val decoded = TomlQrCodec.decode(success.payload, maxBytes = MAX_IMPORT_TOML_BYTES).getOrThrow()
        assertEquals(exportedToml, decoded)

        val imported = TomlImporter.parse(decoded).getOrThrow()
        assertNull(imported.instanceId)
        assertEquals("large-campus-mesh", imported.networkName)
        assertEquals(45, imported.peerUrls.size)
        assertEquals(20, imported.proxyCidrs.size)
    }

    @Test
    fun zxingMatrixRoundTripsPlainAndCompressedPayloads() {
        val plainToml =
            TomlGenerator
                .generate(
                    NetworkConfig(
                        networkName = "中文网络-qr",
                        networkSecret = "pass-123",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                    includeInstanceId = false,
                ).trimEnd()
        val plainEncoded = TomlQrCodec.encode(plainToml) as TomlQrCodec.EncodeResult.Success
        assertFalse(plainEncoded.compressed)

        val scannedPlain = encodeAndScanMatrix(plainEncoded.payload)
        assertEquals(plainEncoded.payload, scannedPlain)
        assertEquals(plainToml, TomlQrCodec.decode(scannedPlain!!).getOrThrow())

        val largeToml =
            TomlGenerator
                .generate(
                    NetworkConfig(
                        networkName = "compressed-qr-net",
                        networkingMethod = NetworkingMethod.Manual,
                        peerUrls = (1..45).map { "tcp://peer-$it.example.org:11010" },
                    ),
                    includeInstanceId = false,
                ).trimEnd()
        val compressedEncoded = TomlQrCodec.encode(largeToml) as TomlQrCodec.EncodeResult.Success
        assertTrue(compressedEncoded.compressed)

        val scannedCompressed = encodeAndScanMatrix(compressedEncoded.payload)
        assertEquals(compressedEncoded.payload, scannedCompressed)
        assertEquals(largeToml, TomlQrCodec.decode(scannedCompressed!!).getOrThrow())
    }

    @Test
    fun incompressibleHugePayloadReturnsTooLarge() {
        // 4 KB random ASCII text cannot compress below MAX_QR_PAYLOAD_BYTES
        val rng = Random(42)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val randomBody =
            buildString(4096) {
                repeat(4096) { append(alphabet[rng.nextInt(alphabet.length)]) }
            }
        val result = TomlQrCodec.encode(randomBody)
        assertTrue("Expected TooLarge, got $result", result is TomlQrCodec.EncodeResult.TooLarge)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun decodeRejectsZipBombExceedingMaxBytes() {
        // 2 MiB of 'A' compresses to ~2 KB gzipped, fitting in a QR code but exceeding MAX_IMPORT_TOML_BYTES (1 MiB)
        val oversizedPlain = ByteArray(MAX_IMPORT_TOML_BYTES + 128 * 1024) { 'A'.code.toByte() }
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(oversizedPlain) }
        val zipBombPayload = TomlQrCodec.COMPRESSED_PREFIX + Base64.encode(gzOut.toByteArray())

        val result = TomlQrCodec.decode(zipBombPayload, maxBytes = MAX_IMPORT_TOML_BYTES)
        assertTrue(result.isFailure)
        assertTrue(
            "Expected PayloadTooLargeException, got ${result.exceptionOrNull()}",
            result.exceptionOrNull() is TomlQrCodec.PayloadTooLargeException,
        )

        // Also test custom smaller limit
        val smallToml = "a".repeat(256)
        val smallGzOut = ByteArrayOutputStream()
        GZIPOutputStream(smallGzOut).use { it.write(smallToml.toByteArray(Charsets.UTF_8)) }
        val smallCompressed = TomlQrCodec.COMPRESSED_PREFIX + Base64.encode(smallGzOut.toByteArray())
        val smallLimitResult = TomlQrCodec.decode(smallCompressed, maxBytes = 100)
        assertTrue(smallLimitResult.isFailure)
        assertTrue(smallLimitResult.exceptionOrNull() is TomlQrCodec.PayloadTooLargeException)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun decodeRejectsInvalidPayloads() {
        // Empty / blank
        assertTrue(TomlQrCodec.decode("").isFailure)
        assertTrue(TomlQrCodec.decode("   \n\t ").isFailure)

        // Empty compressed body
        assertTrue(TomlQrCodec.decode(TomlQrCodec.COMPRESSED_PREFIX).isFailure)

        // Malformed Base64
        val badBase64 = TomlQrCodec.decode("${TomlQrCodec.COMPRESSED_PREFIX}!!!not-base64!!!")
        assertTrue(badBase64.isFailure)
        assertTrue(badBase64.exceptionOrNull() is TomlQrCodec.InvalidPayloadException)

        // Valid Base64 but corrupt gzip bytes
        val corruptGzip =
            TomlQrCodec.decode(
                TomlQrCodec.COMPRESSED_PREFIX + Base64.encode("not-a-gzip-stream".toByteArray()),
            )
        assertTrue(corruptGzip.isFailure)
        assertTrue(corruptGzip.exceptionOrNull() is TomlQrCodec.InvalidPayloadException)

        // Unsupported future prefix version
        val futureVersion = TomlQrCodec.decode("ETQR2:AAAA")
        assertTrue(futureVersion.isFailure)
        assertTrue(futureVersion.exceptionOrNull() is TomlQrCodec.InvalidPayloadException)

        // Oversized plain payload
        val oversizedPlain = TomlQrCodec.decode("x".repeat(200), maxBytes = 100)
        assertTrue(oversizedPlain.isFailure)
        assertTrue(oversizedPlain.exceptionOrNull() is TomlQrCodec.PayloadTooLargeException)
    }

    @Test
    fun fastModeDecodesPlainAndCompressedMatrices() {
        val plainToml =
            TomlGenerator
                .generate(
                    NetworkConfig(
                        networkName = "fast-mode-net",
                        networkSecret = "fast-secret",
                        networkingMethod = NetworkingMethod.Standalone,
                    ),
                    includeInstanceId = false,
                ).trimEnd()
        val plainEncoded = TomlQrCodec.encode(plainToml) as TomlQrCodec.EncodeResult.Success
        assertFalse(plainEncoded.compressed)

        val largeToml =
            TomlGenerator
                .generate(
                    NetworkConfig(
                        networkName = "fast-compressed-net",
                        networkingMethod = NetworkingMethod.Manual,
                        peerUrls = (1..45).map { "tcp://fast-peer-$it.example.org:11010" },
                    ),
                    includeInstanceId = false,
                ).trimEnd()
        val compressedEncoded = TomlQrCodec.encode(largeToml) as TomlQrCodec.EncodeResult.Success
        assertTrue(compressedEncoded.compressed)

        val plainSource = buildRgbLuminanceSource(plainEncoded.payload, sizePx = 512)
        val compressedSource = buildRgbLuminanceSource(compressedEncoded.payload, sizePx = 512)

        assertEquals(
            plainEncoded.payload,
            TomlQrCodec.decodeQrFromLuminance(
                source = plainSource,
                tryInverted = false,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
        assertEquals(
            compressedEncoded.payload,
            TomlQrCodec.decodeQrFromLuminance(
                source = compressedSource,
                tryInverted = false,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
    }

    @Test
    fun fallbackModeDecodesLowContrastInput() {
        val payload = "network_name = \"low-contrast-mesh\""
        val matrix = TomlQrCodec.encodeQrMatrix(payload, sizePx = 384)
        val width = matrix.width
        val height = matrix.height
        val yBytes = ByteArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                // Low-contrast luminance (dark = 112, light = 136)
                yBytes[rowOffset + x] = (if (matrix.get(x, y)) 112 else 136).toByte()
            }
        }
        val source = PlanarYUVLuminanceSource(yBytes, width, height, 0, 0, width, height, false)

        val decoded =
            TomlQrCodec.decodeQrFromLuminance(
                source = source,
                tryInverted = false,
                tryHarder = true,
                tryGlobalHistogram = true,
            )
        assertEquals(payload, decoded)
    }

    @Test
    fun reusedQrCodeReaderPreservesResultsAcrossMissesAndHits() {
        val reader = QRCodeReader()
        val plainPayload = "network_name = \"reader-reuse-plain\""
        val secondPayload = "network_name = \"reader-reuse-second\""
        val plainSource = buildRgbLuminanceSource(plainPayload, sizePx = 384)
        val secondSource = buildRgbLuminanceSource(secondPayload, sizePx = 384)
        val blankY = ByteArray(256 * 256) { 0x80.toByte() }
        val blankSource = PlanarYUVLuminanceSource(blankY, 256, 256, 0, 0, 256, 256, false)

        assertEquals(
            plainPayload,
            TomlQrCodec.decodeQrFromLuminance(
                source = plainSource,
                tryHarder = false,
                tryGlobalHistogram = false,
                reader = reader,
            ),
        )
        assertNull(
            TomlQrCodec.decodeQrFromLuminance(
                source = blankSource,
                tryHarder = false,
                tryGlobalHistogram = false,
                reader = reader,
            ),
        )
        assertEquals(
            secondPayload,
            TomlQrCodec.decodeQrFromLuminance(
                source = secondSource,
                tryHarder = true,
                tryGlobalHistogram = true,
                reader = reader,
            ),
        )
        assertNull(
            TomlQrCodec.decodeQrFromLuminance(
                source = blankSource,
                tryHarder = true,
                tryGlobalHistogram = true,
                reader = reader,
            ),
        )
        assertEquals(
            plainPayload,
            TomlQrCodec.decodeQrFromLuminance(
                source = plainSource,
                tryHarder = false,
                tryGlobalHistogram = false,
                reader = reader,
            ),
        )
    }

    @Test
    fun yuvDecoderStateReusesAndGrowsBuffersSafely() {
        val state = TomlQrImageHelper.YuvQrDecoderState()
        val payloadA = "network_name = \"yuv-buffer-a\""
        val payloadB = "network_name = \"yuv-buffer-b\""

        // Stride-padded frame with a short final row (missing trailing stride padding on last row)
        val smallStride = 320
        val smallWidth = 288
        val smallHeight = 288
        val smallBuffer =
            buildYuvPlaneBuffer(
                payload = payloadA,
                sizePx = smallWidth,
                rowStride = smallStride,
                truncateLastRowPadding = true,
            )
        assertEquals(
            payloadA,
            TomlQrImageHelper.decodeQrFromYuvPlane(
                buffer = smallBuffer,
                width = smallWidth,
                height = smallHeight,
                rowStride = smallStride,
                pixelStride = 1,
                decoderState = state,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
        val initialYBytes = state.yBytes
        val initialRowBuffer = state.rowBuffer

        // Repeat with same dimensions: buffers must be reused with zero reallocation
        assertEquals(
            payloadA,
            TomlQrImageHelper.decodeQrFromYuvPlane(
                buffer = smallBuffer,
                width = smallWidth,
                height = smallHeight,
                rowStride = smallStride,
                pixelStride = 1,
                decoderState = state,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
        assertSame(initialYBytes, state.yBytes)
        assertSame(initialRowBuffer, state.rowBuffer)

        // Larger dimensions and rowStride: buffers grow safely
        val largeWidth = 416
        val largeHeight = 416
        val largeStride = 448
        val largeBuffer =
            buildYuvPlaneBuffer(
                payload = payloadB,
                sizePx = largeWidth,
                rowStride = largeStride,
                truncateLastRowPadding = false,
            )
        assertEquals(
            payloadB,
            TomlQrImageHelper.decodeQrFromYuvPlane(
                buffer = largeBuffer,
                width = largeWidth,
                height = largeHeight,
                rowStride = largeStride,
                pixelStride = 1,
                decoderState = state,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
        assertTrue(state.yBytes.size >= largeWidth * largeHeight)
        assertTrue(state.rowBuffer.size >= largeStride)
        val grownYBytes = state.yBytes
        val grownRowBuffer = state.rowBuffer

        // Smaller contiguous frame (rowStride == width): reuses grown buffers without shrinking or overflowing
        val contiguousBuffer =
            buildYuvPlaneBuffer(
                payload = payloadA,
                sizePx = smallWidth,
                rowStride = smallWidth,
                truncateLastRowPadding = false,
            )
        assertEquals(
            payloadA,
            TomlQrImageHelper.decodeQrFromYuvPlane(
                buffer = contiguousBuffer,
                width = smallWidth,
                height = smallHeight,
                rowStride = smallWidth,
                pixelStride = 1,
                decoderState = state,
                tryHarder = false,
                tryGlobalHistogram = false,
            ),
        )
        assertSame(grownYBytes, state.yBytes)
        assertSame(grownRowBuffer, state.rowBuffer)
    }

    @Test
    fun benchmarkRepeatedFramesConfirmsFasterFastModeAndZeroSteadyStateBufferAllocations() {
        val width = 640
        val height = 480
        val rowStride = 672
        val rng = Random(2026)
        val noisyYuv = ByteArray(rowStride * height) { (64 + rng.nextInt(128)).toByte() }
        val yuvBuffer = ByteBuffer.wrap(noisyYuv)

        val state = TomlQrImageHelper.YuvQrDecoderState()

        // Warm up JIT and initialize steady-state buffers
        repeat(10) {
            TomlQrImageHelper.decodeQrFromYuvPlane(
                buffer = yuvBuffer,
                width = width,
                height = height,
                rowStride = rowStride,
                pixelStride = 1,
                decoderState = state,
                tryHarder = false,
                tryGlobalHistogram = false,
            )
            TomlQrCodec.decodeQrFromLuminance(
                source = PlanarYUVLuminanceSource(state.yBytes, width, height, 0, 0, width, height, false),
                tryInverted = false,
                tryHarder = true,
                tryGlobalHistogram = true,
            )
        }

        val steadyYBytes = state.yBytes
        val steadyRowBuffer = state.rowBuffer
        val frameCount = 100

        val fastStartNs = System.nanoTime()
        repeat(frameCount) {
            assertNull(
                TomlQrImageHelper.decodeQrFromYuvPlane(
                    buffer = yuvBuffer,
                    width = width,
                    height = height,
                    rowStride = rowStride,
                    pixelStride = 1,
                    decoderState = state,
                    tryHarder = false,
                    tryGlobalHistogram = false,
                ),
            )
            assertSame(steadyYBytes, state.yBytes)
            assertSame(steadyRowBuffer, state.rowBuffer)
        }
        val fastElapsedNs = System.nanoTime() - fastStartNs

        val fixedSource = PlanarYUVLuminanceSource(steadyYBytes, width, height, 0, 0, width, height, false)
        val thoroughStartNs = System.nanoTime()
        repeat(frameCount) {
            assertNull(
                TomlQrCodec.decodeQrFromLuminance(
                    source = fixedSource,
                    tryInverted = false,
                    tryHarder = true,
                    tryGlobalHistogram = true,
                ),
            )
        }
        val thoroughElapsedNs = System.nanoTime() - thoroughStartNs

        assertTrue(
            "Expected 100-frame fast single-pass decode (${fastElapsedNs / 1_000_000} ms) to be faster than thorough dual-pass (${thoroughElapsedNs / 1_000_000} ms)",
            fastElapsedNs < thoroughElapsedNs,
        )
    }

    private fun buildRgbLuminanceSource(
        payload: String,
        sizePx: Int,
    ): RGBLuminanceSource {
        val matrix = TomlQrCodec.encodeQrMatrix(payload, sizePx = sizePx)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        return RGBLuminanceSource(width, height, pixels)
    }

    private fun buildYuvPlaneBuffer(
        payload: String,
        sizePx: Int,
        rowStride: Int,
        truncateLastRowPadding: Boolean,
    ): ByteBuffer {
        val matrix = TomlQrCodec.encodeQrMatrix(payload, sizePx = sizePx)
        val width = matrix.width
        val height = matrix.height
        val totalBytes =
            if (truncateLastRowPadding) {
                rowStride * (height - 1) + width
            } else {
                rowStride * height
            }
        val data = ByteArray(totalBytes) { 0xFF.toByte() }
        for (y in 0 until height) {
            val rowOffset = y * rowStride
            for (x in 0 until width) {
                data[rowOffset + x] = if (matrix.get(x, y)) 0x00.toByte() else 0xFF.toByte()
            }
        }
        return ByteBuffer.wrap(data)
    }

    private fun encodeAndScanMatrix(payload: String): String? {
        val source = buildRgbLuminanceSource(payload, sizePx = 512)
        val decoded = TomlQrCodec.decodeQrFromLuminance(source)
        assertNotNull("Expected ZXing to decode generated QR matrix", decoded)
        return decoded
    }
}
