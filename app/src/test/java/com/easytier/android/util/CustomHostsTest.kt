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
    fun `parseBatch on 1000 lines avoids per-line regex compilation overhead`() {
        val lineCount = 1_000
        val text =
            buildString(lineCount * 36) {
                for (i in 0 until lineCount) {
                    val c = i / 250
                    val d = (i % 250) + 1
                    append("10.0.")
                    append(c)
                    append('.')
                    append(d)
                    append("  host-")
                    append(i)
                    append(".local  alias-")
                    append(i)
                    append(".lan # comment ")
                    append(i)
                    append('\n')
                }
            }

        fun parseBatchWithPerLineRegex(rawText: String): CustomHosts.BatchParseResult {
            val entries = mutableListOf<String>()
            val invalidLines = mutableListOf<Pair<Int, String>>()
            rawText.lineSequence().forEachIndexed { index, raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#')) return@forEachIndexed
                val body = trimmed.substringBefore('#').trim()
                val parts = if (body.isEmpty()) emptyList() else body.split(Regex("\\s+"))
                val valid =
                    parts.size >= 2 &&
                        CustomHosts.isValidIp(parts[0]) &&
                        parts.drop(1).all(CustomHosts::isValidDomain)
                if (valid) {
                    entries += trimmed
                } else {
                    invalidLines += (index + 1) to trimmed
                }
            }
            return CustomHosts.BatchParseResult(entries = entries, invalidLines = invalidLines)
        }

        // Verify exact result parity on all 1,000 lines.
        val optimizedResult = CustomHosts.parseBatch(text)
        val baselineResult = parseBatchWithPerLineRegex(text)
        assertEquals(lineCount, optimizedResult.entries.size)
        assertTrue(optimizedResult.invalidLines.isEmpty())
        assertEquals(baselineResult, optimizedResult)

        // Warmup JVM JIT before timing.
        repeat(10) {
            CustomHosts.parseBatch(text)
            parseBatchWithPerLineRegex(text)
        }

        val iterations = 25
        val baselineStart = System.nanoTime()
        repeat(iterations) {
            parseBatchWithPerLineRegex(text)
        }
        val baselineNanos = System.nanoTime() - baselineStart

        val optimizedStart = System.nanoTime()
        repeat(iterations) {
            CustomHosts.parseBatch(text)
        }
        val optimizedNanos = System.nanoTime() - optimizedStart

        assertTrue(
            "Expected precompiled WHITESPACE_REGEX parseBatch (${optimizedNanos / 1_000_000}ms) " +
                "to be faster than per-line Regex compilation (${baselineNanos / 1_000_000}ms)",
            optimizedNanos < baselineNanos,
        )
    }
}
