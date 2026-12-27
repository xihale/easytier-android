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
}
