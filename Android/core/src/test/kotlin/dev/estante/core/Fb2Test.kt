package dev.estante.core

import dev.estante.core.fb2.Fb2Reader
import dev.estante.core.text.ParagraphStyle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Fb2Test {

    private val xml = """<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description>
    <title-info>
      <book-title>My Book</book-title>
      <author><first-name>Jane</first-name><last-name>Doe</last-name></author>
    </title-info>
  </description>
  <body>
    <section>
      <title><p>Chapter One</p></title>
      <p>Hello world.</p>
      <p>Second line.</p>
    </section>
  </body>
</FictionBook>"""

    @Test
    fun `title, author and chapter are parsed`() {
        val book = Fb2Reader.parse(xml)
        assertEquals("My Book", book.title)
        assertEquals("Jane Doe", book.author)
        assertEquals(1, book.chapters.size)
        assertEquals("Chapter One", book.chapters[0].title)
        assertEquals(listOf("Hello world.", "Second line."), book.chapters[0].paragraphs.map { it.text })
    }

    @Test
    fun `nested sections become separate chapters`() {
        val nested = """<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>Nested</book-title></title-info></description>
  <body>
    <section>
      <title><p>Part One</p></title>
      <p>Intro.</p>
      <section><title><p>Chapter A</p></title><p>Alpha.</p></section>
      <section><title><p>Chapter B</p></title><p>Beta.</p></section>
    </section>
  </body>
</FictionBook>"""
        val book = Fb2Reader.parse(nested)
        assertEquals(listOf("Part One", "Chapter A", "Chapter B"), book.chapters.map { it.title })
        assertEquals("Intro.", book.chapters[0].paragraphs.single().text)
        assertEquals("Alpha.", book.chapters[1].paragraphs.single().text)
    }

    @Test
    fun `epigraphs are quotes, poems are verses and empty lines survive`() {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<FictionBook><body><section>
  <title><p>Poetry</p></title>
  <epigraph><p>Brief saying.</p></epigraph>
  <p>Ordinary text.</p>
  <empty-line/>
  <poem><stanza><v>A verse line.</v></stanza></poem>
</section></body></FictionBook>"""
        val paragraphs = Fb2Reader.parse(body).chapters[0].paragraphs
        assertEquals(ParagraphStyle.Quote, paragraphs[0].style)
        assertEquals("Brief saying.", paragraphs[0].text)
        assertEquals(ParagraphStyle.Body, paragraphs[1].style)
        assertEquals("", paragraphs[2].text)
        assertTrue(paragraphs.any { it.style == ParagraphStyle.Verse && it.text == "A verse line." })
    }

    @Test
    fun `a windows-1251 file is decoded with its own codec`() {
        val dir = Fixtures.tempDir()
        val file = File(dir, "cyrillic.fb2")
        val prefix = """<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>""".toByteArray(Charsets.ISO_8859_1)
        val titleBytes = byteArrayOf(
            0xCF.toByte(), 0xF0.toByte(), 0xE8.toByte(), 0xE2.toByte(), 0xE5.toByte(), 0xF2.toByte(),
        ) // Привет
        val middle = """</book-title></title-info></description><body><section><p>""".toByteArray()
        val bodyBytes = byteArrayOf(0xCC.toByte(), 0xE8.toByte(), 0xF0.toByte()) // Мир
        val suffix = "</p></section></body></FictionBook>".toByteArray()
        file.writeBytes(prefix + titleBytes + middle + bodyBytes + suffix)

        val book = Fb2Reader.open(file)
        assertEquals("Привет", book.title)
        assertEquals(listOf("Мир"), book.chapters[0].paragraphs.map { it.text })
    }

    @Test
    fun `the demo cyrillic fixture keeps its encoding and structure`() {
        val book = Fb2Reader.open(Fixtures.resource("fb2-cyrillic.fb2"))
        assertEquals("Проверка кодировки", book.title)
        assertEquals("Лев Толстой", book.author)
        assertEquals(
            listOf("Часть первая", "Глава первая", "Глава вторая"),
            book.chapters.map { it.title },
        )
        assertEquals("Вступление к части.", book.chapters[0].paragraphs.single().text)
        val firstChapter = book.chapters[1]
        assertTrue(firstChapter.paragraphs.any { it.style == ParagraphStyle.Quote })
        assertTrue(firstChapter.paragraphs.any { it.style == ParagraphStyle.Verse })
        assertEquals("Ещё одна глава.", book.chapters[2].paragraphs.single().text)
    }

    @Test
    fun `missing metadata falls back to readable defaults`() {
        val bare = """<FictionBook><body><section><p>Text.</p></section></body></FictionBook>"""
        val book = Fb2Reader.parse(bare)
        assertEquals("Untitled", book.title)
        assertEquals("Unknown", book.author)
    }

    @Test
    fun `the cover image comes out of the binary element`() {
        val xmlWithCover = """
<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description>
    <title-info><book-title>Covered</book-title></title-info>
    <coverpage><image xlink:href="#cover.png"/></coverpage>
  </description>
  <body><section><p>Text.</p></section></body>
  <binary id="cover.png" content-type="image/png">iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGMAAQAABQABDQottAAAAABJRU5ErkJggg==</binary>
</FictionBook>"""

        val book = Fb2Reader.parse(xmlWithCover)
        assertTrue(book.cover != null, "cover missing")
        assertEquals("image/png", book.cover!!.mime)
        assertTrue(book.cover!!.bytes.size > 64, "cover bytes: ${book.cover!!.bytes.size}")
    }

    @Test
    fun `a book without a coverpage has no cover`() {
        assertEquals(null, Fb2Reader.parse(xml).cover)
    }
}
