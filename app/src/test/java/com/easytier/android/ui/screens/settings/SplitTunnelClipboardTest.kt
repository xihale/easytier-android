package com.easytier.android.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SplitTunnelClipboardTest {
    @Test
    fun `formatSplitTunnelPackages sorts alphabetically deduplicates and joins with newlines`() {
        val formatted =
            formatSplitTunnelPackages(
                listOf(
                    "com.gamma.mail",
                    "com.alpha.bank",
                    "  com.beta.chat  ",
                    "com.alpha.bank",
                    "",
                ),
            )
        assertEquals(
            "com.alpha.bank\ncom.beta.chat\ncom.gamma.mail",
            formatted,
        )
    }

    @Test
    fun `parseSplitTunnelPackages splits on whitespace commas and semicolons and keeps valid package names`() {
        val raw =
            """
            com.gamma.mail, com.alpha.bank;
            com.beta.chat
            not_a_package
            https://example.com
            .leading.dot
            trailing.dot.
            com..double
            123.numeric.start
            not_a_package
            cn.10086.app
            com.alpha.bank
            """.trimIndent()

        assertEquals(
            ParsedSplitTunnelPackages(
                valid = listOf("com.gamma.mail", "com.alpha.bank", "com.beta.chat", "cn.10086.app"),
                invalidCount = 6,
            ),
            parseSplitTunnelPackages(raw),
        )
    }

    @Test
    fun `parseSplitTunnelPackages returns empty valid list and counts distinct invalid tokens`() {
        assertEquals(
            ParsedSplitTunnelPackages(valid = emptyList(), invalidCount = 0),
            parseSplitTunnelPackages("   \n\t,;  "),
        )
        assertEquals(
            ParsedSplitTunnelPackages(valid = emptyList(), invalidCount = 3),
            parseSplitTunnelPackages("hello world 12345 hello"),
        )
    }

    @Test
    fun `matchInstalledPackages filters installed apps excludes host app and counts skipped`() {
        val installed =
            listOf(
                InstalledAppItem("com.alpha.bank", "Alpha Bank", isSystemApp = false),
                InstalledAppItem("com.beta.chat", "Beta Chat", isSystemApp = false),
                InstalledAppItem("com.easytier.android", "EasyTier", isSystemApp = false),
            )

        val result =
            matchInstalledPackages(
                parsedPackages =
                    listOf(
                        "com.alpha.bank",
                        "com.missing.one",
                        "com.easytier.android",
                        "com.beta.chat",
                        "com.missing.two",
                        "com.alpha.bank",
                    ),
                installedApps = installed,
                selfPackageName = "com.easytier.android",
            )

        assertEquals(setOf("com.alpha.bank", "com.beta.chat"), result.matched)
        assertEquals(3, result.skippedCount)
    }
}
