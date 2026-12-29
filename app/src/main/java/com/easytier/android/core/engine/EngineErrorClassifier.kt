package com.easytier.android.core.engine

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.easytier.android.R
import java.util.Locale

/** EasyTier 引擎启动/运行错误分类，用于向用户展示本地化摘要与恢复建议。 */
enum class EngineErrorCategory {
    INSTANCE_ALREADY_EXISTS,
    PORT_IN_USE,
    INVALID_CONFIG,
    AUTHENTICATION_FAILED,
    DNS_OR_NETWORK_UNREACHABLE,
    TUN_OR_VPN_ERROR,
    UNKNOWN,
}

/** 引擎错误分类结果：保留原始 JNI/核心错误文本以便写入诊断日志与展开查看技术详情。 */
@Immutable
data class ClassifiedEngineError(
    val category: EngineErrorCategory,
    @param:StringRes val summaryRes: Int,
    @param:StringRes val hintRes: Int,
    val rawMessage: String,
)

/**
 * 共享引擎错误分类器：将 [EasyTierEngine] 从 `getLastError()` 或运行时快照捕获的原始错误文案
 * 映射为结构化类别与本地化引导文案，不修改原生 JNI 桥接契约。
 */
object EngineErrorClassifier {
    fun classify(rawMessage: String?): ClassifiedEngineError {
        val raw = rawMessage?.trim().orEmpty()
        val normalized = raw.lowercase(Locale.ROOT)
        val category =
            when {
                normalized.isEmpty() -> EngineErrorCategory.UNKNOWN
                matchesAny(normalized, INSTANCE_ALREADY_EXISTS_PATTERNS) -> EngineErrorCategory.INSTANCE_ALREADY_EXISTS
                matchesAny(normalized, PORT_IN_USE_PATTERNS) -> EngineErrorCategory.PORT_IN_USE
                matchesAny(normalized, INVALID_CONFIG_PATTERNS) -> EngineErrorCategory.INVALID_CONFIG
                matchesAny(normalized, AUTHENTICATION_PATTERNS) -> EngineErrorCategory.AUTHENTICATION_FAILED
                matchesAny(normalized, NETWORK_UNREACHABLE_PATTERNS) -> EngineErrorCategory.DNS_OR_NETWORK_UNREACHABLE
                matchesAny(normalized, TUN_OR_VPN_PATTERNS) -> EngineErrorCategory.TUN_OR_VPN_ERROR
                else -> EngineErrorCategory.UNKNOWN
            }
        return when (category) {
            EngineErrorCategory.INSTANCE_ALREADY_EXISTS -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_instance_exists_summary,
                    hintRes = R.string.engine_error_instance_exists_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.PORT_IN_USE -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_port_in_use_summary,
                    hintRes = R.string.engine_error_port_in_use_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.INVALID_CONFIG -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_invalid_config_summary,
                    hintRes = R.string.engine_error_invalid_config_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.AUTHENTICATION_FAILED -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_auth_failed_summary,
                    hintRes = R.string.engine_error_auth_failed_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.DNS_OR_NETWORK_UNREACHABLE -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_network_unreachable_summary,
                    hintRes = R.string.engine_error_network_unreachable_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.TUN_OR_VPN_ERROR -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_tun_vpn_summary,
                    hintRes = R.string.engine_error_tun_vpn_hint,
                    rawMessage = raw,
                )
            }

            EngineErrorCategory.UNKNOWN -> {
                ClassifiedEngineError(
                    category = category,
                    summaryRes = R.string.engine_error_unknown_summary,
                    hintRes = R.string.engine_error_unknown_hint,
                    rawMessage = raw,
                )
            }
        }
    }

    private fun matchesAny(
        normalized: String,
        patterns: List<String>,
    ): Boolean = patterns.any { normalized.contains(it) }

    private val INSTANCE_ALREADY_EXISTS_PATTERNS =
        listOf(
            "instance already exists",
            "duplicate instance",
            "already exists",
        )

    private val PORT_IN_USE_PATTERNS =
        listOf(
            "address already in use",
            "addr in use",
            "eaddrinuse",
            "port already in use",
            "bind failed",
            "failed to bind",
            "cannot bind",
        )

    private val INVALID_CONFIG_PATTERNS =
        listOf(
            "toml",
            "parse error",
            "failed to parse",
            "invalid config",
            "config error",
            "invalid ipv4",
            "invalid cidr",
            "invalid url",
            "invalid uri",
            "invalid port",
            "missing field",
            "syntax error",
        )

    private val AUTHENTICATION_PATTERNS =
        listOf(
            "network secret",
            "invalid secret",
            "secret mismatch",
            "auth failed",
            "authentication",
            "unauthorized",
            "handshake failed",
            "decrypt",
            "invalid key",
        )

    private val NETWORK_UNREACHABLE_PATTERNS =
        listOf(
            "dns",
            "failed to resolve",
            "name resolution",
            "no such host",
            "name or service not known",
            "nodename nor servname",
            "network is unreachable",
            "no route to host",
            "host unreachable",
            "connection refused",
            "connection reset",
            "timed out",
            "timeout",
            "connect failed",
            "failed to connect",
        )

    private val TUN_OR_VPN_PATTERNS =
        listOf(
            "create tun",
            "open tun",
            "tun device",
            "tun:",
            "vpn",
            "operation not permitted",
            "permission denied",
            "eperm",
        )
}
