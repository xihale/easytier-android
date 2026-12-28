package com.easytier.android.util

/**
 * Magic DNS 自定义 Hosts（`custom_hosts` flag）的格式校验与多行解析工具。
 *
 * 与核心侧 `parse_custom_hosts`（patches/0031-magic-dns-custom-hosts.patch）同口径：
 * 每行支持标准 hosts 语法 `<ip> <domain> [domain2 ...] [# comment]`，支持 IPv4 与 IPv6。
 */
object CustomHosts {
    private val DOMAIN_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\\.?$")
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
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
    fun isValidIp(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val v4Match = IPV4_REGEX.matchEntire(s)
        if (v4Match != null) {
            return v4Match.groupValues.drop(1).all { octet ->
                val value = octet.toIntOrNull() ?: return false
                // 避免前导零八进制歧义（允许单独的 "0"）
                if (octet.length > 1 && octet.startsWith('0')) return false
                value in 0..255
            }
        }
        return isValidIpv6(s)
    }

    private fun isValidIpv6(s: String): Boolean {
        if (!s.contains(':')) return false
        // 仅允许十六进制、冒号、以及末尾嵌入 IPv4 的点
        if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return false
        }
        val doubleColonParts = s.split("::")
        if (doubleColonParts.size > 2) return false
        val hasCompression = doubleColonParts.size == 2

        fun countGroups(part: String): Int? {
            if (part.isEmpty()) return 0
            val tokens = part.split(':')
            var count = 0
            tokens.forEachIndexed { idx, token ->
                if (token.isEmpty()) return null
                if (token.contains('.')) {
                    // 嵌入 IPv4 仅允许出现在末尾
                    if (idx != tokens.lastIndex) return null
                    if (IPV4_REGEX.matchEntire(token) == null || !isValidIp(token)) return null
                    count += 2
                } else {
                    if (token.length > 4) return null
                    if (token.toIntOrNull(16) == null) return null
                    count += 1
                }
            }
            return count
        }

        val leftCount = countGroups(doubleColonParts[0]) ?: return false
        return if (hasCompression) {
            val rightPart = doubleColonParts[1]
            // 嵌入 IPv4 只能出现在整体最后一段（即 rightPart，或 rightPart 为空时 leftPart）
            val rightCount = countGroups(rightPart) ?: return false
            if (rightPart.isNotEmpty() && doubleColonParts[0].contains('.')) return false
            leftCount + rightCount < 8
        } else {
            leftCount == 8
        }
    }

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
