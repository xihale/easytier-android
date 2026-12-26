package com.easytier.android.ui.screens.toml

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TomlQrScannerLogicTest {
    @Test
    fun decodeGalleryQrPayloadRejectsNonTomlAndAcceptsValidToml() {
        runBlocking {
            assertEquals(
                QrDecodeOutcome.InvalidPayload,
                decodeGalleryQrPayload(raw = "https://example.com/not-a-toml-config"),
            )
            assertEquals(
                QrDecodeOutcome.InvalidPayload,
                decodeGalleryQrPayload(raw = "not = [valid toml"),
            )
            assertEquals(
                QrDecodeOutcome.PayloadTooLarge,
                decodeGalleryQrPayload(raw = "a".repeat(64), maxBytes = 16),
            )

            val validToml =
                """
                instance_name = "gallery-mesh"
                [network_identity]
                network_name = "gallery-mesh"
                """.trimIndent()
            assertEquals(
                QrDecodeOutcome.Success(validToml),
                decodeGalleryQrPayload(raw = validToml),
            )
        }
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
