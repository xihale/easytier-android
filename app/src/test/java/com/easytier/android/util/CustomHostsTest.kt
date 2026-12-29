package com.easytier.android.util

import com.easytier.android.core.validation.ConfigValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHostsTest {
    @Test
    fun `isValidIp accepts valid IPv4 and IPv6 and rejects invalid literals`() {
        assertTrue(CustomHosts.isValidIp("192.168.1.10"))
        assertTrue(CustomHosts.isValidIp("0.0.0.0"))
        assertTrue(CustomHosts.isValidIp("255.255.255.255"))
        assertTrue(CustomHosts.isValidIp("::1"))
        assertTrue(CustomHosts.isValidIp("2001:db8::1"))
        assertTrue(CustomHosts.isValidIp("fe80::1"))
        assertTrue(CustomHosts.isValidIp("::ffff:192.0.2.1"))
        assertTrue(CustomHosts.isValidIp("2001:0db8:0000:0000:0000:0000:0000:0001"))

        assertFalse(CustomHosts.isValidIp(""))
        assertFalse(CustomHosts.isValidIp("256.1.1.1"))
        assertFalse(CustomHosts.isValidIp("01.2.3.4"))
        assertFalse(CustomHosts.isValidIp("1.2.3"))
        assertFalse(CustomHosts.isValidIp("example.com"))
        assertFalse(CustomHosts.isValidIp("2001::db8::1"))
        assertFalse(CustomHosts.isValidIp("2001:db8:1:2:3:4:5:6:7"))
        assertFalse(CustomHosts.isValidIp("gggg::1"))
    }

    @Test
    fun `isValidIp rejects malformed embedded IPv4 before double colons and accepts valid embedded IPv4 tails`() {
        val validEmbedded =
            listOf(
                "::ffff:192.0.2.1",
                "::192.0.2.1",
                "64:ff9b::192.0.2.33",
                "0:0:0:0:0:ffff:192.0.2.1",
            )
        validEmbedded.forEach { ip ->
            assertTrue("Expected valid embedded IPv4 tail: $ip", CustomHosts.isValidIp(ip))
            assertEquals(ConfigValidator.isValidIp(ip), CustomHosts.isValidIp(ip))
        }

        val invalidEmbedded =
            listOf(
                "1.2.3.4::",
                "2001:db8:1.2.3.4::",
                "1.2.3.4::1",
                "2001:db8:1.2.3.4::1",
            )
        invalidEmbedded.forEach { ip ->
            assertFalse("Expected invalid embedded IPv4 before double colons: $ip", CustomHosts.isValidIp(ip))
            assertEquals(ConfigValidator.isValidIp(ip), CustomHosts.isValidIp(ip))
            assertNull("Expected parseLine to reject $ip", CustomHosts.parseLine("$ip host.local"))
        }
    }

    @Test
    fun `parseLine parses single and multiple domains with comments`() {
        val parsed = CustomHosts.parseLine("  192.168.1.10  NAS.local  home.lan. # server  ")
        assertNotNull(parsed)
        assertEquals("192.168.1.10", parsed!!.ip)
        assertEquals(listOf("nas.local", "home.lan"), parsed.domains)
        assertEquals("192.168.1.10  NAS.local  home.lan. # server", parsed.normalizedLine)

        assertNull(CustomHosts.parseLine(""))
        assertNull(CustomHosts.parseLine("# comment only"))
        assertNull(CustomHosts.parseLine("192.168.1.10"))
        assertNull(CustomHosts.parseLine("invalid-ip nas.local"))
        assertNull(CustomHosts.parseLine("192.168.1.10 -bad.local"))
    }

    @Test
    fun `parseBatch ignores comments and blank lines and reports invalid line numbers`() {
        val text =
            """
            # header comment

            192.168.1.10 nas.local
            bad line here
            ::1 ipv6.local # v6
            """.trimIndent()

        val result = CustomHosts.parseBatch(text)
        assertEquals(listOf("192.168.1.10 nas.local", "::1 ipv6.local # v6"), result.entries)
        assertEquals(listOf(4 to "bad line here"), result.invalidLines)
    }

    @Test
    fun `parseBatch on 1000 lines matches per-line reference parsing`() {
        val lineCount = 1_000
        val batchText =
            buildString {
                for (i in 0 until lineCount) {
                    append("10.0.${i / 256}.${i % 256} host-$i.local alias-$i.lan\n")
                }
            }

        // Exact apples-to-apples baseline matching CustomHosts.parseLine/parseBatch
        // except compiling Regex("\\s+") on every line instead of reusing WHITESPACE_REGEX.
        fun parseLineWithPerLineRegex(raw: String): CustomHosts.ParsedEntry? {
            val trimmed = raw.trim()
            val body = trimmed.substringBefore('#').trim()
            if (body.isEmpty()) return null
            val parts = body.split(Regex("\\s+"))
            if (parts.size < 2) return null
            val ip = parts[0]
            if (!CustomHosts.isValidIp(ip)) return null
            val domains = parts.drop(1)
            if (domains.any { !CustomHosts.isValidDomain(it) }) return null
            return CustomHosts.ParsedEntry(
                ip = ip,
                domains = domains.map { it.trimEnd('.').lowercase() },
                normalizedLine = trimmed,
            )
        }

        fun parseBatchWithPerLineRegex(text: String): CustomHosts.BatchParseResult {
            val entries = mutableListOf<String>()
            val invalidLines = mutableListOf<Pair<Int, String>>()
            text.lineSequence().forEachIndexed { index, raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#')) return@forEachIndexed
                val parsed = parseLineWithPerLineRegex(trimmed)
                if (parsed != null) {
                    entries += parsed.normalizedLine
                } else {
                    invalidLines += (index + 1) to trimmed
                }
            }
            return CustomHosts.BatchParseResult(entries = entries, invalidLines = invalidLines)
        }

        val optimizedResult = CustomHosts.parseBatch(batchText)
        val baselineResult = parseBatchWithPerLineRegex(batchText)
        assertEquals(lineCount, optimizedResult.entries.size)
        assertTrue(optimizedResult.invalidLines.isEmpty())
        assertEquals(baselineResult, optimizedResult)
    }

    @Test
    fun `canonicalKey normalizes ip casing, domain casing, trailing dots, whitespace, and ignores comments`() {
        assertEquals(
            "192.168.1.10 nas.local home.lan",
            CustomHosts.canonicalKey("  192.168.1.10   NAS.local.  Home.LAN  # my server "),
        )
        assertEquals(
            CustomHosts.canonicalKey("192.168.1.10 nas.local"),
            CustomHosts.canonicalKey("192.168.1.10   NAS.LOCAL. # duplicate"),
        )
        assertEquals(
            "2001:db8::1 ipv6.local",
            CustomHosts.canonicalKey("2001:DB8::1 IPV6.LOCAL. # v6"),
        )
        assertEquals(
            CustomHosts.canonicalKey("2001:db8::1 ipv6.local"),
            CustomHosts.canonicalKey("2001:DB8::1   ipv6.local."),
        )

        assertNull(CustomHosts.canonicalKey(""))
        assertNull(CustomHosts.canonicalKey("# standalone comment"))
        assertNull(CustomHosts.canonicalKey("invalid-line"))
    }

    @Test
    fun `parseBatch deduplicates by canonicalKey keeping first occurrence and reports skip counts`() {
        val text =
            """
            # first standalone comment
              # second standalone comment

            192.168.1.10 nas.local # keep first comment
            192.168.1.10   NAS.LOCAL. # duplicate with different casing and comment
            2001:DB8::1 ipv6.local
            2001:db8::1 IPV6.local.
            10.0.0.1 router.lan
            """.trimIndent()

        val result = CustomHosts.parseBatch(text)
        assertEquals(
            listOf(
                "192.168.1.10 nas.local # keep first comment",
                "2001:DB8::1 ipv6.local",
                "10.0.0.1 router.lan",
            ),
            result.entries,
        )
        assertTrue(result.invalidLines.isEmpty())
        assertEquals(2, result.skippedCommentCount)
        assertEquals(2, result.skippedDuplicateCount)
    }
}
