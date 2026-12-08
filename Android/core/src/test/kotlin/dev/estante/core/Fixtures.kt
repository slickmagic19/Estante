package dev.estante.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builders for the small book files the tests open. */
object Fixtures {

    /** A real 1x1 PNG, enough to prove illustrations are carried through. */
    val ONE_PIXEL_PNG: ByteArray = (
        "89504E470D0A1A0A0000000D49484452000000010000000108060000001F15C489" +
            "0000000A49444154789C63000100000500010D0A2DB40000000049454E44AE426082"
        ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun tempDir(prefix: String = "estante"): File =
        Files.createTempDirectory(prefix).toFile().also { it.deleteOnExit() }

    fun resource(name: String): File {
        val url = requireNotNull(Fixtures::class.java.classLoader.getResource("books/$name")) {
            "missing test resource books/$name"
        }
        return File(url.toURI())
    }

    // ---- EPUB ----

    private const val CONTAINER = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""

    private fun opf(title: String, author: String): String = """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:estante-test</dc:identifier>
    <dc:title>$title</dc:title>
    <dc:creator>$author</dc:creator>
    <dc:language>en</dc:language>
    <dc:publisher>Test Press</dc:publisher>
    <meta name="cover" content="cover-image"/>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch3" href="Text/ch3.xhtml" media-type="application/xhtml+xml"/>
    <item id="dot" href="Images/dot.png" media-type="image/png"/>
    <item id="cover-image" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
  </manifest>
  <spine>
    <itemref idref="ch1"/>
    <itemref idref="ch2"/>
    <itemref idref="ch3"/>
  </spine>
</package>
"""

    private const val NAV = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
  <head><title>Contents</title></head>
  <body>
    <nav epub:type="toc" id="toc">
      <ol>
        <li><a href="Text/ch1.xhtml">First Chapter</a></li>
        <li><a href="Text/ch2.xhtml">Second Chapter</a></li>
        <li><a href="Text/ch3.xhtml">Third Chapter</a></li>
      </ol>
    </nav>
  </body>
</html>
"""

    private const val CHAPTER_ONE = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>One</title></head>
  <body>
    <h1>First Chapter</h1>
    <p>Hello world paragraph one.</p>
    <p>It was a dark night.<br/>It was not expected.</p>
    <pre>    Dear Sir,

  Indented line.</pre>
    <blockquote><p>A quoted line.</p></blockquote>
    <p>Never again.</p>
    <p>Never again.</p>
    <figure>
      <img src="../Images/dot.png" alt="A small square of colour"/>
      <figcaption>The caption</figcaption>
    </figure>
    <p>Caf&eacute; &amp; cr&#232;me.</p>
  </body>
</html>
"""

    private const val CHAPTER_TWO = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <body>
    <div>Just a sentence with no paragraph tag around it.</div>
  </body>
</html>
"""

    private const val CHAPTER_THREE = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <body>
    <h2>Third Chapter</h2>
    <p>Last words.</p>
  </body>
</html>
"""

    /** A complete EPUB 3 with a nav document, images and awkward markup. */
    fun writeEpub(path: File): File {
        ZipOutputStream(path.outputStream().buffered()).use { zip ->
            val mimetype = ZipEntry("mimetype")
            mimetype.method = ZipEntry.STORED
            val bytes = "application/epub+zip".toByteArray()
            mimetype.size = bytes.size.toLong()
            mimetype.compressedSize = bytes.size.toLong()
            mimetype.crc = CRC32().apply { update(bytes) }.value
            zip.putNextEntry(mimetype)
            zip.write(bytes)
            zip.closeEntry()

            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            fun binary(name: String, data: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }

            entry("META-INF/container.xml", CONTAINER)
            entry("OEBPS/content.opf", opf("Formats & Fidelity", "Ada Lovelace"))
            entry("OEBPS/nav.xhtml", NAV)
            entry("OEBPS/Text/ch1.xhtml", CHAPTER_ONE)
            entry("OEBPS/Text/ch2.xhtml", CHAPTER_TWO)
            entry("OEBPS/Text/ch3.xhtml", CHAPTER_THREE)
            binary("OEBPS/Images/dot.png", ONE_PIXEL_PNG)
            binary("OEBPS/Images/cover.png", ONE_PIXEL_PNG)
        }
        return path
    }

    // ---- PDF ----

    fun writePdf(path: File): File {
        // A structurally minimal PDF: enough for signature detection and for the
        // reader's page-count fallback.
        val body = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n")
            append("trailer\n<< /Root 1 0 R /Size 4 >>\n%%EOF\n")
        }
        path.writeBytes(body.toByteArray(Charsets.ISO_8859_1))
        return path
    }

    // ---- MOBI ----

    /**
     * Build a Palm Database holding one MOBI book.
     *
     * `compress` selects PalmDOC LZ77 (2) or no compression (1); the encoder here
     * only emits literal runs, which is still a valid stream.
     */
    fun writeMobi(
        path: File,
        title: String = "Pocket Book",
        author: String = "Palm Writer",
        html: String =
            "<html><body><h1>Chapter</h1><p>Hello MOBI.</p><p>Second line.</p>" +
                "<p>The end.</p></body></html>",
        compress: Boolean = true,
    ): File {
        val textBytes = html.toByteArray(Charsets.UTF_8)
        val textRecords = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < textBytes.size) {
            val end = minOf(offset + 4096, textBytes.size)
            val slice = textBytes.copyOfRange(offset, end)
            textRecords += if (compress) palmDocLiteralEncode(slice) else slice
            offset = end
        }
        if (textRecords.isEmpty()) textRecords += ByteArray(0)

        val exth = buildExth(listOf(100 to author, 503 to title))
        val headerLength = 232
        val exthOffset = 16 + headerLength
        val nameBytes = title.toByteArray(Charsets.UTF_8)
        val nameOffset = exthOffset + exth.size

        val record0 = ByteArray(nameOffset + nameBytes.size)
        writeBe16(record0, 0, if (compress) 2 else 1)
        writeBe32(record0, 4, textBytes.size)
        writeBe16(record0, 8, textRecords.size)
        writeBe16(record0, 10, 4096)
        writeBe16(record0, 12, 0)
        "MOBI".toByteArray(Charsets.ISO_8859_1).copyInto(record0, 16)
        writeBe32(record0, 20, headerLength)
        writeBe32(record0, 24, 2)
        writeBe32(record0, 28, 65001)
        writeBe32(record0, 84, nameOffset)
        writeBe32(record0, 88, nameBytes.size)
        writeBe32(record0, 128, 0x40)
        writeBe16(record0, 242, 0)
        exth.copyInto(record0, exthOffset)
        nameBytes.copyInto(record0, nameOffset)

        writePdb(path, listOf(record0) + textRecords)
        return path
    }

    private fun writePdb(path: File, records: List<ByteArray>) {
        val header = ByteArray(78)
        "Book".toByteArray(Charsets.ISO_8859_1).copyInto(header, 0)
        "BOOK".toByteArray(Charsets.ISO_8859_1).copyInto(header, 60)
        "MOBI".toByteArray(Charsets.ISO_8859_1).copyInto(header, 64)
        writeBe16(header, 76, records.size)

        val info = ByteArray(records.size * 8 + 2)
        var position = header.size + info.size
        records.forEachIndexed { index, record ->
            writeBe32(info, index * 8, position)
            position += record.size
        }

        path.outputStream().buffered().use { out ->
            out.write(header)
            out.write(info)
            records.forEach { out.write(it) }
        }
    }

    /** Encode bytes as PalmDOC literal runs only (no back references). */
    fun palmDocLiteralEncode(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size + 8)
        for (byte in input) {
            val value = byte.toInt() and 0xFF
            when {
                value == 0x00 -> out.write(0x00)
                value in 0x09..0x7F -> out.write(value)
                else -> {
                    out.write(0x01)
                    out.write(value)
                }
            }
        }
        return out.toByteArray()
    }

    private fun buildExth(entries: List<Pair<Int, String>>): ByteArray {
        val payloads: List<Pair<Int, ByteArray>> = entries.map { entry ->
            entry.first to entry.second.toByteArray(Charsets.UTF_8)
        }
        var total = 12
        for (payload in payloads) total += payload.second.size + 8
        val out = ByteArrayOutputStream(total)
        out.write("EXTH".toByteArray(Charsets.ISO_8859_1))
        writeBe32To(out, total)
        writeBe32To(out, payloads.size)
        for (payload in payloads) {
            writeBe32To(out, payload.first)
            writeBe32To(out, payload.second.size + 8)
            out.write(payload.second)
        }
        return out.toByteArray()
    }

    private fun writeBe32To(out: ByteArrayOutputStream, value: Int) {
        out.write(byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte()))
    }

    private fun writeBe16(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value shr 8).toByte()
        buffer[offset + 1] = value.toByte()
    }

    private fun writeBe32(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value shr 24).toByte()
        buffer[offset + 1] = (value shr 16).toByte()
        buffer[offset + 2] = (value shr 8).toByte()
        buffer[offset + 3] = value.toByte()
    }
}
