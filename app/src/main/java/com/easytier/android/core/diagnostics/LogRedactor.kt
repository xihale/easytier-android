package com.easytier.android.core.diagnostics

/**
 * 诊断日志脱敏与截断工具。
 *
 * 负责在写入内存环形缓冲或导出文本文件前：
 * 1. 遮蔽已知的 [com.easytier.android.data.model.NetworkConfig.networkSecret] 明文值；
 * 2. 遮蔽 TOML / JSON / KV / CLI / URL 中的常见凭据与密钥模式；
 * 3. 将单条日志消息截断至 [MAX_LINE_LENGTH]（1024）字符以内，避免异常长文本占用内存。
 */
object LogRedactor {
    const val REDACTED = "[REDACTED]"
    const val MAX_LINE_LENGTH = 1024

    // TOML / KV / JSON 键值对中的敏感字段（含引号包裹值与无引号值）
    private val QUOTED_SECRET_REGEX =
        Regex(
            pattern =
                """(?i)(["']?(?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|""" +
                    """private[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|""" +
                    """wifi[_-]?ssid|bssid|ssid)["']?\s*[:=]\s*)""" +
                    """("(?:\\.|[^"\\\r\n])*+"|'(?:\\.|[^'\\\r\n])*+')""",
        )

    private val UNQUOTED_SECRET_REGEX =
        Regex(
            pattern =
                """(?i)((?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|""" +
                    """private[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|""" +
                    """wifi[_-]?ssid|bssid|ssid)\s*[:=]\s*)""" +
                    """([^\s,;}\]'"`]+)""",
        )

    // CLI 参数形式：--network-secret <value> / --secret <value>
    private val CLI_SECRET_REGEX =
        Regex(
            pattern = """(?i)(--(?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|private[_-]?key)\s+)([^\s]+)""",
        )

    // Authorization: Bearer <token>
    private val BEARER_REGEX =
        Regex(
            pattern = """(?i)(bearer\s+)([A-Za-z0-9._~+/=-]+)""",
        )

    // URL 内嵌凭据：scheme://user:pass@host
    private val URL_CREDENTIALS_REGEX =
        Regex(
            pattern = """([A-Za-z][A-Za-z0-9+.-]*://)([^/\s:@]+:[^/\s@]+)(@)""",
        )

    /**
     * 对已知明文密钥去重、去空并按长度降序预排序，供热路径复用以避免逐条重复 O(S log S) 排序。
     */
    fun prepareSecrets(secrets: Collection<String?>): List<String> {
        if (secrets.isEmpty()) return emptyList()
        return secrets
            .asSequence()
            .mapNotNull { it?.takeIf(String::isNotBlank) }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
    }

    /**
     * 仅对已完成正则脱敏的日志消息执行预排序明文密钥替换并按需截断（用于历史缓冲二次脱敏）。
     */
    internal fun replacePreSortedSecrets(
        input: String,
        sortedSecrets: List<String>,
        maxLength: Int = MAX_LINE_LENGTH,
    ): String {
        if (input.isEmpty() || sortedSecrets.isEmpty()) return input
        var result = input
        var changed = false
        for (secret in sortedSecrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, REDACTED)
                changed = true
            }
        }
        return if (changed && maxLength > 0) truncate(result, maxLength) else result
    }

    /**
     * 使用已通过 [prepareSecrets] 预排序的密钥列表对日志文本执行脱敏并按需截断。
     */
    fun redactPreSorted(
        input: String,
        sortedSecrets: List<String>,
        maxLength: Int = MAX_LINE_LENGTH,
    ): String {
        if (input.isEmpty()) return input

        var result = input

        // 按长度降序替换已知明文密钥，避免短子串提前截断长密钥匹配
        for (secret in sortedSecrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, REDACTED)
            }
        }

        if (hasKeyValueSeparator(result) && hasSecretKeyStem(result)) {
            if (hasQuote(result)) {
                result =
                    QUOTED_SECRET_REGEX.replace(result) { match ->
                        val quote = match.groupValues[2].first()
                        "${match.groupValues[1]}$quote$REDACTED$quote"
                    }
            }
            result =
                UNQUOTED_SECRET_REGEX.replace(result) { match ->
                    val rawValue = match.groupValues[2]
                    if (rawValue == REDACTED) match.value else "${match.groupValues[1]}$REDACTED"
                }
        }
        if (result.contains("--") && hasSecretKeyStem(result)) {
            result =
                CLI_SECRET_REGEX.replace(result) { match ->
                    val rawValue = match.groupValues[2]
                    if (rawValue == REDACTED) match.value else "${match.groupValues[1]}$REDACTED"
                }
        }
        if (result.contains("bearer", ignoreCase = true)) {
            result =
                BEARER_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}$REDACTED"
                }
        }
        if (hasUrlCredentialsMarker(result)) {
            result =
                URL_CREDENTIALS_REGEX.replace(result) { match ->
                    "${match.groupValues[1]}$REDACTED${match.groupValues[3]}"
                }
        }

        return if (maxLength > 0) truncate(result, maxLength) else result
    }

    private fun hasKeyValueSeparator(text: String): Boolean = text.indexOf(':') >= 0 || text.indexOf('=') >= 0

    private fun hasQuote(text: String): Boolean = text.indexOf('"') >= 0 || text.indexOf('\'') >= 0

    private fun hasSecretKeyStem(text: String): Boolean =
        text.contains("secret", ignoreCase = true) ||
            text.contains("passw", ignoreCase = true) ||
            text.contains("token", ignoreCase = true) ||
            text.contains("key", ignoreCase = true) ||
            text.contains("ssid", ignoreCase = true)

    private fun hasUrlCredentialsMarker(text: String): Boolean {
        val schemeIndex = text.indexOf("://")
        return schemeIndex >= 0 && text.indexOf('@', startIndex = schemeIndex + 3) >= 0
    }

    /** 将单条日志消息截断至 [maxLength] 字符以内（含省略号）。 */
    fun truncate(
        input: String,
        maxLength: Int = MAX_LINE_LENGTH,
    ): String {
        if (maxLength <= 0 || input.length <= maxLength) return input
        return if (maxLength == 1) {
            "…"
        } else {
            input.substring(0, maxLength - 1) + "…"
        }
    }
}
