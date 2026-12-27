package com.easytier.android.core.toml

import org.junit.Assert.assertEquals
import org.junit.Test

class TomlUtf8DecoderTest {
    @Test
    fun `decodes valid UTF-8 text including multibyte characters`() {
        val raw = "# 中文注释\n[network_identity]\nnetwork_name = \"office-mesh\"\n"
        assertEquals(
            TomlUtf8DecodeResult.Success(raw),
            TomlUtf8Decoder.decode(raw.toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun `strips leading UTF-8 BOM`() {
        val raw = "[network_identity]\nnetwork_name = \"bom-mesh\"\n"
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + raw.toByteArray(Charsets.UTF_8)
        assertEquals(
            TomlUtf8DecodeResult.Success(raw),
            TomlUtf8Decoder.decode(withBom),
        )
    }

    @Test
    fun `rejects empty, whitespace-only, and BOM-only payloads`() {
        assertEquals(TomlUtf8DecodeResult.Empty, TomlUtf8Decoder.decode(ByteArray(0)))
        assertEquals(TomlUtf8DecodeResult.Empty, TomlUtf8Decoder.decode("   \r\n\t  ".toByteArray(Charsets.UTF_8)))
        assertEquals(
            TomlUtf8DecodeResult.Empty,
            TomlUtf8Decoder.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())),
        )
    }

    @Test
    fun `rejects payloads containing NUL bytes`() {
        val binaryWithNul = "network_name = \"ok\"\u0000tail".toByteArray(Charsets.UTF_8)
        assertEquals(TomlUtf8DecodeResult.InvalidUtf8OrBinary, TomlUtf8Decoder.decode(binaryWithNul))
    }

    @Test
    fun `rejects malformed UTF-8 byte sequences`() {
        val invalidUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x81.toByte())
        assertEquals(TomlUtf8DecodeResult.InvalidUtf8OrBinary, TomlUtf8Decoder.decode(invalidUtf8))
    }
}
