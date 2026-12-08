package dev.estante.app.data

import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Book files built in memory for the tests. */
object TestBooks {

    fun epubBytes(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val body = "application/epub+zip".toByteArray()
            val mimetype = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = body.size.toLong()
                compressedSize = body.size.toLong()
                crc = CRC32().apply { update(body) }.value
            }
            zip.putNextEntry(mimetype)
            zip.write(body)
            zip.closeEntry()

            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }

            add(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                   <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            add(
                "content.opf",
                """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                   <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                     <dc:title>A Night Book</dc:title><dc:creator>Ada Lovelace</dc:creator>
                     <meta name="cover" content="cover"/>
                   </metadata>
                   <manifest>
                     <item id="c" href="c.xhtml" media-type="application/xhtml+xml"/>
                     <item id="d" href="d.xhtml" media-type="application/xhtml+xml"/>
                     <item id="cover" href="cover.png" media-type="image/png"/>
                   </manifest>
                   <spine toc="c"><itemref idref="c"/><itemref idref="d"/></spine></package>""",
            )
            add("c.xhtml", """<html><body><h1>The Hall</h1><p>Hello.</p><p>Second line.</p></body></html>""")
            add("d.xhtml", """<html><body><h1>The Tide</h1><p>Last words.</p></body></html>""")
            zip.putNextEntry(ZipEntry("cover.png"))
            zip.write(
                "89504E470D0A1A0A0000000D49484452000000010000000108060000001F15C489".chunked(2)
                    .map { it.toInt(16).toByte() }.toByteArray(),
            )
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    fun pdfBytes(): ByteArray = (
        "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray()
}
