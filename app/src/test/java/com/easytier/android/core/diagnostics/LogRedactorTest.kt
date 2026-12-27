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
                "dhcp = false\nipv4 = \"10.126.126.1/24\"\n[network_identity]\nnetwork_name = 'secret=\"" +
                    "\\".repeat(backslashCount) + "'\n"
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

    @Test
    fun `redacts all five secret pattern families and mixed-case variants`() {
        val cases =
            listOf(
                // Quoted key-value variants (all key branches + mixed case)
                """network_secret = "s1"""" to """network_secret = "[REDACTED]"""",
                """network-secret: 's2'""" to """network-secret: '[REDACTED]'""",
                """NETWORKSECRET="s3"""" to """NETWORKSECRET="[REDACTED]"""",
                """PassWord = "p1"""" to """PassWord = "[REDACTED]"""",
                """PASSWD='p2'""" to """PASSWD='[REDACTED]'""",
                """SeCrEt: "s4"""" to """SeCrEt: "[REDACTED]"""",
                """ToKeN="t1"""" to """ToKeN="[REDACTED]"""",
                """API_KEY: "k1"""" to """API_KEY: "[REDACTED]"""",
                """api-key='k2'""" to """api-key='[REDACTED]'""",
                """private_key="pk1"""" to """private_key="[REDACTED]"""",
                """access-token="at1"""" to """access-token="[REDACTED]"""",
                """refresh_token='rt1'""" to """refresh_token='[REDACTED]'""",
                """client_secret="cs1"""" to """client_secret="[REDACTED]"""",
                // Unquoted key-value variants
                "network_secret=my_net_secret" to "network_secret=[REDACTED]",
                "password: hunter2, user=alice" to "password: [REDACTED], user=alice",
                "PASSWD=rawpass; next=ok" to "PASSWD=[REDACTED]; next=ok",
                "api-key=ak_live_98765" to "api-key=[REDACTED]",
                "Private_Key: priv_val_123" to "Private_Key: [REDACTED]",
                "access_token=eyJabc123" to "access_token=[REDACTED]",
                "refresh-token=ref_999" to "refresh-token=[REDACTED]",
                "client-secret=cs_xyz" to "client-secret=[REDACTED]",
                // CLI flag variants
                "easytier --network-secret mypass --peers tcp://1.2.3.4:11010" to
                    "easytier --network-secret [REDACTED] --peers tcp://1.2.3.4:11010",
                "cmd --PASSWORD secret123" to "cmd --PASSWORD [REDACTED]",
                "cmd --passwd pw456" to "cmd --passwd [REDACTED]",
                "cmd --Secret s789" to "cmd --Secret [REDACTED]",
                "cmd --ToKeN tok_abc" to "cmd --ToKeN [REDACTED]",
                "cmd --api_key ak_001" to "cmd --api_key [REDACTED]",
                "cmd --private-key pk_002" to "cmd --private-key [REDACTED]",
                // Bearer variants
                "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc-123" to "Authorization: Bearer [REDACTED]",
                "header: BeArEr AbC_123+/" to "header: BeArEr [REDACTED]",
                // URL credentials variants (including multiple ://)
                "connecting to https://alice:p4ssw0rd@relay.example.com:443/ws" to
                    "connecting to https://[REDACTED]@relay.example.com:443/ws",
                "fallback udp://public.example.com:11010 then tcp://u:p@backup.example.com:11010" to
                    "fallback udp://public.example.com:11010 then tcp://[REDACTED]@backup.example.com:11010",
            )

        for ((input, expected) in cases) {
            assertEquals("Failed for input: $input", expected, LogRedactor.redactPreSorted(input, emptyList()))
        }
    }

    @Test
    fun `preserves ordinary lines with false-positive markers`() {
        val unchangedCases =
            listOf(
                "Peer 10.144.144.2 handshake succeeded in 14ms via udp://relay.example.com:11010",
                "TUN route synced: 10.144.144.0/24 mtu=1380 activePeers=6",
                """display_name = "My Mesh" note='ok'""",
                "easytier-core --ipv4 10.126.126.1 --mtu 1380 --no-tun",
                "contact admin@example.com for https://docs.easytier.cn/guide",
                "bearerless connection established over tcp://relay.example.com:11010",
                "http://",
                "key without separator or flag",
                "secret value without equals or colon",
                "token [REDACTED] already clean",
            )

        for (line in unchangedCases) {
            assertEquals(line, LogRedactor.redactPreSorted(line, emptyList()))
        }
    }

    @Test
    fun `guarded redactPreSorted matches unguarded regex passes across diverse inputs`() {
        val secrets = LogRedactor.prepareSecrets(listOf("my-plain-secret", "secret"))
        val corpus =
            listOf(
                "",
                "plain log line without any markers",
                "Peer 10.144.144.2 handshake succeeded in 14ms via udp://relay.example.com:11010",
                "TUN route synced: 10.144.144.0/24 mtu=1380 activePeers=6",
                """toml: network_secret = "raw-toml-secret" token=abc123xyz Authorization: Bearer eyJ123 https://alice:p4ss@relay.example.com/ws""",
                """mixed: "API_KEY": 'k_123' --Private_Key pk_456 BeArEr tok_789""",
                "plaintext secret=my-plain-secret and token=other_tok",
                "only plaintext my-plain-secret here",
                "user@host before https://example.com/path",
                "https://example.com/path and ws://user:pass@relay.example.com/ws",
                "already redacted: token=[REDACTED] --secret [REDACTED]",
                """quoted then unquoted: secret="abc" password=def""",
                "easytier --network-name demo --mtu 1380",
                "a".repeat(LogRedactor.MAX_LINE_LENGTH + 50),
            )

        for (sortedSecrets in listOf(emptyList(), secrets)) {
            for (input in corpus) {
                val expected = unguardedRedactPreSorted(input, sortedSecrets, LogRedactor.MAX_LINE_LENGTH)
                val actual = LogRedactor.redactPreSorted(input, sortedSecrets, LogRedactor.MAX_LINE_LENGTH)
                assertEquals(
                    "Parity mismatch for secrets=$sortedSecrets input=$input",
                    expected,
                    actual,
                )
            }
        }
    }

    @Test
    fun `benchmark 4000 non-secret logcat lines shows fast-path speedup`() {
        val templates =
            listOf(
                "Peer 10.144.144.2 handshake succeeded in 14ms via udp://relay.example.com:11010",
                "TUN route synced: 10.144.144.0/24 mtu=1380 activePeers=6",
                "Heartbeat ok rtt=22ms rx=1048576 tx=524288",
                "NAT type detected: FullCone external=203.0.113.5:51820",
                "easytier-core --ipv4 10.126.126.1/24 --dev-name tun0",
                """state transition: "CONNECTING" -> "RUNNING" elapsed=128ms""",
                "DNS query resolved for mesh.internal in 3ms",
                "contact support@example.com docs=https://easytier.cn",
            )
        val lines = List(4_000) { i -> "${templates[i % templates.size]} seq=$i" }

        // Warmup JIT
        repeat(3) {
            for (line in lines) {
                LogRedactor.redactPreSorted(line, emptyList())
                unguardedRedactPreSorted(line, emptyList(), LogRedactor.MAX_LINE_LENGTH)
            }
        }

        val iterations = 5
        var guardedChecksum = 0
        val guardedStartNs = System.nanoTime()
        repeat(iterations) {
            for (line in lines) {
                guardedChecksum += LogRedactor.redactPreSorted(line, emptyList()).length
            }
        }
        val guardedElapsedMs = (System.nanoTime() - guardedStartNs) / 1_000_000.0

        var unguardedChecksum = 0
        val unguardedStartNs = System.nanoTime()
        repeat(iterations) {
            for (line in lines) {
                unguardedChecksum += unguardedRedactPreSorted(line, emptyList(), LogRedactor.MAX_LINE_LENGTH).length
            }
        }
        val unguardedElapsedMs = (System.nanoTime() - unguardedStartNs) / 1_000_000.0

        assertEquals(unguardedChecksum, guardedChecksum)
        val speedup = unguardedElapsedMs / guardedElapsedMs
        println(
            "LOG_REDACTOR_BENCHMARK: 4000x$iterations non-secret lines: " +
                "guarded=${"%.2f".format(guardedElapsedMs)}ms, " +
                "unguarded=${"%.2f".format(unguardedElapsedMs)}ms, " +
                "speedup=${"%.2f".format(speedup)}x",
        )
        assertTrue(
            "Expected guarded redactPreSorted (${guardedElapsedMs}ms) to be faster than unguarded (${unguardedElapsedMs}ms)",
            guardedElapsedMs < unguardedElapsedMs,
        )
    }

    private fun unguardedRedactPreSorted(
        input: String,
        sortedSecrets: List<String>,
        maxLength: Int,
    ): String {
        if (input.isEmpty()) return input

        var result = input
        for (secret in sortedSecrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, LogRedactor.REDACTED)
            }
        }

        result =
            UNGUARDED_QUOTED_SECRET_REGEX.replace(result) { match ->
                val quote = match.groupValues[2].first()
                "${match.groupValues[1]}$quote${LogRedactor.REDACTED}$quote"
            }
        result =
            UNGUARDED_UNQUOTED_SECRET_REGEX.replace(result) { match ->
                val rawValue = match.groupValues[2]
                if (rawValue == LogRedactor.REDACTED) match.value else "${match.groupValues[1]}${LogRedactor.REDACTED}"
            }
        result =
            UNGUARDED_CLI_SECRET_REGEX.replace(result) { match ->
                val rawValue = match.groupValues[2]
                if (rawValue == LogRedactor.REDACTED) match.value else "${match.groupValues[1]}${LogRedactor.REDACTED}"
            }
        result =
            UNGUARDED_BEARER_REGEX.replace(result) { match ->
                "${match.groupValues[1]}${LogRedactor.REDACTED}"
            }
        result =
            UNGUARDED_URL_CREDENTIALS_REGEX.replace(result) { match ->
                "${match.groupValues[1]}${LogRedactor.REDACTED}${match.groupValues[3]}"
            }

        return if (maxLength > 0) LogRedactor.truncate(result, maxLength) else result
    }

    private companion object {
        val UNGUARDED_QUOTED_SECRET_REGEX =
            Regex(
                pattern =
                    """(?i)(["']?(?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|""" +
                        """private[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret)["']?\s*[:=]\s*)""" +
                        """("(?:\\.|[^"\\\r\n])*+"|'(?:\\.|[^'\\\r\n])*+')""",
            )

        val UNGUARDED_UNQUOTED_SECRET_REGEX =
            Regex(
                pattern =
                    """(?i)((?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|""" +
                        """private[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret)\s*[:=]\s*)""" +
                        """([^\s,;}\]'"`]+)""",
            )

        val UNGUARDED_CLI_SECRET_REGEX =
            Regex(
                pattern =
                    """(?i)(--(?:network[_-]?secret|password|passwd|secret|token|api[_-]?key|private[_-]?key)\s+)([^\s]+)""",
            )

        val UNGUARDED_BEARER_REGEX =
            Regex(
                pattern = """(?i)(bearer\s+)([A-Za-z0-9._~+/=-]+)""",
            )

        val UNGUARDED_URL_CREDENTIALS_REGEX =
            Regex(
                pattern = """([A-Za-z][A-Za-z0-9+.-]*://)([^/\s:@]+:[^/\s@]+)(@)""",
            )
    }
}
