package com.easytier.android.core.diagnostics

import com.easytier.android.core.toml.TomlImporter
import com.easytier.android.core.validation.ConfigValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    @Test
    fun `redacts closed double and single quoted secrets with escaped quotes and preserves delimiters`() {
        assertEquals(
            """secret="[REDACTED]"""",
            LogRedactor.redactPreSorted("""secret="a\"b"""", emptyList()),
        )
        assertEquals(
            """secret='[REDACTED]'""",
            LogRedactor.redactPreSorted("""secret='a\'b'""", emptyList()),
        )
        assertEquals(
            """secret="[REDACTED]"""",
            LogRedactor.redactPreSorted("""secret="a\\"""", emptyList()),
        )
        assertEquals(
            """secret="[REDACTED]"""",
            LogRedactor.redactPreSorted("""secret="a\\\"b"""", emptyList()),
        )
        assertEquals(
            """secret="[REDACTED]"""",
            LogRedactor.redactPreSorted("""secret="a'b"""", emptyList()),
        )
        assertEquals(
            """secret='[REDACTED]'""",
            LogRedactor.redactPreSorted("""secret='a"b'""", emptyList()),
        )
        assertEquals(
            """secret="[REDACTED]"""",
            LogRedactor.redactPreSorted("""secret=""""", emptyList()),
        )
        assertEquals(
            """secret='[REDACTED]'""",
            LogRedactor.redactPreSorted("""secret=''""", emptyList()),
        )
        assertEquals(
            """"network_secret": "[REDACTED]"""",
            LogRedactor.redactPreSorted(""""network_secret": "val\"ue"""", emptyList()),
        )
        assertEquals(
            """'api_key': '[REDACTED]'""",
            LogRedactor.redactPreSorted("""'api_key': 'val\'ue'""", emptyList()),
        )
    }

    @Test
    fun `unclosed quoted secret does not swallow quotes on subsequent lines`() {
        val multiline = "secret=\"unclosed\nother=\"visible\""
        val redacted = LogRedactor.redactPreSorted(multiline, emptyList(), maxLength = 0)
        assertTrue(redacted.contains("""other="visible""""))
    }

    @Test
    fun `unclosed quoted secrets with many backslashes complete in linear time`() {
        val inputs =
            listOf(
                """secret="""" + "\\".repeat(50),
                """secret="""" + "\\".repeat(100),
                """secret="""" + "\\".repeat(101),
                """secret='""" + "\\".repeat(50),
                """secret='""" + "\\".repeat(100),
                """secret='""" + "\\".repeat(101),
                """network_secret = """" + "\\".repeat(200),
                """network_secret = '""" + "\\".repeat(200),
            )

        // Warm up regex engine
        LogRedactor.redactPreSorted("""secret="warmup"""", emptyList())

        for (input in inputs) {
            val startNs = System.nanoTime()
            val output = LogRedactor.redactPreSorted(input, emptyList())
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            assertTrue(
                "Expected linear-time redaction for input length ${input.length}, took ${elapsedMs}ms",
                elapsedMs < 50.0,
            )
            assertFalse(output.isEmpty())
        }
    }

    @Test
    fun `diagnostic log store append handles imported network name with unclosed quoted backslashes in linear time`() {
        for (backslashCount in listOf(38, 100)) {
            val toml =
                "[network_identity]\n" +
                    "network_name = 'secret=\"" + "\\".repeat(backslashCount) + "'\n" +
                    "[[peer]]\n" +
                    "uri = \"tcp://public.easytier.cn:11010\"\n"
            val parsed = TomlImporter.parseWithWarnings(toml).getOrThrow()
            assertTrue(ConfigValidator.validate(parsed.config, emptySet()).isEmpty())

            val store = DiagnosticLogStore()
            val startNs = System.nanoTime()
            store.append(
                DiagnosticLogLevel.INFO,
                "EasyTierEngine",
                "启动实例 ${parsed.config.networkName}",
                0L,
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            assertTrue(
                "Expected linear-time redaction for N=$backslashCount, took ${elapsedMs}ms",
                elapsedMs < 200.0,
            )
        }
    }
}
