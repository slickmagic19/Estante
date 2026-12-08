package dev.estante.core

import dev.estante.core.text.ParagraphStyle
import dev.estante.core.txt.TxtReader
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TxtTest {

    @Test
    fun `hard-wrapped prose is reflowed but paragraphs stay apart`() {
        val paragraphs = TxtReader.paragraphsFromText("One line\nand its continuation.\n\nSecond paragraph.")
        assertEquals(listOf("One line and its continuation.", "Second paragraph."), paragraphs.map { it.text })
    }

    @Test
    fun `indented text keeps its layout and is marked verbatim`() {
        val paragraphs = TxtReader.paragraphsFromText("    Two spaces in.\n    Still indented.")
        assertEquals(ParagraphStyle.Verbatim, paragraphs.single().style)
        assertEquals("    Two spaces in.\n    Still indented.", paragraphs.single().text)
    }

    @Test
    fun `columnar text with internal runs of spaces is kept`() {
        val paragraphs = TxtReader.paragraphsFromText("Name      Value\nAlpha     1")
        assertEquals(ParagraphStyle.Verbatim, paragraphs.single().style)
        assertTrue(paragraphs.single().text.contains("Name      Value"))
    }

    @Test
    fun `a single line is its own paragraph`() {
        val paragraphs = TxtReader.paragraphsFromText("Just one line.")
        assertEquals(ParagraphStyle.Body, paragraphs.single().style)
        assertEquals("Just one line.", paragraphs.single().text)
    }

    @Test
    fun `windows line endings are normalised`() {
        val paragraphs = TxtReader.paragraphsFromText("A\r\nB\r\n\r\nC")
        assertEquals(listOf("A B", "C"), paragraphs.map { it.text })
    }

    @Test
    fun `a long text file is split into page-sized chapters`() {
        val text = (1..60).joinToString("\n\n") { "Paragraph $it." }
        val book = TxtReader.paragraphsFromText(text)
        assertEquals(60, book.size)

        val dir = Fixtures.tempDir()
        val file = File(dir, "long.txt").apply { writeText(text) }
        val opened = TxtReader.open(file)
        assertEquals(3, opened.chapters.size)
        assertEquals("Paragraph 1.", opened.chapters[0].paragraphs[0].text)
    }

    @Test
    fun `the western fixture keeps accents and indentation`() {
        val book = TxtReader.open(Fixtures.resource("txt-western.txt"))
        val text = book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.contains("Café au lait"))
        assertTrue(text.contains("façade"))
        assertTrue(text.contains("    This line is indented on purpose."))
        val verbatim = book.chapters.flatMap { it.paragraphs }.first { it.style == ParagraphStyle.Verbatim }
        assertTrue(verbatim.text.contains("This line is indented on purpose."))
    }

    @Test
    fun `the utf16 fixture opens without losing a character`() {
        val book = TxtReader.open(Fixtures.resource("txt-utf16.txt"))
        val text = book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.contains("Глава первая"))
        assertTrue(text.contains("Привет, мир."))
        assertTrue(text.contains("Вторая строка для проверки переноса."))
    }
}
