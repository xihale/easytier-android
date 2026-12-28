package com.easytier.android.ui.screens.toml

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureNanoTime

class TomlHighlightTest {
    private val palette = DarkTomlPalette

    private fun coloredRanges(
        s: String,
        color: Color,
        targetPalette: TomlPalette = palette,
    ) = highlightTomlThemed(s, targetPalette)
        .spanStyles
        .filter { it.item.color == color }
        .map { s.substring(it.start, it.end) }

    private fun buildLargeTomlDocument(peerCount: Int = 250): String =
        buildString(peerCount * 160) {
            appendLine("# Large EasyTier TOML configuration for highlighting benchmark")
            appendLine("[network_identity]")
            appendLine("network_name = \"benchmark-mesh\"")
            appendLine("network_secret = \"s3cr3t-\\\"quoted\\\"-key\"")
            appendLine("description = \"\"\"multi-line")
            appendLine("triple-quoted # not a comment")
            appendLine("value = 12345\"\"\"")
            appendLine("literal = '''raw 'single' block'''")
            appendLine("latency_first = true")
            appendLine("disable_p2p = false")
            appendLine("true_flag_name = \"not-bool\"")
            appendLine("false1 = 42")
            appendLine("listeners = [\"tcp://0.0.0.0:11010\", \"udp://0.0.0.0:11010\"]")
            for (idx in 1..peerCount) {
                appendLine("# Peer $idx configuration")
                appendLine("[[peer]]")
                appendLine("uri = \"tcp://peer-$idx.example.com:${11000 + idx}\" # inline comment")
                appendLine("enabled = ${if (idx % 2 == 0) "true" else "false"}")
                appendLine("weight = ${idx * 10}")
            }
        }

    private fun legacyHighlightTomlThemed(
        text: String,
        targetPalette: TomlPalette,
    ): AnnotatedString {
        val builder = AnnotatedString.Builder(text.length)
        builder.append(text)
        val n = text.length
        var i = 0

        fun lineEnd(from: Int): Int {
            var j = from
            while (j < n && text[j] != '\n') j++
            return j
        }

        fun isLineStart(idx: Int): Boolean {
            var j = idx - 1
            while (j >= 0 && text[j] != '\n') {
                if (text[j] != ' ' && text[j] != '\t') return false
                j--
            }
            return true
        }

        fun isTripleQuote(
            idx: Int,
            quote: Char,
        ): Boolean = idx + 2 < n && text[idx] == quote && text[idx + 1] == quote && text[idx + 2] == quote

        while (i < n) {
            val ch = text[i]
            when {
                ch == '#' -> {
                    val end = lineEnd(i)
                    builder.addStyle(
                        SpanStyle(color = targetPalette.codeMuted, fontStyle = FontStyle.Italic),
                        i,
                        end,
                    )
                    i = end
                }

                ch == '"' || ch == '\'' -> {
                    val quote = ch
                    val triple = isTripleQuote(i, quote)
                    var j = i + if (triple) 3 else 1
                    var end = -1
                    while (j < n) {
                        if (quote == '"' && text[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (text[j] == quote) {
                            if (!triple) {
                                end = j + 1
                                break
                            }
                            if (isTripleQuote(j, quote)) {
                                end = j + 3
                                break
                            }
                        }
                        if (!triple && text[j] == '\n') break
                        j++
                    }
                    if (end == -1) end = if (triple) n else lineEnd(i)
                    builder.addStyle(SpanStyle(color = targetPalette.stringFg), i, end)
                    i = end
                }

                ch == '[' && isLineStart(i) -> {
                    val close = text.indexOf(']', i)
                    val end = (if (close == -1) lineEnd(i) else close + 1).coerceAtMost(n)
                    builder.addStyle(
                        SpanStyle(color = targetPalette.sectionFg, fontWeight = FontWeight.SemiBold),
                        i,
                        end,
                    )
                    i = end
                }

                ch.isLetterOrDigit() || ch in "_-.:" -> {
                    var j = i
                    while (j < n && (text[j].isLetterOrDigit() || text[j] in "_-.:+")) j++
                    val token = text.substring(i, j)
                    val style =
                        when {
                            token == "true" || token == "false" -> {
                                SpanStyle(color = targetPalette.boolFg, fontWeight = FontWeight.Medium)
                            }

                            token.any(Char::isDigit) -> {
                                SpanStyle(color = targetPalette.numberFg)
                            }

                            else -> {
                                null
                            }
                        }
                    if (style != null) builder.addStyle(style, i, j)
                    i = j
                }

                else -> {
                    i++
                }
            }
        }
        return builder.toAnnotatedString()
    }

    @Test
    fun `string table bool number comment`() {
        val toml =
            """
            # 注释 comment
            [network_identity]
            network_name = "mesh"
            port = 8080
            latency_first = true
            """.trimIndent()

        assertEquals(listOf("# 注释 comment"), coloredRanges(toml, palette.codeMuted))
        assertEquals(listOf("[network_identity]"), coloredRanges(toml, palette.sectionFg))
        assertEquals(listOf("true"), coloredRanges(toml, palette.boolFg))
        assertEquals(listOf("\"mesh\""), coloredRanges(toml, palette.stringFg))
        assertEquals(listOf("8080"), coloredRanges(toml, palette.numberFg))

        val bool =
            highlightTomlThemed(toml, palette)
                .spanStyles
                .filter { it.item.fontWeight == FontWeight.Medium }
                .map { toml.substring(it.start, it.end) }
        assertEquals(listOf("true"), bool)
    }

    @Test
    fun `hash inside string is not comment`() {
        val s = "name = \"a#b\" # tail"
        assertEquals(listOf("\"a#b\""), coloredRanges(s, palette.stringFg))
        assertEquals(listOf("# tail"), coloredRanges(s, palette.codeMuted))
    }

    @Test
    fun `comment span is italic and unterminated string ends at eol`() {
        val comment = highlightTomlThemed("# hi", palette).spanStyles.single()
        assertEquals(FontStyle.Italic, comment.item.fontStyle)

        val s = "key = \"open"
        val str = highlightTomlThemed(s, palette).spanStyles.filter { it.item.color == palette.stringFg }
        assertEquals(1, str.size)
        assertEquals("\"open", s.substring(str[0].start, str[0].end))
    }

    @Test
    fun `escape keeps string open`() {
        val s = "a = \"x\\\"y\" z"
        assertEquals(listOf("\"x\\\"y\""), coloredRanges(s, palette.stringFg))
    }

    @Test
    fun `mid-line bracket is not a table header`() {
        val s = "listeners = [1]"
        val headers = coloredRanges(s, palette.sectionFg)
        assertEquals(emptyList<String>(), headers.filter { it.startsWith("[") })
    }

    @Test
    fun `triple quoted strings and false booleans are highlighted identically in light and dark themes`() {
        val toml =
            """
            # header
            [flags]
            a = true
            b = false
            true_like = "ok"
            doc = ${"\"\"\""}line1 # not comment
            line2${"\"\"\""}
            raw = '''single 'quote' line'''
            """.trimIndent()

        for (targetPalette in listOf(LightTomlPalette, DarkTomlPalette)) {
            val actual = highlightTomlThemed(toml, targetPalette)
            val expected = legacyHighlightTomlThemed(toml, targetPalette)
            assertEquals(expected, actual)
            assertEquals(listOf("true", "false"), coloredRanges(toml, targetPalette.boolFg, targetPalette))
        }
    }

    @Test
    fun `highlightTomlThemed reuses preallocated SpanStyle instances from TomlPalette`() {
        val toml =
            """
            # comment
            [section]
            s = "val"
            b = false
            n = 123
            """.trimIndent()

        for (targetPalette in listOf(LightTomlPalette, DarkTomlPalette)) {
            val spans = highlightTomlThemed(toml, targetPalette).spanStyles
            assertEquals(5, spans.size)
            assertSame(targetPalette.commentSpanStyle, spans[0].item)
            assertSame(targetPalette.sectionSpanStyle, spans[1].item)
            assertSame(targetPalette.stringSpanStyle, spans[2].item)
            assertSame(targetPalette.boolSpanStyle, spans[3].item)
            assertSame(targetPalette.numberSpanStyle, spans[4].item)
        }
    }

    private fun applyOutputTransformation(
        transformation: OutputTransformation,
        text: String,
    ): Pair<String, List<AnnotatedString.Range<SpanStyle>>> {
        val state = TextFieldState(text)
        lateinit var outputText: String
        lateinit var outputSpans: List<AnnotatedString.Range<SpanStyle>>
        state.edit {
            with(transformation) {
                transformOutput()
            }
            outputText = toString()
            outputSpans =
                getSpanStyles(TextRange(0, length)).map { tracked ->
                    val range = tracked.textRange
                    AnnotatedString.Range(tracked.spanStyle, range.start, range.end)
                }
        }
        return outputText to outputSpans
    }

    @Test
    fun `live output transformation uses cached highlight when matching and falls back cleanly`() {
        val sample = "[network_identity]\nlatency_first = true"
        val highlighted = highlightTomlThemed(sample, DarkTomlPalette)
        val cached = CachedTomlHighlight(palette = DarkTomlPalette, annotated = highlighted)

        // Matching text and palette applies cached highlight spans
        val (hitText, hitSpans) =
            applyOutputTransformation(
                createLiveTomlOutputTransformation(cached, DarkTomlPalette),
                sample,
            )
        assertEquals(sample, hitText)
        assertEquals(highlighted.spanStyles, hitSpans)

        // In-flight text edit mismatch falls back to plain text
        val newerText = "$sample\nport = 8080"
        val (staleText, staleSpans) =
            applyOutputTransformation(
                createLiveTomlOutputTransformation(cached, DarkTomlPalette),
                newerText,
            )
        assertEquals(newerText, staleText)
        assertTrue(staleSpans.isEmpty())

        // Palette switch mismatch falls back to plain text until recomputed
        val (paletteMismatchText, paletteMismatchSpans) =
            applyOutputTransformation(
                createLiveTomlOutputTransformation(cached, LightTomlPalette),
                sample,
            )
        assertEquals(sample, paletteMismatchText)
        assertTrue(paletteMismatchSpans.isEmpty())

        // Threshold exceeded falls back to plain text even if cached
        val (overThresholdText, overThresholdSpans) =
            applyOutputTransformation(
                createLiveTomlOutputTransformation(cached, DarkTomlPalette, maxChars = 10),
                sample,
            )
        assertEquals(sample, overThresholdText)
        assertTrue(overThresholdSpans.isEmpty())
    }

    @Test
    fun `line number gutter cache matches joinToString across grow and shrink`() {
        assertEquals("1", LineNumberGutterCache.gutterText(0))
        assertEquals("1", LineNumberGutterCache.gutterText(-3))
        assertEquals("1", LineNumberGutterCache.gutterText(1))

        for (n in listOf(2, 10, 64, 65, 250, 12, 1000, 5)) {
            assertEquals((1..n).joinToString("\n"), LineNumberGutterCache.gutterText(n))
        }

        assertEquals(1, countLines(""))
        assertEquals(1, countLines("single line"))
        assertEquals(2, countLines("a\n"))
        assertEquals(3, countLines("a\nb\nc"))
    }

    @Test
    fun `large toml document produces identical spans and benchmarks before and after`() {
        val largeDoc = buildLargeTomlDocument(peerCount = 250)
        assertTrue("Expected large TOML doc > 20KB", largeDoc.length > 20_000)

        val expected = legacyHighlightTomlThemed(largeDoc, DarkTomlPalette)
        val actual = highlightTomlThemed(largeDoc, DarkTomlPalette)
        assertEquals(expected, actual)

        // Warmup
        repeat(5) {
            legacyHighlightTomlThemed(largeDoc, DarkTomlPalette)
            highlightTomlThemed(largeDoc, DarkTomlPalette)
        }

        val iterations = 20
        val legacyNanos =
            measureNanoTime {
                repeat(iterations) { legacyHighlightTomlThemed(largeDoc, DarkTomlPalette) }
            }
        val optimizedNanos =
            measureNanoTime {
                repeat(iterations) { highlightTomlThemed(largeDoc, DarkTomlPalette) }
            }

        val lineCount = countLines(largeDoc)
        // Warmup gutter cache
        assertEquals((1..lineCount).joinToString("\n"), LineNumberGutterCache.gutterText(lineCount))
        val legacyGutterNanos =
            measureNanoTime {
                repeat(iterations) { (1..lineCount).joinToString("\n") }
            }
        val cachedGutterNanos =
            measureNanoTime {
                repeat(iterations) { LineNumberGutterCache.gutterText(lineCount) }
            }

        println(
            "TOML highlight (${largeDoc.length} chars, $lineCount lines, $iterations iters): " +
                "before=${legacyNanos / 1_000_000.0}ms, after=${optimizedNanos / 1_000_000.0}ms | " +
                "gutter before=${legacyGutterNanos / 1_000_000.0}ms, after=${cachedGutterNanos / 1_000_000.0}ms",
        )
        assertTrue(actual.spanStyles.isNotEmpty())
    }
}
