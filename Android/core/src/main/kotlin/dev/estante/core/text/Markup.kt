package dev.estante.core.text

/** One element (or text run) of a parsed document. */
class XmlElement(
    val tag: String,
    val attributes: Map<String, String> = emptyMap(),
    val text: String = "",
    val children: List<XmlElement> = emptyList(),
) {
    /** The element's name without any namespace prefix, lower-cased. */
    val localName: String get() = tag.substringAfterLast(':').lowercase()

    val isText: Boolean get() = tag == "#text"

    fun attribute(name: String): String? =
        attributes[name] ?: attributes.entries.firstOrNull { it.key.substringAfterLast(':') == name }?.value

    fun descendants(): Sequence<XmlElement> = sequence {
        for (child in children) {
            yield(child)
            yieldAll(child.descendants())
        }
    }

    fun elements(): List<XmlElement> = descendants().filter { !it.isText }.toList()

    fun first(name: String): XmlElement? = descendants().firstOrNull { !it.isText && it.localName == name }

    fun all(name: String): List<XmlElement> = elements().filter { it.localName == name }

    /** All text inside this element, with entities already resolved. */
    fun ownText(): String = buildString { collectTextInto(this) }

    private fun collectTextInto(out: StringBuilder) {
        if (isText) {
            out.append(text)
            return
        }
        for (child in children) child.collectTextInto(out)
    }
}

/**
 * A tolerant HTML reader that turns chapter markup into paragraphs.
 *
 * The rules match what the desktop reader does: text is collapsed the way HTML
 * collapses it, except inside `<pre>` where every character is literal; a
 * `<br>` becomes a real newline instead of welding two lines into one word;
 * only leaf block elements are collected so `<div><p>…</p></div>` is not
 * duplicated; the first heading becomes the chapter title and is removed from
 * the body.
 */
object Markup {

    private data class Node(
        val tag: String?,
        val attributes: Map<String, String> = emptyMap(),
        val text: String? = null,
    ) {
        val children: MutableList<Node> = mutableListOf()
        var parent: Node? = null

        val isText: Boolean get() = tag == null
        val isElement: Boolean get() = tag != null
    }

    data class ImageReference(val src: String, val alt: String)

    private val VOID_TAGS = setOf(
        "br", "img", "meta", "link", "hr", "input", "area", "base", "col",
        "embed", "source", "track", "wbr", "param",
    )

    private val BLOCK_TAGS = setOf(
        "p", "li", "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6",
        "div", "section", "article", "td", "th", "figcaption", "dd", "dt",
        "address", "caption",
    )

    private val SKIPPED_TAGS = setOf("script", "style", "head", "title")

    /** Tags a browser closes implicitly when the next one of the same name opens. */
    private val IMPLICITLY_CLOSED = setOf("p", "li", "dt", "dd", "td", "th", "tr", "option")

    /** A heading (if any) and the paragraph-level text of an XHTML chapter. */
    fun extractChapter(raw: String): Pair<String?, List<Paragraph>> {
        val document = parse(raw)
        val heading = findHeading(document)

        val paragraphs = mutableListOf<Paragraph>()
        var skippedTitle = false
        for (node in blockElements(document)) {
            // Containers are represented by their leaf blocks.
            if (blockElements(node).isNotEmpty()) continue
            val tag = node.tag ?: continue
            val verbatim = isVerbatim(tag) || hasVerbatimAncestor(node)
            val text = finishParagraph(textOf(node, verbatim), verbatim)
            if (text.isBlank()) continue
            if (!skippedTitle && heading != null && isHeading(tag) && text == heading) {
                skippedTitle = true
                continue
            }
            val style = when {
                verbatim -> ParagraphStyle.Verbatim
                isHeading(tag) -> ParagraphStyle.Heading
                tag == "blockquote" || hasAncestor(node, "blockquote") -> ParagraphStyle.Quote
                else -> ParagraphStyle.Body
            }
            paragraphs.add(Paragraph(text, style))
        }

        if (paragraphs.isEmpty()) {
            // A chapter with no block elements at all still has text: take the
            // body wholesale rather than reporting the chapter as empty.
            val body = findFirst(document) { it.tag == "body" } ?: document
            val text = finishParagraph(textOf(body, false), false)
            if (text.isNotEmpty()) paragraphs.add(Paragraph(text))
        }

        return heading to paragraphs
    }

    /** Readable paragraphs from a standalone HTML document (used for MOBI). */
    fun paragraphs(raw: String): List<Paragraph> = extractChapter(raw).second

    /** Images referenced by a chapter, in document order. */
    fun images(raw: String): List<ImageReference> {
        val document = parse(raw)
        return elements(document).filter { it.tag == "img" }.mapNotNull { element ->
            val src = element.attributes["src"] ?: return@mapNotNull null
            ImageReference(src, element.attributes["alt"].orEmpty())
        }
    }

    /** The text of a whole document (used for cover lookup in a navigation file). */
    fun plainText(raw: String): String = cleanText(textOf(parse(raw), false))

    /**
     * Read a document into a plain tree, for XML formats (OPF, NCX, navigation
     * documents) that need to look at elements rather than prose.
     */
    fun document(raw: String): XmlElement = convert(parse(raw))

    private fun convert(node: Node): XmlElement = XmlElement(
        tag = node.tag ?: "#text",
        attributes = node.attributes,
        text = node.text ?: "",
        children = node.children.map { convert(it) },
    )

    fun cleanText(raw: String): String = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    // ---- Tree building ----

    private fun parse(html: String): Node {
        val root = Node("#document")
        val stack = mutableListOf(root)
        var index = 0

        fun appendText(text: String) {
            if (text.isEmpty()) return
            val node = Node(tag = null, text = decodeEntities(text))
            node.parent = stack.last()
            stack.last().children.add(node)
        }

        while (index < html.length) {
            val lt = html.indexOf('<', index)
            if (lt < 0) {
                appendText(html.substring(index))
                break
            }
            if (lt > index) appendText(html.substring(index, lt))

            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                index = if (end < 0) html.length else end + 3
                continue
            }
            if (html.startsWith("<![CDATA[", lt)) {
                val end = html.indexOf("]]>", lt + 9)
                val literal = if (end < 0) html.substring(lt + 9) else html.substring(lt + 9, end)
                if (literal.isNotEmpty()) {
                    val node = Node(tag = null, text = literal)
                    node.parent = stack.last()
                    stack.last().children.add(node)
                }
                index = if (end < 0) html.length else end + 3
                continue
            }
            if (html.startsWith("<!", lt) || html.startsWith("<?", lt)) {
                val end = html.indexOf('>', lt)
                index = if (end < 0) html.length else end + 1
                continue
            }
            val gt = html.indexOf('>', lt)
            if (gt < 0) {
                appendText(html.substring(lt))
                break
            }
            val rawTag = html.substring(lt + 1, gt)
            index = gt + 1

            if (rawTag.startsWith("/")) {
                val name = tagName(rawTag.substring(1))
                val match = stack.indexOfLast { it.tag == name }
                if (match > 0) {
                    while (stack.size > match) stack.removeAt(stack.size - 1)
                }
                continue
            }

            val trimmed = rawTag.trim()
            val selfClosing = trimmed.endsWith("/")
            val body = if (selfClosing) trimmed.dropLast(1) else trimmed
            val name = tagName(body)
            if (name.isEmpty()) continue

            // HTML implicitly closes an open <p> (or list/table cell) when a new
            // one starts. Without this, unclosed markup nests the whole chapter
            // inside the first paragraph and most of the text disappears.
            while (stack.size > 1 && stack.last().tag in IMPLICITLY_CLOSED && stack.last().tag == name) {
                stack.removeAt(stack.size - 1)
            }

            val element = Node(tag = name, attributes = attributesOf(body))
            element.parent = stack.last()
            stack.last().children.add(element)

            if (selfClosing || name in VOID_TAGS) continue
            if (name == "script" || name == "style") {
                val close = indexOfIgnoreCase(html, "</$name", index)
                if (close >= 0) {
                    val end = html.indexOf('>', close)
                    index = if (end < 0) html.length else end + 1
                } else {
                    index = html.length
                }
                continue
            }
            stack.add(element)
        }
        return root
    }

    private fun tagName(raw: String): String {
        val name = StringBuilder()
        for (ch in raw) {
            if (ch.isWhitespace() || ch == '/' || ch == '>') break
            name.append(ch.lowercaseChar())
        }
        return name.toString()
    }

    private fun attributesOf(raw: String): Map<String, String> {
        val attributes = mutableMapOf<String, String>()
        val pattern = Regex("""([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*("([^"]*)"|'([^']*)'|([^\s"'>]+))""")
        for (match in pattern.findAll(raw)) {
            val name = match.groupValues[1].lowercase()
            val value = when {
                match.groupValues[3].isNotEmpty() -> match.groupValues[3]
                match.groupValues[4].isNotEmpty() -> match.groupValues[4]
                else -> match.groupValues[5]
            }
            attributes[name] = decodeEntities(value)
        }
        return attributes
    }

    private fun indexOfIgnoreCase(haystack: String, needle: String, from: Int): Int {
        val limit = haystack.length - needle.length
        if (limit < from) return -1
        for (start in from..limit) {
            if (haystack.regionMatches(start, needle, 0, needle.length, ignoreCase = true)) return start
        }
        return -1
    }

    // ---- Reading ----

    private fun findHeading(document: Node): String? {
        val heading = findFirst(document) { it.tag in setOf("h1", "h2", "h3", "h4") } ?: return null
        val text = cleanText(textOf(heading, false))
        return text.ifEmpty { null }
    }

    private fun findFirst(node: Node, predicate: (Node) -> Boolean): Node? {
        if (node.isElement && predicate(node)) return node
        for (child in node.children) {
            findFirst(child, predicate)?.let { return it }
        }
        return null
    }

    private fun descendants(node: Node): Sequence<Node> = sequence {
        for (child in node.children) {
            if (child.isElement) {
                yield(child)
                yieldAll(descendants(child))
            }
        }
    }

    private fun elements(node: Node): List<Node> = descendants(node).toList()

    /** Block elements in document order. */
    private fun blockElements(node: Node): List<Node> =
        descendants(node).filter { it.tag in BLOCK_TAGS }.toList()

    private fun hasAncestor(node: Node, tag: String): Boolean {
        var current = node.parent
        while (current != null) {
            if (current.tag == tag) return true
            current = current.parent
        }
        return false
    }

    private fun hasVerbatimAncestor(node: Node): Boolean = hasAncestor(node, "pre")

    private fun isHeading(tag: String): Boolean = tag in setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private fun isVerbatim(tag: String): Boolean = tag == "pre"

    /**
     * Collect the text of a node, honouring `<br>` and preformatted whitespace.
     */
    private fun textOf(node: Node, verbatim: Boolean): String {
        val out = StringBuilder()
        collectText(node, verbatim, out)
        return out.toString()
    }

    private fun collectText(node: Node, verbatim: Boolean, out: StringBuilder) {
        if (node.isText) {
            val text = node.text ?: return
            if (verbatim) out.append(text) else out.append(collapseInline(text))
            return
        }
        val tag = node.tag ?: return
        when {
            tag == "br" -> {
                out.append('\n')
                return
            }
            // Images carry their own representation; alt text must not be
            // spliced into the running prose.
            tag == "img" -> return
            tag in SKIPPED_TAGS -> return
        }
        val inner = verbatim || isVerbatim(tag)
        for (child in node.children) collectText(child, inner, out)
    }

    /**
     * Collapse whitespace the way HTML does, but keep a single leading and
     * trailing space so inline runs can be joined without welding words together.
     */
    private fun collapseInline(raw: String): String {
        val out = StringBuilder(raw.length)
        var inSpace = false
        for (ch in raw) {
            if (ch.isWhitespace()) {
                inSpace = true
            } else {
                if (inSpace && out.isNotEmpty()) out.append(' ')
                inSpace = false
                out.append(ch)
            }
        }
        if (inSpace && out.isNotEmpty()) out.append(' ')
        return out.toString()
    }

    /**
     * Trim a paragraph's text without destroying its internal structure.
     *
     * Ordinary prose is collapsed to single spaces, but a newline that came from
     * a `<br>` is a deliberate line break and survives. Verbatim text keeps all
     * of its whitespace and only loses leading and trailing blank lines.
     */
    private fun finishParagraph(raw: String, verbatim: Boolean): String {
        if (verbatim) {
            return raw.trim('\n', '\r').replace("\r\n", "\n").replace('\r', '\n')
        }
        val out = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw) {
            when {
                ch == '\n' -> {
                    while (out.isNotEmpty() && out.last() == ' ') out.deleteCharAt(out.length - 1)
                    if (out.isNotEmpty()) out.append('\n')
                    pendingSpace = false
                }
                ch.isWhitespace() -> pendingSpace = true
                else -> {
                    if (pendingSpace && out.isNotEmpty() && out.last() != '\n') out.append(' ')
                    pendingSpace = false
                    out.append(ch)
                }
            }
        }
        return out.toString().trim()
    }

    // ---- Entities ----

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to "\u00A0", "mdash" to "\u2014", "ndash" to "\u2013",
        "hellip" to "\u2026", "lsquo" to "\u2018", "rsquo" to "\u2019",
        "ldquo" to "\u201C", "rdquo" to "\u201D", "copy" to "\u00A9",
        "reg" to "\u00AE", "times" to "\u00D7", "laquo" to "\u00AB",
        "raquo" to "\u00BB", "deg" to "\u00B0", "middot" to "\u00B7",
        "shy" to "\u00AD", "eacute" to "\u00E9", "egrave" to "\u00E8",
    )

    fun decodeEntities(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val ch = raw[index]
            if (ch != '&') {
                out.append(ch)
                index++
                continue
            }
            val semi = raw.indexOf(';', index)
            if (semi < 0 || semi - index > 12) {
                out.append(ch)
                index++
                continue
            }
            val entity = raw.substring(index + 1, semi)
            val decoded = when {
                entity.startsWith("#x") || entity.startsWith("#X") ->
                    entity.substring(2).toIntOrNull(16)?.let { codePoint ->
                        if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else null
                    }
                entity.startsWith("#") ->
                    entity.substring(1).toIntOrNull()?.let { codePoint ->
                        if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else null
                    }
                else -> NAMED_ENTITIES[entity.lowercase()]
            }
            if (decoded != null) {
                out.append(decoded)
                index = semi + 1
            } else {
                out.append(ch)
                index++
            }
        }
        return out.toString()
    }
}
