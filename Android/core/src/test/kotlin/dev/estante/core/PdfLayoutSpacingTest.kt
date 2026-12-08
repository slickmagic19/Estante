package dev.estante.core

import dev.estante.core.pdf.PdfLayout
import dev.estante.core.pdf.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Word spaces come from the gaps between runs, and getting them wrong is what
 * makes reflowed text look unlike the page: `ofN`, `[ 35]`, `word ,`.
 */
class PdfLayoutSpacingTest {

    private fun run(x: Float, text: String, width: Float, font: Int = 1, size: Float = 10f) =
        TextRun(x = x, y = 700f, size = size, text = text, width = width, fontId = font)

    private fun text(vararg runs: TextRun): String =
        PdfLayout.paragraphs(runs.toList()).joinToString(" ") { it.text }

    @Test
    fun `a change of font is a word space even at a narrow gap`() {
        // "of" in the roman face, then an italic N a hair further along.
        val runs = arrayOf(
            run(x = 100f, text = "of", width = 8f, font = 1),
            run(x = 108.6f, text = "N", width = 7f, font = 2),
        )
        assertEquals("of N", text(*runs))
    }

    @Test
    fun `one font broken into pieces stays one word`() {
        val runs = arrayOf(
            run(x = 100f, text = "dif", width = 12f),
            run(x = 112f, text = "ficult", width = 30f),
        )
        assertEquals("difficult", text(*runs))
    }

    @Test
    fun `punctuation does not collect a space`() {
        val bracket = arrayOf(
            run(x = 100f, text = "[", width = 3.3f),
            run(x = 102f, text = "35", width = 9f),
        )
        assertEquals("[35", text(*bracket))

        val comma = arrayOf(
            run(x = 100f, text = "word", width = 22f),
            run(x = 122.4f, text = ",", width = 2.5f),
        )
        assertEquals("word,", text(*comma))
    }

    @Test
    fun `a real gap between words in one font is a space`() {
        val runs = arrayOf(
            run(x = 100f, text = "one", width = 17f),
            run(x = 120f, text = "two", width = 17f),
        )
        assertEquals("one two", text(*runs))
    }
}
