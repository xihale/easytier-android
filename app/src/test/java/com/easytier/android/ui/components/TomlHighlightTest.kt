package com.easytier.android.ui.screens.toml

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class TomlHighlightTest {
    private val palette = DarkTomlPalette

    private fun coloredRanges(
        s: String,
        color: Color,
    ) = highlightTomlThemed(s, palette)
        .spanStyles
        .filter { it.item.color == color }
        .map { s.substring(it.start, it.end) }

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
}
