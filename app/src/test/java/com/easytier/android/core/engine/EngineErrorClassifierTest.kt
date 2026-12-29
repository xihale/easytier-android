package com.easytier.android.core.engine

import com.easytier.android.R
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineErrorClassifierTest {
    @Test
    fun `classifies port in use errors and preserves raw message`() {
        val raw = "Failed to bind 0.0.0.0:11010: Address already in use (os error 98)"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.PORT_IN_USE, classified.category)
        assertEquals(R.string.engine_error_port_in_use_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_port_in_use_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `classifies instance already exists errors`() {
        val raw = "instance already exists: mesh-1"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.INSTANCE_ALREADY_EXISTS, classified.category)
        assertEquals(R.string.engine_error_instance_exists_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_instance_exists_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `classifies invalid config and toml parse errors`() {
        val raw = "TOML parse error at line 4: invalid IPv4 address"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.INVALID_CONFIG, classified.category)
        assertEquals(R.string.engine_error_invalid_config_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_invalid_config_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `classifies authentication and secret errors`() {
        val raw = "handshake failed: network secret mismatch"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.AUTHENTICATION_FAILED, classified.category)
        assertEquals(R.string.engine_error_auth_failed_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_auth_failed_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `classifies dns and network unreachable errors`() {
        val raw = "failed to resolve public.easytier.cn: Temporary failure in name resolution"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.DNS_OR_NETWORK_UNREACHABLE, classified.category)
        assertEquals(R.string.engine_error_network_unreachable_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_network_unreachable_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `classifies tun and vpn permission errors`() {
        val raw = "create tun device failed: Operation not permitted"
        val classified = EngineErrorClassifier.classify(raw)

        assertEquals(EngineErrorCategory.TUN_OR_VPN_ERROR, classified.category)
        assertEquals(R.string.engine_error_tun_vpn_summary, classified.summaryRes)
        assertEquals(R.string.engine_error_tun_vpn_hint, classified.hintRes)
        assertEquals(raw, classified.rawMessage)
    }

    @Test
    fun `falls back cleanly to unknown for unrecognized or blank messages`() {
        val unknown = EngineErrorClassifier.classify("  unexpected native panic 0xdeadbeef  ")
        assertEquals(EngineErrorCategory.UNKNOWN, unknown.category)
        assertEquals(R.string.engine_error_unknown_summary, unknown.summaryRes)
        assertEquals(R.string.engine_error_unknown_hint, unknown.hintRes)
        assertEquals("unexpected native panic 0xdeadbeef", unknown.rawMessage)

        val blank = EngineErrorClassifier.classify("   ")
        assertEquals(EngineErrorCategory.UNKNOWN, blank.category)
        assertEquals("", blank.rawMessage)

        val nullMsg = EngineErrorClassifier.classify(null)
        assertEquals(EngineErrorCategory.UNKNOWN, nullMsg.category)
        assertEquals("", nullMsg.rawMessage)
    }
}
