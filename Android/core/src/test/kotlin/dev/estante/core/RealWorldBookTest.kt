package dev.estante.core

import dev.estante.core.epub.EpubReader
import dev.estante.core.format.BookFormat
import dev.estante.core.format.BookFormats
import dev.estante.core.mobi.MobiReader
import dev.estante.core.text.BookEncoding
import dev.estante.core.txt.TxtReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Books as they exist in the wild, not as a fixture generator draws them.
 *
 * `real-world.epub`, `real-world.mobi` and `real-world.azw3` are Project
 * Gutenberg's own downloads of one title ("The Yellow Wallpaper", Charlotte
 * Perkins Gilman) in three containers, so the parsers can be checked against
 * each other; `real-world.pdf` is Project Gutenberg's produced PDF of a
 * different title.
 */
class RealWorldBookTest {

    private val opening = "It is very seldom that mere ordinary people like John and myself " +
        "secure ancestral halls for the summer."

    private fun epubText(): String =
        EpubReader.open(Fixtures.resource("real-world.epub")).chapters.joinToString("\n") { it.plainText() }

    private fun mobiText(): String =
        MobiReader.open(Fixtures.resource("real-world.mobi")).chapters.joinToString("\n") { it.plainText() }

    private fun azw3Text(): String =
        MobiReader.open(Fixtures.resource("real-world.azw3")).chapters.joinToString("\n") { it.plainText() }

    private fun words(text: String): Int = Regex("\\S+").findAll(text).count()

    @Test
    fun `a gutenberg epub opens with its metadata and its prose`() {
        val book = EpubReader.open(Fixtures.resource("real-world.epub"))
        assertTrue(book.title.startsWith("The Yellow Wallpaper"), book.title)
        assertEquals("Charlotte Perkins Gilman", book.author)
        assertTrue(book.chapters.isNotEmpty())

        val text = epubText()
        assertTrue(text.contains(opening), "opening sentence missing")
        assertTrue(words(text) > 5_000, "words: ${words(text)}")
    }

    @Test
    fun `a gutenberg mobi opens with the same book it holds`() {
        val book = MobiReader.open(Fixtures.resource("real-world.mobi"))
        assertTrue(book.title.contains("Yellow Wallpaper"), book.title)

        val text = mobiText()
        assertTrue(text.contains(opening), "opening sentence missing from the MOBI")
    }

    @Test
    fun `the kindle files carry the cover printed in them`() {
        for (name in listOf("real-world.mobi", "real-world.azw3")) {
            val cover = MobiReader.open(Fixtures.resource(name)).cover
            assertTrue(cover != null, "$name has no cover")
            val bytes = cover!!.bytes
            val isImage = (bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) ||
                (bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte())
            assertTrue(isImage, "$name cover is not an image (${cover.mime})")
        }
    }

    @Test
    fun `the epub carries the cover printed in it`() {
        val cover = EpubReader.open(Fixtures.resource("real-world.epub")).cover
        assertTrue(cover != null && cover!!.bytes.size > 1000, "epub cover missing or tiny")
    }

    @Test
    fun `a gutenberg azw3 opens with the same book it holds`() {
        val book = MobiReader.open(Fixtures.resource("real-world.azw3"))
        assertTrue(book.title.contains("Yellow Wallpaper"), book.title)

        val text = azw3Text()
        assertTrue(text.contains(opening), "opening sentence missing from the AZW3")
        assertTrue(words(text) > 5_000, "words: ${words(text)}")
    }

    @Test
    fun `the epub, mobi and azw3 of one book agree on their text`() {
        val epubWords = words(epubText())
        val mobiWords = words(mobiText())
        val azw3Words = words(azw3Text())

        // The three containers hold the same short story; the counts should be
        // close, not merely in the same order of magnitude.
        for ((label, count) in listOf("mobi" to mobiWords, "azw3" to azw3Words)) {
            val ratio = count.toDouble() / epubWords.toDouble()
            assertTrue(ratio in 0.9..1.1, "epub=$epubWords $label=$count ratio=$ratio")
        }
        for (probe in listOf(opening, "THE YELLOW WALLPAPER")) {
            assertTrue(epubText().contains(probe), "epub missing: $probe")
            assertTrue(mobiText().contains(probe), "mobi missing: $probe")
            assertTrue(azw3Text().contains(probe), "azw3 missing: $probe")
        }
    }

    @Test
    fun `a real pdf is recognised as a pdf`() {
        val pdf = Fixtures.resource("real-world.pdf")
        assertEquals(BookFormat.Pdf, BookFormats.detectFile(pdf).format)
        assertEquals("PDF", pdf.name.substringAfterLast('.').uppercase())
        assertTrue(pdf.length() > 100_000)
    }

    @Test
    fun `real-world files are identified by their bytes whatever they are called`() {
        for ((name, expected) in listOf(
            "real-world.epub" to BookFormat.Epub,
            "real-world.mobi" to BookFormat.Mobi,
            "real-world.azw3" to BookFormat.Azw3,
        )) {
            val bytes = Fixtures.resource(name).readBytes().copyOf(4096)
            assertEquals(expected, BookFormats.detect("book.bin", bytes).format, name)
        }
    }

    @Test
    fun `the western and cyrillic demo files still decode byte for byte`() {
        // Guard rails on the decoding path that every parser shares.
        val western = BookEncoding.readTextFile(Fixtures.resource("txt-western.txt"))
        assertTrue(western.text.contains("Café au lait"))
        val cyrillic = BookEncoding.readTextFile(Fixtures.resource("txt-utf16.txt"))
        assertTrue(cyrillic.text.contains("Привет, мир."))
        assertEquals(1, TxtReader.open(Fixtures.resource("txt-western.txt")).chapters.size)
    }
}
