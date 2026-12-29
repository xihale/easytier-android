package com.easytier.android.util

import com.easytier.android.core.validation.ConfigValidator

/**
 * Magic DNS 自定义 Hosts（`custom_hosts` flag）的格式校验与多行解析工具。
 *
 * 与核心侧 `parse_custom_hosts`（patches/0031-magic-dns-custom-hosts.patch）同口径：
 * 每行支持标准 hosts 语法 `<ip> <domain> [domain2 ...] [# comment]`，支持 IPv4 与 IPv6。
 */
object CustomHosts {
    private val DOMAIN_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\\.?$")
    private val WHITESPACE_REGEX = Regex("\\s+")

    /** 输入框占位示例。 */
    const val PLACEHOLDER_ENTRY = "192.168.1.10 nas.local"

    /** 解析后的单行有效 hosts 条目。 */
    data class ParsedEntry(
        val ip: String,
        val domains: List<String>,
        val normalizedLine: String,
    )

    /** 多行批量编辑解析结果。 */
    data class BatchParseResult(
        val entries: List<String>,
        val invalidLines: List<Pair<Int, String>>,
        val skippedCommentCount: Int = 0,
        val skippedDuplicateCount: Int = 0,
    )

    /** 校验单个 IPv4 或 IPv6 字面量（不做 DNS 解析）。 */
    fun isValidIp(raw: String): Boolean = ConfigValidator.isValidIp(raw)

    /** 校验单个域名标签序列（允许末尾根点）。 */
    fun isValidDomain(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 253) return false
        return DOMAIN_REGEX.matches(s)
    }

    /** 解析单行 hosts 规则；空行、纯注释行或非法行返回 null。 */
    fun parseLine(raw: String): ParsedEntry? {
        val trimmed = raw.trim()
        val body = trimmed.substringBefore('#').trim()
        if (body.isEmpty()) return null
        val parts = body.split(WHITESPACE_REGEX)
        if (parts.size < 2) return null
        val ip = parts[0]
        if (!isValidIp(ip)) return null
        val domains = parts.drop(1)
        if (domains.any { !isValidDomain(it) }) return null
        return ParsedEntry(
            ip = ip,
            domains = domains.map { it.trimEnd('.').lowercase() },
            normalizedLine = trimmed,
        )
    }

    /** 校验单行是否为合法 hosts 条目（不支持空行/纯注释行）。 */
    fun isValidLine(raw: String): Boolean = parseLine(raw) != null

    /**
     * 生成用于去重的规范化键：统一 IP 小写、域名小写且去除末尾根点、忽略行内注释与多余空白。
     * 非法行、空行或纯注释行返回 null。
     */
    fun canonicalKey(raw: String): String? = parseLine(raw)?.let(::canonicalKey)

    private fun canonicalKey(parsed: ParsedEntry): String = "${parsed.ip.lowercase()} ${parsed.domains.joinToString(" ")}"

    /**
     * 解析多行 hosts 文本：跳过空行与 `#` 纯注释行，按规范化键去重（保留首次出现），
     * 收集有效行并记录非法行号（1-based）及跳过的注释/重复行计数。
     */
    fun parseBatch(text: String): BatchParseResult {
        val entries = mutableListOf<String>()
        val invalidLines = mutableListOf<Pair<Int, String>>()
        val seenKeys = HashSet<String>()
        var skippedCommentCount = 0
        var skippedDuplicateCount = 0
        text.lineSequence().forEachIndexed { index, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            if (trimmed.startsWith('#')) {
                skippedCommentCount++
                return@forEachIndexed
            }
            val parsed = parseLine(trimmed)
            if (parsed != null) {
                if (seenKeys.add(canonicalKey(parsed))) {
                    entries += parsed.normalizedLine
                } else {
                    skippedDuplicateCount++
                }
            } else {
                invalidLines += (index + 1) to trimmed
            }
        }
        return BatchParseResult(
            entries = entries,
            invalidLines = invalidLines,
            skippedCommentCount = skippedCommentCount,
            skippedDuplicateCount = skippedDuplicateCount,
        )
    }
}
