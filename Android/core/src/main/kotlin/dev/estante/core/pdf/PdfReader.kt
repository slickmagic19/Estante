package dev.estante.core.pdf

import dev.estante.core.text.Chapter
import dev.estante.core.text.EpubBook
import java.io.File
import java.nio.charset.Charset

/**
 * PDF support: the text layer, read out and reflowed like any other book.
 *
 * A PDF normally carries its text as font-encoded bytes positioned one run at a
 * time, which is why it does not reflow on its own. This module undoes that: it
 * decodes each page's content stream, maps the bytes back to characters through
 * the page's fonts, rebuilds lines and paragraphs, and hands the reader ordinary
 * chapters — so a PDF gets the same type size, theme and justification as an
 * EPUB. Scanned PDFs have no text to find, and [open] says so; the caller then
 * shows page images instead.
 */
object PdfReader {

    /**
     * Below this many characters a document is treated as having no text layer.
     * Text PDFs run to thousands of characters; a scanned one yields only the
     * odd page number, if anything.
     */
    const val MIN_USABLE_CHARACTERS: Int = 40

    fun open(path: File): EpubBook {
        val document = PdfDocument.open(path)
        val pages = document.pages()
        if (pages.isEmpty()) throw PdfError("this PDF has no pages")

        val interpreter = PdfTextInterpreter(document)
        val chapters = mutableListOf<Chapter>()
        var totalCharacters = 0

        pages.forEachIndexed { index, page ->
            val paragraphs = try {
                PdfLayout.paragraphs(interpreter.readPage(page))
            } catch (_: Exception) {
                emptyList()
            }
            totalCharacters += paragraphs.sumOf { it.text.length }
            chapters += Chapter.text("Page ${index + 1}", paragraphs)
        }

        if (totalCharacters < MIN_USABLE_CHARACTERS) {
            throw PdfError("this PDF has no text layer")
        }

        val info = document.info
        val title = info?.let { text(it["Title"]) }.orEmpty()
        val author = info?.let { text(it["Author"]) }.orEmpty()

        return EpubBook(
            title = title.ifBlank { path.name.substringBeforeLast('.', path.name) },
            author = author.ifBlank { "Unknown" },
            chapters = chapters,
        )
    }

    private fun text(value: PdfObject?): String {
        val string = value as? PdfObject.Str ?: return ""
        val bytes = string.bytes
        // Info strings are often UTF-16BE with a byte-order mark.
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return String(bytes, Charsets.ISO_8859_1)
    }
}
