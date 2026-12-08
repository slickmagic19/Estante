package dev.estante.core.fb2

import dev.estante.core.text.BookEncoding
import dev.estante.core.cover.Covers
import dev.estante.core.text.Chapter
import dev.estante.core.text.CoverImage
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Markup
import dev.estante.core.text.Paragraph
import dev.estante.core.text.ParagraphStyle
import dev.estante.core.text.XmlElement
import java.io.File
import java.util.Base64

/**
 * FictionBook (`.fb2`) support.
 *
 * FB2 is XML, and like any XML document it carries its own encoding — most
 * Russian FB2 files are windows-1251, and reading them as UTF-8 destroys the
 * text. The file is decoded with the codec its declaration names before it is
 * parsed.
 *
 * Each top-level `<section>` becomes a chapter: its `<title>` supplies the
 * chapter title and its block elements become the paragraphs. Sections nest, so
 * a part with sub-chapters produces one chapter per leaf section rather than one
 * chapter containing everything.
 */
object Fb2Reader {

    /** Paragraphs grouped into one "page" when a section has no explicit title. */
    const val PARAGRAPHS_PER_PAGE: Int = 24

    fun open(path: File): EpubBook = parse(BookEncoding.readTextFile(path).text)

    /** Parse FB2 XML that has already been decoded to text. */
    fun parse(xml: String): EpubBook {
        // Strip a byte-order mark the decoder may have left behind.
        val document = Markup.document(xml.trimStart('\uFEFF'))

        val bookTitle = document.all("book-title").firstOrNull()?.ownText()?.trim().orEmpty()
        val authors = collectAuthors(document)

        val bodies = document.all("body")
        val roots = if (bodies.isNotEmpty()) bodies else listOf(document)

        val chapters = mutableListOf<Chapter>()
        val loose = mutableListOf<Paragraph>()

        for (body in roots) {
            for (child in body.children) {
                if (child.isText) continue
                when (child.localName) {
                    "section" -> chapters += buildSection(child)
                    "title", "epigraph" -> loose.addAll(paragraphsOf(child, styleFor(child.localName)))
                    "p", "subtitle", "text-author", "v", "cite", "poem" ->
                        loose.addAll(paragraphsOf(child, styleFor(child.localName)))
                    else -> {}
                }
            }
        }

        // Some files keep text outside any <section>; fall back to chunking it.
        val visible = if (chapters.isEmpty() && loose.isNotEmpty()) {
            loose.chunked(PARAGRAPHS_PER_PAGE).map { group -> Chapter.text("", group) }
        } else {
            chapters
        }

        return EpubBook(
            title = bookTitle.ifEmpty { "Untitled" },
            author = authors.ifEmpty { "Unknown" },
            chapters = visible,
            cover = coverImage(document),
        )
    }

    /**
     * The cover: `<coverpage><image xlink:href="#id"/></coverpage>` points at a
     * `<binary id="id">` element holding the image as base64 text.
     */
    private fun coverImage(document: XmlElement): CoverImage? {
        val href = document.first("coverpage")?.first("image")?.attribute("href") ?: return null
        val wanted = href.removePrefix("#")
        if (wanted.isEmpty()) return null
        val binary = document.all("binary").firstOrNull { it.attribute("id") == wanted } ?: return null
        val bytes = runCatching { Base64.getMimeDecoder().decode(binary.ownText().trim()) }.getOrNull()
        if (bytes == null || bytes.size < 64) return null
        return CoverImage(bytes, Covers.mimeFor(bytes))
    }

    private fun collectAuthors(document: XmlElement): String {
        val info = document.all("title-info").firstOrNull() ?: document
        val names = info.all("author").mapNotNull { author ->
            val parts = buildList {
                for (child in author.children) {
                    when (child.localName) {
                        "first-name", "middle-name", "last-name" ->
                            child.ownText().trim().takeIf { it.isNotEmpty() }?.let(::add)
                        "nickname" ->
                            child.ownText().trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
            parts.joinToString(" ").trim().ifEmpty { null }
        }
        return names.distinct().joinToString(", ")
    }

    private fun buildSection(section: XmlElement): List<Chapter> {
        val titleElement = section.children.firstOrNull { !it.isText && it.localName == "title" }
        val title = titleElement?.let { titleText(it) }.orEmpty()

        val paragraphs = mutableListOf<Paragraph>()
        for (child in section.children) {
            if (child.isText) continue
            when (child.localName) {
                "title", "section" -> {}
                "epigraph", "cite" -> paragraphs.addAll(paragraphsOf(child, ParagraphStyle.Quote))
                "poem" -> paragraphs.addAll(paragraphsOf(child, ParagraphStyle.Verse))
                "empty-line" -> paragraphs.add(Paragraph(""))
                "p", "subtitle", "text-author", "v" -> paragraphOf(child, ParagraphStyle.Body)?.let(paragraphs::add)
                else -> {}
            }
        }

        val produced = mutableListOf<Chapter>()
        if (paragraphs.isNotEmpty() || title.isNotEmpty()) {
            produced += Chapter(title = title, paragraphs = paragraphs)
        }
        for (child in section.children) {
            if (!child.isText && child.localName == "section") produced += buildSection(child)
        }
        return produced
    }

    private fun styleFor(tag: String): ParagraphStyle = when (tag) {
        "poem" -> ParagraphStyle.Verse
        "epigraph", "cite" -> ParagraphStyle.Quote
        else -> ParagraphStyle.Body
    }

    /**
     * The blocks of a container: verse lines, quote paragraphs and ordinary
     * paragraphs, in document order, with the container's style.
     */
    private fun paragraphsOf(container: XmlElement, style: ParagraphStyle): List<Paragraph> {
        val blocks = container.descendants().filter {
            !it.isText && it.localName in setOf("p", "v", "subtitle", "text-author")
        }.toList()
        if (blocks.isEmpty()) {
            val text = Markup.cleanText(container.ownText())
            return if (text.isEmpty()) emptyList() else listOf(Paragraph(text, style))
        }
        return blocks.mapNotNull { paragraphOf(it, style) }
    }

    private fun paragraphOf(element: XmlElement, style: ParagraphStyle): Paragraph? {
        val text = element.ownText().trim()
        return if (text.isEmpty()) null else Paragraph(text, style)
    }

    /** The first paragraph of a `<title>` is the chapter name. */
    private fun titleText(titleElement: XmlElement): String {
        val first = titleElement.descendants().firstOrNull {
            !it.isText && it.localName in setOf("p", "subtitle")
        } ?: titleElement
        return Markup.cleanText(first.ownText())
    }
}
