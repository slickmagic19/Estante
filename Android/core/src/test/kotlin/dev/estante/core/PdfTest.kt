package dev.estante.core

import dev.estante.core.format.BookFormat
import dev.estante.core.reader.PageRasterizer
import dev.estante.core.reader.ReaderSession
import dev.estante.core.pdf.PdfError
import dev.estante.core.pdf.PdfReader
import dev.estante.core.book.BookEntry
import dev.estante.core.text.CoverImage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * PDFs are read as text: the content stream is decoded, the fonts turn codes back
 * into characters, and the positioned runs are rebuilt into lines and paragraphs.
 * A PDF with no text layer is refused here so the reader can show page images.
 */
class PdfTest {

    private fun compressedPdf(): File = Fixtures.resource("real-world.pdf")

    @Test
    fun `a real pdf is read as reflowable text`() {
        val book = PdfReader.open(compressedPdf())
        assertEquals(36, book.chapters.size)
        assertEquals("Salvation Syrup; Or, Light On Darkest England", book.title)

        val text = book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.length > 60_000, "extracted ${text.length} characters")
        assertContains(text, "spectre of poverty and misery")
        assertContains(text, "General Booth")
        // Roman numerals on the contents page come back as letters, not codes.
        assertContains(text, "viii")
    }

    @Test
    fun `paragraphs are rebuilt from the page layout`() {
        val book = PdfReader.open(compressedPdf())
        val paragraphs = book.chapters.flatMap { it.paragraphs }
        assertTrue(paragraphs.size > 60, "only ${paragraphs.size} paragraphs")
        // Lines of one paragraph are joined, not left as separate lines.
        val longest = paragraphs.maxOf { it.text.length }
        assertTrue(longest > 400, "longest paragraph was $longest characters")
        assertTrue(paragraphs.all { !it.text.contains("\n") }, "a paragraph still holds a line break")
        assertTrue(paragraphs.none { it.text.isBlank() })
    }

    @Test
    fun `a hand written pdf exercises the text operators`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.samplePage()))
        val book = PdfReader.open(file)
        assertEquals(1, book.chapters.size)
        val text = book.chapters.single().plainText()
        assertContains(text, "First line of the page")
        assertContains(text, "Second line follows")
        // A TJ array with kerned pieces must not glue words together or split them.
        assertContains(text, "Kerned words stay apart")
        // Three blocks: two lines joined as one paragraph, then each wider gap
        // starts a new one.
        val paragraphs = book.chapters.single().paragraphs
        assertEquals(3, paragraphs.size, text)
        assertEquals("First line of the page Second line follows", paragraphs[0].text)
        assertEquals("Kerned words stay apart", paragraphs[1].text)
    }

    @Test
    fun `a page that flips its coordinate system still reads top to bottom`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.flippedPage()))
        val text = PdfReader.open(file).chapters.single().plainText()
        assertEquals("Top line comes first Bottom line comes last", text)
    }

    @Test
    fun `a pdf with no text layer is refused so page images can be used`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.imageOnlyPage()))
        val failure = assertFailsWith<PdfError> { PdfReader.open(file) }
        assertContains(failure.message.orEmpty(), "no text layer")
    }

    @Test
    fun `the reader draws page images for a pdf that has no text`() {
        val directory = Fixtures.tempDir()
        val file = PdfFixtures.write(directory, pages = listOf(PdfFixtures.imageOnlyPage()))
        val entry = BookEntry(title = "Scan", author = "Tester", format = "PDF", filePath = file.absolutePath)

        val rasterizer = object : PageRasterizer {
            override fun pageCount(path: String): Int = 3
            override fun renderPage(path: String, index: Int, targetWidthPx: Int): CoverImage =
                CoverImage(byteArrayOf(1, 2, 3), "image/png")
        }
        val session = ReaderSession.open(entry, rasterizer)

        assertTrue(session.usesPageImages)
        assertEquals(3, session.total())
        assertTrue(session.current()?.image != null, "the page should have been rasterised")
    }

    @Test
    fun `a pdf with a text layer is still read as pages`() {
        val directory = Fixtures.tempDir()
        val file = PdfFixtures.write(directory, pages = listOf(PdfFixtures.samplePage()))
        val entry = BookEntry(title = "Texted", author = "Tester", format = "PDF", filePath = file.absolutePath)

        val rasterizer = object : PageRasterizer {
            override fun pageCount(path: String): Int = 1
            override fun renderPage(path: String, index: Int, targetWidthPx: Int): CoverImage =
                CoverImage(byteArrayOf(5), "image/png")
        }
        val session = ReaderSession.open(entry, rasterizer)

        assertTrue(session.usesPageImages, "pdf pages are drawn, not reflowed")
        assertTrue(session.current()?.paragraphs?.isEmpty() == true)
        assertTrue(session.current()?.image != null, "the page should have been rasterised")
    }
}
