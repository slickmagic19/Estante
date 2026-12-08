package dev.estante.core.text

/** The role a paragraph plays, which decides how it is rendered. */
enum class ParagraphStyle {
    /** Ordinary running prose. */
    Body,

    /** Preformatted text: line breaks and spacing must be preserved verbatim. */
    Verbatim,

    /** A quoted passage, typically indented and set apart. */
    Quote,

    /** A heading inside the body (chapter titles are separate). */
    Heading,

    /** A verse line. */
    Verse,
}

/**
 * One run of reading text.
 *
 * Inline markup has been resolved to characters (entities decoded, `<br>` turned
 * into `\n`) but nothing else is touched: runs of spaces, leading indentation,
 * and internal line breaks all survive. The renderer decides how to present
 * them.
 */
data class Paragraph(val text: String, val style: ParagraphStyle = ParagraphStyle.Body) {
    val isBlank: Boolean get() = text.isBlank()
}

/** An image carried out of a chapter, with its alt text. */
data class ChapterImage(val bytes: ByteArray, val mime: String, val alt: String = "") {
    /** Alt text that is never empty, so the image always has an accessible name. */
    fun altText(): String = alt.ifBlank { "Illustration" }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChapterImage) return false
        return mime == other.mime && alt == other.alt && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * (31 * mime.hashCode() + alt.hashCode()) + bytes.contentHashCode()
}

data class CoverImage(val bytes: ByteArray, val mime: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CoverImage) return false
        return mime == other.mime && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * mime.hashCode() + bytes.contentHashCode()
}

/** A chapter, or a PDF page, in a form the reader can render. */
data class Chapter(
    val title: String,
    val paragraphs: List<Paragraph> = emptyList(),
    /** A rendered page image (used by the PDF reader). */
    val image: CoverImage? = null,
    /** Images that appear inside this chapter, in document order. */
    val images: List<ChapterImage> = emptyList(),
) {
    /** The chapter's text joined into one string, for search and tests. */
    fun plainText(): String = paragraphs.joinToString("\n") { it.text }

    val hasSomethingToShow: Boolean get() = paragraphs.isNotEmpty() || images.isNotEmpty() || image != null

    companion object {
        fun text(title: String, paragraphs: List<Paragraph>) = Chapter(title = title, paragraphs = paragraphs)
    }
}

data class EpubBook(
    val title: String,
    val author: String,
    val language: String = "",
    val publisher: String = "",
    val cover: CoverImage? = null,
    val chapters: List<Chapter> = emptyList(),
)
