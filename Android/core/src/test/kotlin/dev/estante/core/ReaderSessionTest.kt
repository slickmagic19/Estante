package dev.estante.core

import dev.estante.core.book.BookEntry
import dev.estante.core.format.BookFormat
import dev.estante.core.format.DetectionSource
import dev.estante.core.reader.PageRasterizer
import dev.estante.core.reader.ReaderException
import dev.estante.core.reader.ReaderSession
import dev.estante.core.text.Chapter
import dev.estante.core.text.CoverImage
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Paragraph
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderSessionTest {

    private class FakeRasterizer(private val pages: Int) : PageRasterizer {
        var renders = 0
            private set
        val requested = mutableListOf<Int>()

        override fun pageCount(path: String): Int = pages

        override fun renderPage(path: String, index: Int, targetWidthPx: Int): CoverImage {
            renders++
            requested += index
            return CoverImage(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, index.toByte()), "image/png")
        }
    }

    private fun entryFor(path: File, format: String = "EPUB") = BookEntry(
        title = "Fixture",
        author = "Someone",
        format = format,
        filePath = path.absolutePath,
    )

    private fun bookWith(chapters: Int): EpubBook = EpubBook(
        title = "A Book",
        author = "A Writer",
        chapters = (1..chapters).map { index ->
            Chapter.text("Chapter $index", listOf(Paragraph("Body $index")))
        },
    )

    @Test
    fun `the reader resumes and clamps the starting chapter`() {
        val resumed = ReaderSession.fromBook("id", bookWith(4), 2)
        assertEquals(2, resumed.chapter)
        assertEquals(75, resumed.progressPercent())

        val clamped = ReaderSession.fromBook("id", bookWith(4), 99)
        assertEquals(3, clamped.chapter)
        assertEquals(1f, clamped.progress())

        val empty = ReaderSession.fromBook("id", bookWith(0), 5)
        assertEquals(0, empty.chapter)
        assertTrue(empty.isEmpty())
        assertEquals(0f, empty.progress())
        assertFalse(empty.canGoNext())
    }

    @Test
    fun `a new chapter starts at its first line`() {
        val session = ReaderSession.fromBook("id", bookWith(4), 0)
        assertEquals(0f, session.chapterOffset)

        session.setChapterOffset(0.8f)
        assertEquals(0.8f, session.chapterOffset)

        // Moving on discards the chapter we just left.
        assertTrue(session.next())
        assertEquals(0f, session.chapterOffset)

        // Asking for the chapter already open leaves the spot alone.
        session.setChapterOffset(0.5f)
        assertFalse(session.goTo(1))
        assertEquals(0.5f, session.chapterOffset)

        // Out-of-range values are clamped.
        session.setChapterOffset(5f)
        assertEquals(1f, session.chapterOffset)
        session.setChapterOffset(-1f)
        assertEquals(0f, session.chapterOffset)
    }

    @Test
    fun `a book reopens where it was left inside the chapter`() {
        val file = Fixtures.writeEpub(File(Fixtures.tempDir(), "resume.epub"))
        val entry = entryFor(file).copy(currentPage = 1, chapterOffset = 0.6f)
        val session = ReaderSession.open(entry)
        assertEquals(1, session.chapter)
        assertEquals(0.6f, session.chapterOffset)
    }

    @Test
    fun `navigation stops at the edges`() {
        val session = ReaderSession.fromBook("id", bookWith(3), 0)
        assertFalse(session.canGoPrev())
        assertFalse(session.prev())
        assertTrue(session.next())
        assertEquals(1, session.chapter)
        assertTrue(session.next())
        assertEquals(2, session.chapter)
        assertFalse(session.canGoNext())
        assertFalse(session.next())
        assertTrue(session.prev())
        assertEquals(1, session.chapter)
        assertFalse(session.goTo(1))
        assertTrue(session.goTo(99))
        assertEquals(2, session.chapter)
    }

    @Test
    fun `the table of contents falls back to numbered chapters`() {
        val book = bookWith(2).let { it.copy(chapters = listOf(it.chapters[0], it.chapters[1].copy(title = "   "))) }
        assertEquals(listOf("Chapter 1", "Chapter 2"), ReaderSession.fromBook("id", book, 0).toc())
    }

    @Test
    fun `a real epub opens and exposes readable text`() {
        val file = Fixtures.writeEpub(File(Fixtures.tempDir(), "session.epub"))
        val session = ReaderSession.open(entryFor(file))
        assertEquals(3, session.total())
        assertEquals(BookFormat.Epub, session.format)
        assertEquals(DetectionSource.Magic, session.detectedBy)
        assertEquals("Formats & Fidelity", session.book.title)
        assertTrue(session.current()!!.paragraphs.any { it.text.contains("Hello world paragraph one.") })
    }

    @Test
    fun `a mislabelled epub opens as the pdf it really is`() {
        val file = Fixtures.resource("mislabelled.epub")
        val session = ReaderSession.open(entryFor(file), FakeRasterizer(pages = 2))
        // The bytes decide the format, not the .epub name it was imported under.
        assertEquals(BookFormat.Pdf, session.format)
        assertEquals(DetectionSource.Magic, session.detectedBy)
        assertTrue(session.total() >= 1)
        assertTrue(session.current()!!.hasSomethingToShow)
    }

    @Test
    fun `pdf pages render lazily one at a time`() {
        val rasterizer = FakeRasterizer(pages = 3)
        // A scan: no text layer, so the reader draws page images.
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.imageOnlyPage()))
        val session = ReaderSession.open(entryFor(file, "PDF"), rasterizer)

        assertEquals(1, rasterizer.renders)
        assertEquals(listOf(0), rasterizer.requested)
        assertTrue(session.book.chapters[0].image != null)

        assertTrue(session.next())
        assertEquals(listOf(0, 1), rasterizer.requested)
        assertTrue(session.book.chapters[1].image != null)
        // Only the current page image is kept in memory.
        assertTrue(session.book.chapters[0].image == null)
    }

    @Test
    fun `a scanned pdf without a renderer reports a clear error`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.imageOnlyPage()))
        val error = assertFailsWith<ReaderException> { ReaderSession.open(entryFor(file, "PDF")) }
        assertTrue(error.message!!.startsWith("Could not open this PDF"))
    }

    @Test
    fun `a pdf opens as pages drawn by the renderer`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.samplePage()))
        val rasterizer = FakeRasterizer(4)
        val session = ReaderSession.open(entryFor(file, "PDF"), rasterizer)

        assertEquals(BookFormat.Pdf, session.format)
        assertTrue(session.usesPageImages)
        assertEquals(4, session.total())
        assertTrue(session.current()!!.image != null)
    }

    @Test
    fun `a djvu file is rejected by name before it is touched`() {
        val error = assertFailsWith<ReaderException> {
            ReaderSession.open(
                BookEntry(title = "Image", author = "Someone", format = "DJVU", filePath = "/nope.djvu"),
            )
        }
        assertTrue(error.message!!.contains("DJVU"))
    }

    @Test
    fun `a missing file reports an open error naming the format`() {
        val error = assertFailsWith<ReaderException> {
            ReaderSession.open(
                BookEntry(title = "Gone", author = "Someone", format = "EPUB", filePath = "/nope.epub"),
            )
        }
        assertTrue(error.message!!.startsWith("Could not open this EPUB"))
    }

    @Test
    fun `a utf16 text file opens without losing characters`() {
        val session = ReaderSession.open(entryFor(Fixtures.resource("txt-utf16.txt"), "TXT"))
        val text = session.book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.contains("Привет, мир."))
        assertEquals(BookFormat.Txt, session.format)
    }

    @Test
    fun `library metadata replaces the parser's placeholder title`() {
        val file = PdfFixtures.write(Fixtures.tempDir(), pages = listOf(PdfFixtures.imageOnlyPage()))
        val entry = BookEntry(
            title = "A Real PDF Title",
            author = "A Real Author",
            format = "PDF",
            filePath = file.absolutePath,
        )
        val session = ReaderSession.open(entry, FakeRasterizer(pages = 1))
        assertEquals("A Real PDF Title", session.book.title)
        assertEquals("A Real Author", session.book.author)
    }
}
