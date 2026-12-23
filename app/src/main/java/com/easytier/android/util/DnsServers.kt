package com.easytier.android.util

import com.easytier.android.R

/**
 * Magic DNS 上游服务器（dns_forward_servers flag）的格式校验与预置建议。
 *
 * 核心侧（patches/dns-forward-servers.patch）按 URL scheme 分派协议：
 * udp/tcp 默认端口 53，tls（DoT）853，https（DoH）443；https 的 path 作为
 * DoH endpoint（默认 /dns-query）。域名由核心在启动时经系统解析器取首个地址。
 */
object DnsServers {
    val SCHEMES = setOf("udp", "tcp", "tls", "https")
    private val IPV6_HOST_REGEX = Regex("[0-9A-Fa-f:.]+")
    private val DOMAIN_HOST_REGEX = Regex("[A-Za-z0-9.-]+")

    /** 单个默认上游示例（输入框占位用）。 */
    const val DEFAULT_SERVER = "tls://dns.alidns.com"

    /** 默认上游列表：阿里 DoT + 腾讯 DoT 双上游互备，降低单点/切网超时风险。清空列表即回退核心内置默认。 */
    val DEFAULT_SERVERS =
        listOf(
            "tls://dns.alidns.com",
            "tls://dot.pub",
        )

    /** 与核心 parse_dns_forward_server 同口径的格式校验。 */
    fun isValid(raw: String): Boolean {
        val s = raw.trim()
        val scheme = s.substringBefore("://", "").lowercase()
        if (scheme !in SCHEMES) return false
        val rest = s.substringAfter("://", "")
        if (rest.isBlank()) return false
        // host[:port][/path]：host 允许域名或方括号 IPv6
        val authority = rest.substringBefore('/')
        if (authority.isBlank()) return false
        val isV6 = authority.startsWith("[")
        val host =
            if (isV6) {
                authority
                    .substringAfter('[')
                    .substringBefore(']', missingDelimiterValue = "")
                    .takeIf { it.isNotBlank() } ?: return false
            } else {
                authority.substringBeforeLast(':').ifEmpty { return false }
            }
        // 域名不含下划线（与 DNS 主机名规则一致）；IPv6 允许冒号与十六进制
        if (!host.matches(if (isV6) IPV6_HOST_REGEX else DOMAIN_HOST_REGEX)) return false
        val portPart =
            if (authority.startsWith("[")) {
                authority.substringAfter(']', "").takeIf { it.startsWith(":") }?.substring(1)
            } else if (authority.contains(':')) {
                authority.substringAfterLast(':')
            } else {
                null
            }
        if (portPart != null && portPart.toIntOrNull() !in 1..65535) return false
        return true
    }

    /** 常用公共 DoT/DoH 预置。标签为字符串资源，UI 侧解析（i18n）。 */
    val PRESETS =
        listOf(
            "https://dns.alidns.com/dns-query" to R.string.dns_preset_ali_doh,
            "tls://dns.alidns.com" to R.string.dns_preset_ali_dot,
            "https://doh.pub/dns-query" to R.string.dns_preset_qcloud_doh,
            "tls://dot.pub" to R.string.dns_preset_qcloud_dot,
            "https://doh.360.cn/dns-query" to R.string.dns_preset_360_doh,
        )
}
