package dev.estante.core

import dev.estante.core.mobi.MobiError
import dev.estante.core.mobi.MobiReader
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MobiTest {

    @Test
    fun `an uncompressed mobi opens with its metadata and text`() {
        val file = Fixtures.writeMobi(
            File(Fixtures.tempDir(), "plain.mobi"),
            title = "Pocket Book",
            author = "Palm Writer",
            compress = false,
        )
        val book = MobiReader.open(file)
        assertEquals("Pocket Book", book.title)
        assertEquals("Palm Writer", book.author)
        // The leading <h1> is the chapter title, so it is not repeated in the body.
        val paragraphs = book.chapters.flatMap { it.paragraphs }.map { it.text }
        assertEquals(listOf("Hello MOBI.", "Second line.", "The end."), paragraphs)
    }

    @Test
    fun `a palmdoc compressed mobi decompresses to the same text`() {
        val file = Fixtures.writeMobi(File(Fixtures.tempDir(), "compressed.mobi"), compress = true)
        val book = MobiReader.open(file)
        val text = book.chapters.joinToString("\n") { it.plainText() }
        assertTrue(text.contains("Hello MOBI."))
        assertTrue(text.contains("The end."))
    }

    @Test
    fun `the palm-doc decompressor handles literals, runs and back references`() {
        // 0x00 = NUL, 0x05 'H' 'e' 'l' 'l' 'o' = a five-byte literal run,
        // 0xC0 0x01 = two-byte back reference, 0xE5 = space + 'e'.
        val input = byteArrayOf(
            0x05, 'H'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte(),
            0x00,
        )
        assertEquals("Hello\u0000", MobiReader.decompressPalmDoc(input).toString(Charsets.ISO_8859_1))

        val compressed = byteArrayOf(0xE5.toByte(), 'x'.code.toByte())
        assertEquals(
            " ex",
            MobiReader.decompressPalmDoc(compressed).toString(Charsets.ISO_8859_1),
        )

        // Distance 1, length 3 copies the byte just written (overlapping copy).
        val overlap = byteArrayOf('a'.code.toByte(), 0x80.toByte(), 0x08)
        assertEquals("aaaa", MobiReader.decompressPalmDoc(overlap).toString(Charsets.ISO_8859_1))
    }

    @Test
    fun `trailing index entries are stripped from text records`() {
        // A trailing entry is its payload followed by a back-to-front size, so a
        // five-byte entry carrying "three bytes" ends [payload][0x80][0x05].
        val withEntry = "Body".toByteArray() +
            byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x80.toByte(), 0x05)
        assertEquals("Body", MobiReader.stripTrailingEntries(withEntry, 2).toString(Charsets.ISO_8859_1))

        // Bit 0 is the multibyte overlap: its length is the last byte's low bits.
        val withOverlap = "Body".toByteArray() + byteArrayOf(0x00, 0x00, 0x00, 0x03)
        assertEquals("Body", MobiReader.stripTrailingEntries(withOverlap, 1).toString(Charsets.ISO_8859_1))

        // No flags means the record is text all the way down.
        assertEquals(withEntry.size, MobiReader.stripTrailingEntries(withEntry, 0).size)
    }

    @Test
    fun `a file that is not a mobi reports an error`() {
        val file = File(Fixtures.tempDir(), "not.mobi").apply { writeText("hello") }
        assertFailsWith<MobiError> { MobiReader.open(file) }
    }

    @Test
    fun `a long book is split into readable chapters`() {
        val html = buildString {
            append("<html><body>")
            repeat(60) { append("<p>Paragraph $it.</p>") }
            append("</body></html>")
        }
        val file = Fixtures.writeMobi(File(Fixtures.tempDir(), "long.mobi"), html = html)
        val book = MobiReader.open(file)
        assertEquals(3, book.chapters.size)
        assertTrue(book.chapters[0].paragraphs.size <= MobiReader.PARAGRAPHS_PER_PAGE)
    }
}
