package dev.estante.core

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A tiny PDF writer for tests.
 *
 * It writes real PDF syntax — objects, a cross-reference table, a trailer — with
 * an uncompressed content stream, so a test can put exact text operators in front
 * of the parser and assert on what comes back.
 */
object PdfFixtures {

    /** One page: its content stream, and whether it carries any text at all. */
    data class Page(val content: String, val hasText: Boolean = true)

    /** Two lines of one paragraph, a kerned line, and a second paragraph. */
    fun samplePage(): Page = Page(
        content = buildString {
            append("BT /F1 12 Tf 72 700 Td (First line of the page) Tj 0 -14 Td (Second line follows) Tj ET\n")
            append("BT /F1 12 Tf 72 600 Td [(Kerned) -250 (words) -250 (stay) -250 (apart)] TJ ET\n")
            append("BT /F1 12 Tf 72 400 Td (A second paragraph after a wide gap) Tj ET\n")
        },
    )

    /**
     * A page that flips its coordinate system, like many real generators: the
     * text is placed downwards from the top, so reading order follows the page,
     * not the raw numbers.
     */
    private val nl: String = "\n"

    fun flippedPage(): Page = Page(
        content = buildString {
            append("q 1 0 0 -1 0 792 cm" + nl)
            append("BT /F1 12 Tf 72 100 Td (Top line comes first) Tj 0 14 Td (Bottom line comes last) Tj ET" + nl)
            append("Q" + nl)
        },
    )

    /** A page that is a picture: no text operators, so there is nothing to read. */
    fun imageOnlyPage(): Page = Page(
        content = "q 100 0 0 100 72 500 cm 0 0 1 rg 0 0 100 100 re f Q",
        hasText = false,
    )

    fun write(directory: File, pages: List<Page>): File {
        directory.mkdirs()
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        val pageCount = pages.size
        // 1 catalog, 2 pages node, 3 font, 4 resource dictionary, then a page and
        // its content stream for each page.
        val totalObjects = 4 + pageCount * 2

        fun write(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))

        fun startObject(number: Int) {
            offsets += out.size()
            write("$number 0 obj\n")
        }

        write("%PDF-1.4\n")
        offsets += out.size() // object 0 is the free head of the xref
        write("")

        startObject(1)
        write("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        val kids = (0 until pageCount).joinToString(" ") { "${5 + it * 2} 0 R" }
        startObject(2)
        write("<< /Type /Pages /Count $pageCount /Kids [ $kids ] >>\nendobj\n")

        startObject(3)
        write(
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding " +
                "/FirstChar 32 /LastChar 126 /Widths [ " +
                (32..126).joinToString(" ") { "500" } +
                " ] >>\nendobj\n",
        )
        startObject(4)
        write("<< /Font << /F1 3 0 R >> >>\nendobj\n")

        if (offsets.size == 1) Unit
        pages.forEachIndexed { index, page ->
            val pageNumber = 5 + index * 2
            val contentNumber = pageNumber + 1
            val body = page.content.toByteArray(Charsets.ISO_8859_1)
            startObject(pageNumber)
            write(
                "<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 612 792 ] " +
                    "/Resources 4 0 R /Contents $contentNumber 0 R >>\nendobj\n",
            )
            startObject(contentNumber)
            write("<< /Length ${body.size} >>\nstream\n")
            out.write(body)
            write("\nendstream\nendobj\n")
        }

        val xrefStart = out.size()
        write("xref\n0 ${totalObjects + 1}\n")
        write("0000000000 65535 f \n")
        for (index in 1..totalObjects) {
            val offset = offsets.getOrElse(index) { 0 }
            write("%010d 00000 n \n".format(offset))
        }
        write(
            "trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R >>\n" +
                "startxref\n$xrefStart\n%%EOF\n",
        )

        val file = File(directory, "sample-${System.nanoTime()}.pdf")
        file.writeBytes(out.toByteArray())
        return file
    }
}
