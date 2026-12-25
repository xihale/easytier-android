package com.easytier.android.ui.screens.toml

import com.easytier.android.core.toml.TomlGenerator
import com.easytier.android.core.toml.TomlQrCodec
import com.easytier.android.data.model.NetworkConfig
import com.easytier.android.data.model.NetworkingMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TomlQrScannerLogicTest {
    @Test
    fun validateQrTomlPayloadAcceptsValidPlainToml() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "office-mesh",
                    networkSecret = "secret",
                    networkingMethod = NetworkingMethod.Standalone,
                ),
            )

        val result = validateQrTomlPayload(toml)

        assertTrue(result is QrPayloadValidationResult.Valid)
        assertEquals(toml, (result as QrPayloadValidationResult.Valid).toml)
    }

    @Test
    fun validateQrTomlPayloadAcceptsCompressedEtqr1Payload() {
        val peers = (1..80).map { idx -> "tcp://node-$idx.mesh.internal.example.com:11010" }
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "large-mesh",
                    networkSecret = "secret",
                    networkingMethod = NetworkingMethod.Manual,
                    peerUrls = peers,
                ),
            )
        val encoded = TomlQrCodec.encode(toml)
        assertTrue(encoded is TomlQrCodec.EncodeResult.Success && encoded.compressed)
        val payload = (encoded as TomlQrCodec.EncodeResult.Success).payload

        val result = validateQrTomlPayload(payload)

        assertTrue(result is QrPayloadValidationResult.Valid)
        assertEquals(toml, (result as QrPayloadValidationResult.Valid).toml)
    }

    @Test
    fun validateQrTomlPayloadRejectsNonTomlPlainText() {
        assertEquals(
            QrPayloadValidationResult.Invalid,
            validateQrTomlPayload("https://example.com/not-a-config"),
        )
        assertEquals(
            QrPayloadValidationResult.Invalid,
            validateQrTomlPayload("hello world"),
        )
        assertEquals(
            QrPayloadValidationResult.Invalid,
            validateQrTomlPayload("[broken"),
        )
    }

    @Test
    fun validateQrTomlPayloadReturnsTooLargeWhenExceedingLimit() {
        val toml =
            TomlGenerator.generate(
                NetworkConfig(
                    networkName = "office-mesh",
                    networkingMethod = NetworkingMethod.Standalone,
                ),
            )

        val result = validateQrTomlPayload(toml, maxBytes = 8)

        assertEquals(QrPayloadValidationResult.TooLarge, result)
    }

    @Test
    fun liveQrScanTrackerDedupesAndClearsAfterDebounceWithoutFlicker() {
        val tracker = LiveQrScanTracker(minEmptyFrames = 4, clearDebounceMs = 600L)

        // First invalid QR frame triggers callback
        assertEquals(
            LiveQrFrameAction.EmitPayload("https://example.com"),
            tracker.onFrame("https://example.com", nowMs = 1_000L),
        )
        // Same invalid QR frame is suppressed
        assertEquals(
            LiveQrFrameAction.None,
            tracker.onFrame("https://example.com", nowMs = 1_150L),
        )

        // Brief 2-frame drop should NOT clear error (avoids flicker)
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 1_300L))
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 1_450L))
        // Returning to same invalid QR resets empty-frame window and remains suppressed
        assertEquals(
            LiveQrFrameAction.None,
            tracker.onFrame("https://example.com", nowMs = 1_600L),
        )

        // Aiming away: needs both minEmptyFrames (4) and clearDebounceMs (600ms)
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 2_000L))
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 2_200L))
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 2_400L))
        // 4th empty frame at +600ms clears error and resets lastInvalidRaw
        assertEquals(LiveQrFrameAction.ClearError, tracker.onFrame(null, nowMs = 2_600L))

        // Further empty frames do not spam ClearError
        assertEquals(LiveQrFrameAction.None, tracker.onFrame(null, nowMs = 2_800L))

        // Rescanning the same QR code now emits again
        assertEquals(
            LiveQrFrameAction.EmitPayload("https://example.com"),
            tracker.onFrame("https://example.com", nowMs = 3_000L),
        )
    }
}
