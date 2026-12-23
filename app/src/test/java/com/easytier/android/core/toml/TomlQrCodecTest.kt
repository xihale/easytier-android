package com.easytier.android.core.toml

import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import com.easytier.android.ui.screens.toml.MAX_IMPORT_TOML_BYTES
import com.google.zxing.RGBLuminanceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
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

    private fun encodeAndScanMatrix(payload: String): String? {
        val matrix = TomlQrCodec.encodeQrMatrix(payload, sizePx = 512)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        val source = RGBLuminanceSource(width, height, pixels)
        val decoded = TomlQrCodec.decodeQrFromLuminance(source)
        assertNotNull("Expected ZXing to decode generated QR matrix", decoded)
        return decoded
    }
}
