package com.easytier.android.core.toml

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 严格的 TOML UTF-8 字节解码结果。
 */
sealed interface TomlUtf8DecodeResult {
    data class Success(
        val text: String,
    ) : TomlUtf8DecodeResult

    data object Empty : TomlUtf8DecodeResult

    data object InvalidUtf8OrBinary : TomlUtf8DecodeResult
}

/**
 * 共享的严格 UTF-8 TOML 字节解码器：
 * - 拒绝空载荷与仅空白字符的载荷；
 * - 拒绝包含 NUL 字节（0x00）的二进制数据；
 * - 使用 [CodingErrorAction.REPORT] 拒绝非法 UTF-8 字节序列；
 * - 自动剥离前导 UTF-8 BOM（`\uFEFF`）。
 */
object TomlUtf8Decoder {
    fun decode(bytes: ByteArray): TomlUtf8DecodeResult {
        if (bytes.isEmpty()) {
            return TomlUtf8DecodeResult.Empty
        }
        if (bytes.any { it == 0.toByte() }) {
            return TomlUtf8DecodeResult.InvalidUtf8OrBinary
        }
        val decoded =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                return TomlUtf8DecodeResult.InvalidUtf8OrBinary
            }
        val normalized = decoded.removePrefix("\uFEFF")
        if (normalized.isBlank()) {
            return TomlUtf8DecodeResult.Empty
        }
        return TomlUtf8DecodeResult.Success(normalized)
    }
}
