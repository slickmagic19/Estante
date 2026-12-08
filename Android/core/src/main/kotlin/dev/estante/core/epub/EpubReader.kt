package dev.estante.core.epub

import dev.estante.core.text.BookEncoding
import dev.estante.core.text.Chapter
import dev.estante.core.text.ChapterImage
import dev.estante.core.text.CoverImage
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Markup
import dev.estante.core.text.XmlElement
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class EpubError(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Parse an EPUB into a structured, renderable book.
 *
 * The spine defines reading order, the table of contents supplies chapter
 * names, and each image reference is resolved against the chapter's own path so
 * illustrations land on the right page.
 */
object EpubReader {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String,
        val path: String,
    )

    fun open(path: File): EpubBook {
        val zip = try {
            ZipFile(path)
        } catch (error: Exception) {
            throw EpubError("cannot open archive: ${error.message}", error)
        }
        zip.use { archive ->
            val entries: Map<String, ZipEntry> = archive.entries().toList().associateBy { it.name }

            fun read(name: String): ByteArray? {
                val entry = entries[name] ?: return null
                return try {
                    archive.getInputStream(entry).use(InputStream::readBytes)
                } catch (error: Exception) {
                    null
                }
            }

            val containerBytes = read("META-INF/container.xml")
                ?: throw EpubError("missing META-INF/container.xml")
            val container = Markup.document(BookEncoding.decode(containerBytes).text)
            val rootfile = container.all("rootfile").firstOrNull()?.attribute("full-path")
                ?: throw EpubError("missing package document")

            val opfBytes = read(rootfile) ?: throw EpubError("missing package document")
            val opf = Markup.document(BookEncoding.decode(opfBytes).text)
            val opfPath = normalizePath(rootfile)

            val title = opf.all("title").firstOrNull()?.ownText()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Untitled"
            val author = opf.all("creator").firstOrNull()?.ownText()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Unknown"
            val language = opf.all("language").firstOrNull()?.ownText()?.trim().orEmpty()
            val publisher = opf.all("publisher").firstOrNull()?.ownText()?.trim().orEmpty()

            val manifest: Map<String, ManifestItem> = opf.all("item").mapNotNull { element ->
                val id = element.attribute("id") ?: return@mapNotNull null
                val href = element.attribute("href") ?: return@mapNotNull null
                val item = ManifestItem(
                    id = id,
                    href = href,
                    mediaType = element.attribute("media-type").orEmpty(),
                    properties = element.attribute("properties").orEmpty(),
                    path = resolveRelative(opfPath, href) ?: href,
                )
                id to item
            }.toMap()

            val spineIds = opf.all("itemref").mapNotNull { it.attribute("idref") }
            val byPath: Map<String, ManifestItem> = manifest.values.associateBy { it.path }

            val coverId = opf.all("meta")
                .firstOrNull { it.attribute("name") == "cover" }
                ?.attribute("content")
            val coverItem = manifest[coverId]
                ?: manifest.values.firstOrNull { it.properties.split(' ').contains("cover-image") }
            val cover = coverItem?.let { item ->
                read(item.path)?.takeIf { it.isNotEmpty() && isImage(item.mediaType) }?.let {
                    CoverImage(it, item.mediaType.ifBlank { sniffMime(it) })
                }
            }

            val tocTitles = collectTocTitles(opf, opfPath, manifest, ::read)

            val chapters = mutableListOf<Chapter>()
            spineIds.forEachIndexed { index, idref ->
                val item = manifest[idref]
                val bytes = item?.let { read(it.path) }
                if (item == null || bytes == null || bytes.isEmpty()) return@forEachIndexed
                val raw = BookEncoding.decode(bytes).text
                if (raw.isBlank()) return@forEachIndexed

                val (heading, paragraphs) = Markup.extractChapter(raw)
                val title = tocTitles[normalizePath(item.path)]
                    ?: tocTitles[item.path]
                    ?: heading?.takeIf { it.isNotBlank() }
                    ?: "Chapter ${index + 1}"

                val images = collectImages(raw, item.path, byPath, ::read)
                chapters.add(
                    Chapter(
                        title = title,
                        paragraphs = paragraphs,
                        image = null,
                        images = images,
                    ),
                )
            }

            // Title pages and image-only front matter produce no paragraphs.
            // Prefer readable chapters; keep image-only ones so the reader can
            // still show something.
            val visible = if (chapters.any { it.paragraphs.isNotEmpty() }) {
                chapters.filter { it.paragraphs.isNotEmpty() || it.images.isNotEmpty() }
            } else {
                chapters
            }

            return EpubBook(
                title = title,
                author = author,
                language = language,
                publisher = publisher,
                cover = cover,
                chapters = visible,
            )
        }
    }

    private fun collectTocTitles(
        opf: XmlElement,
        opfPath: String,
        manifest: Map<String, ManifestItem>,
        read: (String) -> ByteArray?,
    ): Map<String, String> {
        val titles = mutableMapOf<String, String>()

        val navItem = manifest.values.firstOrNull {
            it.properties.split(' ').contains("nav") && it.mediaType.contains("html")
        }
        if (navItem != null) {
            val bytes = read(navItem.path)
            if (bytes != null) {
                val document = Markup.document(BookEncoding.decode(bytes).text)
                val navs = document.all("nav")
                val tocNav = navs.firstOrNull { (it.attribute("type") ?: "").contains("toc") }
                    ?: navs.firstOrNull()
                val scope = tocNav ?: document
                for (anchor in scope.all("a")) {
                    val href = anchor.attribute("href") ?: continue
                    val label = Markup.cleanText(anchor.ownText())
                    if (label.isEmpty()) continue
                    recordTitle(titles, navItem.path, href, label)
                }
                if (titles.isNotEmpty()) return titles
            }
        }

        val ncxItem = manifest.values.firstOrNull {
            it.mediaType.contains("dtbncx") || it.path.endsWith(".ncx", ignoreCase = true)
        }
        if (ncxItem != null) {
            val bytes = read(ncxItem.path)
            if (bytes != null) {
                val document = Markup.document(BookEncoding.decode(bytes).text)
                for (point in document.all("navpoint")) {
                    val label = Markup.cleanText(point.first("navlabel")?.ownText().orEmpty())
                    val src = point.first("content")?.let { content ->
                        content.attribute("src") ?: content.ownText()
                    }
                    if (label.isEmpty() || src.isNullOrBlank()) continue
                    recordTitle(titles, ncxItem.path, src, label)
                }
            }
        }
        return titles
    }

    private fun recordTitle(
        titles: MutableMap<String, String>,
        basePath: String,
        href: String,
        label: String,
    ) {
        val resolved = resolveRelative(basePath, href) ?: return
        titles[normalizePath(resolved)] = label
        titles[resolved] = label
        resolved.substringAfterLast('/').let { titles.putIfAbsent(it, label) }
    }

    /**
     * Resolve the images referenced by a chapter back to their bytes.
     *
     * EPUB image sources are relative to the chapter's own path, so
     * `../Images/a.png` in `OEBPS/Text/ch1.xhtml` means `OEBPS/Images/a.png`.
     */
    private fun collectImages(
        raw: String,
        chapterPath: String,
        byPath: Map<String, ManifestItem>,
        read: (String) -> ByteArray?,
    ): List<ChapterImage> {
        val images = mutableListOf<ChapterImage>()
        val seen = mutableSetOf<String>()
        for (reference in Markup.images(raw)) {
            if (reference.src.startsWith("data:")) continue
            val resolved = resolveRelative(chapterPath, reference.src) ?: continue
            if (!seen.add(resolved)) continue
            val item = byPath[resolved] ?: byPath[resolved.lowercase()] ?: continue
            val bytes = read(item.path) ?: continue
            if (bytes.isEmpty()) continue
            images.add(
                ChapterImage(
                    bytes = bytes,
                    mime = item.mediaType.ifBlank { sniffMime(bytes) },
                    alt = reference.alt,
                ),
            )
        }
        return images
    }

    /**
     * Resolve `href` against the directory of `basePath`, collapsing `.` and
     * `..` segments. Paths in an EPUB are always forward-slashed.
     */
    fun resolveRelative(basePath: String, href: String): String? {
        val cleaned = href.substringBefore('#').substringBefore('?')
        if (cleaned.isEmpty()) return null
        val segments = normalizePath(basePath).split('/').toMutableList()
        if (segments.isNotEmpty()) segments.removeAt(segments.size - 1)
        for (part in cleaned.split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.size - 1)
                else -> segments.add(decodePart(part))
            }
        }
        val joined = segments.filter { it.isNotEmpty() }.joinToString("/")
        return if (joined.isEmpty()) null else joined
    }

    fun normalizePath(path: String): String =
        path.trimStart('/').removePrefix("./").replace(Regex("/+"), "/")

    private fun decodePart(part: String): String =
        runCatching { URLDecoder.decode(part, "UTF-8") }.getOrDefault(part)

    private fun isImage(mediaType: String): Boolean =
        mediaType.startsWith("image/") || mediaType.isEmpty()

    private fun sniffMime(bytes: ByteArray): String = dev.estante.core.cover.Covers.mimeFor(bytes)
}
