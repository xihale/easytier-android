package com.easytier.android.util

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
    fun `parseBatch on 1000 lines avoids per-line whitespace regex compilation overhead`() {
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

        // Warm up JIT for both paths.
        repeat(10) {
            assertEquals(lineCount, CustomHosts.parseBatch(batchText).entries.size)
            assertEquals(lineCount, parseBatchWithPerLineRegex(batchText).entries.size)
        }

        // Interleave paired rounds and let the optimized path win a supermajority of pairs:
        // per-line Regex compilation loses nearly every round, while transient GC or
        // scheduler jitter under parallel test load can invert only a few.
        var optimizedWins = 0
        var optimizedResult: CustomHosts.BatchParseResult? = null
        repeat(20) {
            val t0 = System.nanoTime()
            optimizedResult = CustomHosts.parseBatch(batchText)
            val optimizedNanos = System.nanoTime() - t0

            val t1 = System.nanoTime()
            parseBatchWithPerLineRegex(batchText)
            val baselineNanos = System.nanoTime() - t1

            if (optimizedNanos < baselineNanos) optimizedWins++
        }

        val finalResult = requireNotNull(optimizedResult)
        assertEquals(lineCount, finalResult.entries.size)
        assertTrue(finalResult.invalidLines.isEmpty())
        assertTrue(
            "Expected precompiled WHITESPACE_REGEX to win most paired rounds, won $optimizedWins/20",
            optimizedWins >= 15,
        )
    }
}
