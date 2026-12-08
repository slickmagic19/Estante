package dev.estante.core

import dev.estante.core.epub.EpubError
import dev.estante.core.epub.EpubReader
import dev.estante.core.text.ParagraphStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EpubTest {

    private fun generated() = EpubReader.open(Fixtures.writeEpub(java.io.File(Fixtures.tempDir(), "gen.epub")))

    @Test
    fun `metadata, chapters and table of contents are read`() {
        val book = generated()
        assertEquals("Formats & Fidelity", book.title)
        assertEquals("Ada Lovelace", book.author)
        assertEquals("en", book.language)
        assertEquals("Test Press", book.publisher)
        assertEquals(3, book.chapters.size)
        assertEquals(
            listOf("First Chapter", "Second Chapter", "Third Chapter"),
            book.chapters.map { it.title },
        )
    }

    @Test
    fun `the cover is found from the package document`() {
        val cover = assertNotNull(generated().cover)
        assertEquals("image/png", cover.mime)
        assertTrue(cover.bytes.isNotEmpty())
    }

    @Test
    fun `a br does not weld two lines into one word`() {
        val chapter = generated().chapters[0]
        assertTrue(
            chapter.paragraphs.any { it.text.contains("dark night.\nIt was not expected.") },
            "paragraphs were: ${chapter.paragraphs.map { it.text }}",
        )
    }

    @Test
    fun `preformatted indentation and blank lines survive exactly`() {
        val verbatim = generated().chapters[0].paragraphs
            .first { it.style == ParagraphStyle.Verbatim }
        assertTrue(verbatim.text.startsWith("    Dear Sir,"), "verbatim was: ${verbatim.text}")
        assertTrue(verbatim.text.contains("\n\n"))
    }

    @Test
    fun `a blockquote is kept and marked`() {
        val quote = generated().chapters[0].paragraphs.first { it.style == ParagraphStyle.Quote }
        assertEquals("A quoted line.", quote.text)
    }

    @Test
    fun `illustrations are carried with their alt text`() {
        val images = generated().chapters[0].images
        assertEquals(1, images.size)
        assertEquals("A small square of colour", images[0].alt)
        assertTrue(images[0].bytes.isNotEmpty())
        assertEquals("image/png", images[0].mime)
    }

    @Test
    fun `repeated lines appear twice`() {
        val text = generated().chapters[0].plainText()
        assertEquals(2, Regex("Never again\\.").findAll(text).count())
    }

    @Test
    fun `a chapter with no block elements still yields its text`() {
        val chapter = generated().chapters[1]
        assertTrue(chapter.plainText().contains("Just a sentence with no paragraph tag around it."))
    }

    @Test
    fun `a broken archive reports an epub error`() {
        val file = java.io.File(Fixtures.tempDir(), "broken.epub").apply { writeText("not a zip") }
        assertFailsWith<EpubError> { EpubReader.open(file) }
    }

    @Test
    fun `relative image paths resolve against the chapter`() {
        assertEquals(
            "OEBPS/Images/a.png",
            EpubReader.resolveRelative("OEBPS/Text/ch1.xhtml", "../Images/a.png"),
        )
        assertEquals(
            "Images/a.png",
            EpubReader.resolveRelative("Text/ch1.xhtml", "../../Images/a.png"),
        )
        assertEquals(
            "OEBPS/Text/b.xhtml",
            EpubReader.resolveRelative("OEBPS/Text/a.xhtml", "./b.xhtml#frag"),
        )
    }

    @Test
    fun `the demo epub fixture parses with every kind of content`() {
        val book = EpubReader.open(Fixtures.resource("epub-sample.epub"))
        assertEquals("Formats & Fidelity", book.title)
        assertEquals("Ada Lovelace", book.author)
        assertEquals(3, book.chapters.size)

        val text = book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.contains("It was not expected."))
        assertEquals(2, Regex("Never again\\.").findAll(text).count())

        val verbatim = book.chapters[0].paragraphs.first { it.style == ParagraphStyle.Verbatim }
        assertTrue(verbatim.text.contains("    Dear Sir,"))
        assertTrue(book.chapters[0].paragraphs.any { it.style == ParagraphStyle.Quote })
        assertEquals(1, book.chapters[0].images.size)
        assertEquals("A small square of colour", book.chapters[0].images[0].alt)
        assertTrue(text.contains("Just a sentence with no paragraph tag around it."))
    }
}
