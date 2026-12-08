package dev.estante.core

import dev.estante.core.format.BookFormat
import dev.estante.core.format.BookFormats
import dev.estante.core.format.DetectionSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FormatTest {

    @Test
    fun `a pdf signature beats a wrong extension`() {
        val detected = BookFormats.detect("book.epub", "%PDF-1.7\nrest of file".toByteArray())
        assertEquals(BookFormat.Pdf, detected.format)
        assertEquals(DetectionSource.Magic, detected.source)
    }

    @Test
    fun `a pdf header behind leading junk is still found`() {
        val bytes = ByteArray(64) + "%PDF-1.4\n".toByteArray()
        assertEquals(BookFormat.Pdf, BookFormats.detect("x.bin", bytes).format)
    }

    @Test
    fun `mobi and djvu signatures are recognised`() {
        val mobi = ByteArray(68).also { "BOOKMOBI".toByteArray().copyInto(it, 60) }
        assertEquals(BookFormat.Mobi, BookFormats.detect("book.epub", mobi).format)

        assertEquals(
            BookFormat.Djvu,
            BookFormats.detect("book.djvu", "AT&TFORM\u0000\u0000\u0000\u0000DJVU".toByteArray(Charsets.ISO_8859_1)).format,
        )
    }

    @Test
    fun `fb2 is recognised behind an xml declaration`() {
        val bytes = """<?xml version="1.0" encoding="utf-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"></FictionBook>""".toByteArray()
        val detected = BookFormats.detect("book.txt", bytes)
        assertEquals(BookFormat.Fb2, detected.format)
        assertEquals(DetectionSource.Magic, detected.source)
    }

    @Test
    fun `a zip without an epub mimetype is not called an epub`() {
        val bytes = mutableListOf<Byte>(0x50, 0x4B, 0x03, 0x04)
        repeat(22) { bytes += 0 }
        bytes += 0x05; bytes += 0x00 // name length
        bytes += 0x00; bytes += 0x00 // extra length
        "a.txt".toByteArray().forEach { bytes += it }
        val detected = BookFormats.detect("archive.zip", bytes.toByteArray())
        assertTrue(detected.format != BookFormat.Epub)
    }

    @Test
    fun `an unknown file with a known extension uses the extension`() {
        val detected = BookFormats.detect("book.fb2", "not really xml".toByteArray())
        assertEquals(BookFormat.Fb2, detected.format)
        assertEquals(DetectionSource.Extension, detected.source)
    }

    @Test
    fun `an unknown file with no extension falls back to text`() {
        val detected = BookFormats.detect("README", "just some words".toByteArray())
        assertEquals(BookFormat.Txt, detected.format)
        assertEquals(DetectionSource.Fallback, detected.source)
    }

    @Test
    fun `extensions are case-insensitive and tolerant`() {
        assertEquals(BookFormat.Epub, BookFormat.fromExtension("EPUB"))
        assertEquals(BookFormat.Pdf, BookFormat.fromExtension(".Pdf"))
        assertEquals(BookFormat.Azw3, BookFormat.fromExtension("azw"))
        assertEquals(BookFormat.Mobi, BookFormat.fromExtension("prc"))
        assertNull(BookFormat.fromExtension("nope"))
        assertNull(BookFormat.fromExtension(null))
    }

    @Test
    fun `djvu is known but not readable`() {
        assertFalse(BookFormat.Djvu.readable)
        assertTrue(BookFormat.Epub.readable)
    }

    @Test
    fun `detect_file reads from disk`() {
        val dir = Fixtures.tempDir()
        val file = java.io.File(dir, "detect.pdf")
        file.writeBytes("%PDF-1.4\nhello".toByteArray())
        assertEquals(BookFormat.Pdf, BookFormats.detectFile(file).format)
        assertNotNull(BookFormats.detectFile(file).source)
    }

    @Test
    fun `the fixture epub is recognised by its bytes`() {
        val epub = Fixtures.resource("epub-sample.epub")
        assertEquals(BookFormat.Epub, BookFormats.detectFile(epub).format)

        // The real-world EPUB the desktop test suite uses.
        val sample = Fixtures.writeEpub(java.io.File(Fixtures.tempDir(), "gen.epub"))
        assertEquals(BookFormat.Epub, BookFormats.detectFile(sample).format)
    }
}
