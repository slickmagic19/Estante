package dev.estante.core.txt

import dev.estante.core.text.BookEncoding
import dev.estante.core.text.Chapter
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Paragraph
import dev.estante.core.text.ParagraphStyle
import java.io.File

/**
 * Plain-text support.
 *
 * A `.txt` book is the least structured thing Estante opens, which makes it the
 * easiest to mangle. Two rules govern this module:
 *
 * 1. Decode with the right codec, never lossily by default.
 * 2. Keep the author's layout. Blank lines separate paragraphs, and leading
 *    whitespace is meaningful in a plain-text book (indented first lines, ASCII
 *    art, tables, verse).
 */
object TxtReader {

    /** Paragraphs grouped into one "page" so the reader has chapters to page through. */
    const val PARAGRAPHS_PER_PAGE: Int = 24

    fun open(path: File): EpubBook {
        val decoded = BookEncoding.readTextFile(path)
        val paragraphs = paragraphsFromText(decoded.text)
        val chapters = paragraphs.chunked(PARAGRAPHS_PER_PAGE)
            .filter { group -> group.isNotEmpty() }
            .map { group -> Chapter.text("", group) }
        return EpubBook(
            title = fileStem(path.name),
            author = "Unknown",
            chapters = chapters,
        )
    }

    /**
     * Turn plain text into paragraphs without changing what it says.
     *
     * A run of non-blank lines is one paragraph; a blank line ends it. Lines
     * inside a paragraph are joined with a single space, because a hard-wrapped
     * line break in a text file is a layout artefact, not a sentence break. Text
     * that is indented or contains internal runs of spaces is kept verbatim
     * instead, since there the spacing is deliberate.
     */
    fun paragraphsFromText(text: String): List<Paragraph> {
        // Normalise line endings only; nothing else about the characters changes.
        val normalised = text.replace("\r\n", "\n").replace("\r", "\n")
        val paragraphs = mutableListOf<Paragraph>()
        val block = mutableListOf<String>()

        fun flush() {
            if (block.isEmpty()) return
            val paragraph = joinBlock(block)
            block.clear()
            if (paragraph.text.isNotBlank()) paragraphs.add(paragraph)
        }

        for (line in normalised.split('\n')) {
            if (line.isBlank()) flush() else block.add(line)
        }
        flush()
        return paragraphs
    }

    /** Join the lines of one paragraph, preserving layout where it is meaningful. */
    private fun joinBlock(lines: List<String>): Paragraph {
        val indented = lines.any { it.startsWith(' ') || it.startsWith('\t') }
        val spaced = lines.any { it.contains("  ") }
        val single = lines.size == 1

        if (indented || spaced || single) {
            // Deliberate layout: keep every line exactly as written.
            val text = lines.joinToString("\n") { it.trimEnd() }
            val style = if (indented || spaced) ParagraphStyle.Verbatim else ParagraphStyle.Body
            return Paragraph(text, style)
        }

        // Hard-wrapped prose: reflow the line breaks, which are a layout artefact.
        return Paragraph(lines.joinToString(" ") { it.trim() })
    }

    private fun fileStem(name: String): String {
        val stem = name.substringBeforeLast('.', name).trim()
        return stem.ifEmpty { "Untitled" }
    }
}
