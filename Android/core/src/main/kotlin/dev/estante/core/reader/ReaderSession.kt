package dev.estante.core.reader

import dev.estante.core.book.BookEntry
import dev.estante.core.epub.EpubReader
import dev.estante.core.fb2.Fb2Reader
import dev.estante.core.format.BookFormat
import dev.estante.core.format.BookFormats
import dev.estante.core.format.DetectionSource
import dev.estante.core.mobi.MobiReader
import dev.estante.core.text.Chapter
import dev.estante.core.text.CoverImage
import dev.estante.core.text.EpubBook
import dev.estante.core.txt.TxtReader
import java.io.File

class ReaderException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Renders PDF pages for the reader.
 *
 * A PDF page is drawn on demand and shown as an image, one page at a time so a
 * 900-page document does not grow the reader without bound.
 */
interface PageRasterizer {
    fun pageCount(path: String): Int

    /** Render `index` (0-based) at roughly `targetWidthPx`, as PNG bytes. */
    fun renderPage(path: String, index: Int, targetWidthPx: Int): CoverImage?
}

/** A book that is currently open in the reader, plus the current chapter. */
class ReaderSession private constructor(
    val bookId: String,
    book: EpubBook,
    chapter: Int,
    /** The format the file actually turned out to be. */
    val format: BookFormat,
    /** How that format was decided. */
    val detectedBy: DetectionSource,
    /** The file the session was opened from. PDF pages render from this path. */
    val sourcePath: String,
    private val rasterizer: PageRasterizer?,
    /** True when the book's pages must be drawn as images (PDF). */
    val usesPageImages: Boolean = false,
) {
    var book: EpubBook = book
        private set

    var chapter: Int = chapter
        private set

    /**
     * How far into the current chapter the reader sits, as a fraction of that
     * chapter's scrollable height. The screen reports it as the reader scrolls
     * and uses it to reopen on the same spot.
     */
    var chapterOffset: Float = 0f
        private set

    /** The width PDF pages are rasterised at. */
    val pdfRenderWidth: Int = PDF_RENDER_WIDTH

    /**
     * Open a library entry, resuming at the last recorded chapter.
     *
     * The file's bytes decide which parser runs, not the extension it was
     * imported under: a renamed PDF opens as a PDF instead of failing as an
     * EPUB, and a book with no extension at all still opens.
     */
    companion object {
        /** PDF pages render at this width and scale with the display. */
        const val PDF_RENDER_WIDTH: Int = 1240

        fun open(entry: BookEntry, rasterizer: PageRasterizer? = null): ReaderSession {
            val file = entry.filePath.let(::File)
            val detected = try {
                BookFormats.detectFile(file)
            } catch (error: Exception) {
                // The file could not be read at all; fall back to the extension so
                // the error message names the format the user expects.
                val format = BookFormat.fromExtension(entry.format) ?: BookFormat.Txt
                dev.estante.core.format.Detected(format, DetectionSource.Extension)
            }

            if (!detected.format.readable) {
                throw ReaderException("Estante can’t read this file format (this is a ${detected.format.label} file).")
            }

            val path = entry.filePath
            val book = when (detected.format) {
                BookFormat.Epub -> try {
                    EpubReader.open(file)
                } catch (error: Exception) {
                    throw ReaderException("Could not open this EPUB: ${error.message}", error)
                }

                BookFormat.Pdf -> {
                    // A PDF is read as pages: the platform renderer draws each
                    // one and the reader lets you zoom into it.
                    val pages = try {
                        rasterizer?.pageCount(path) ?: 0
                    } catch (error: Exception) {
                        throw ReaderException("Could not open this PDF: ${error.message}", error)
                    }
                    if (pages <= 0) {
                        throw ReaderException("Could not open this PDF: the page renderer is unavailable.")
                    }
                    EpubBook(
                        title = "",
                        author = "",
                        chapters = List(pages) { index -> Chapter(title = "Page ${index + 1}") },
                    )
                }

                BookFormat.Mobi, BookFormat.Azw3 -> try {
                    MobiReader.open(file)
                } catch (error: Exception) {
                    throw ReaderException("Could not open this MOBI: ${error.message}", error)
                }

                BookFormat.Fb2 -> try {
                    Fb2Reader.open(file)
                } catch (error: Exception) {
                    throw ReaderException("Could not open this file: ${error.message}", error)
                }

                BookFormat.Txt -> try {
                    TxtReader.open(file)
                } catch (error: Exception) {
                    throw ReaderException("Could not open this file: ${error.message}", error)
                }

                BookFormat.Djvu -> throw ReaderException(
                    "Estante can’t read this file format (this is a ${BookFormat.Djvu.label} file).",
                )
            }

            // PDFs carry no metadata, so their parser falls back to the file name
            // and "Unknown". Show the library's title and author instead.
            var titled = book
            val fileStem = file.name.substringBeforeLast('.', file.name)
            if (book.title.isBlank() || book.title == "Untitled" || book.title == fileStem) {
                if (entry.title.isNotBlank()) titled = titled.copy(title = entry.title)
            }
            if (titled.author.isBlank() || titled.author == "Unknown") {
                if (entry.author.isNotBlank()) titled = titled.copy(author = entry.author)
            }

            val needsImages = detected.format == BookFormat.Pdf

            val session = ReaderSession(
                bookId = entry.id,
                book = titled,
                chapter = 0,
                format = detected.format,
                detectedBy = detected.source,
                sourcePath = entry.filePath,
                rasterizer = rasterizer,
                usesPageImages = needsImages,
            )
            session.goTo(entry.currentPage)
            // Resume on the exact spot left inside that chapter, not its first line.
            session.setChapterOffset(entry.chapterOffset)

            // Rasterising PDF pages is slow, so render only the page the reader
            // is about to show; the rest are rendered on navigation.
            if (needsImages && !session.ensureCurrentPageImage()) {
                throw ReaderException("Could not open this PDF: the page could not be rendered.")
            }

            return session
        }

        /** Build a session from an already-parsed book. */
        fun fromBook(
            bookId: String,
            book: EpubBook,
            startChapter: Int,
            format: BookFormat = BookFormat.Epub,
        ): ReaderSession {
            val fresh = ReaderSession(
                bookId = bookId,
                book = book,
                chapter = 0,
                format = format,
                detectedBy = DetectionSource.Extension,
                sourcePath = "",
                rasterizer = null,
            )
            fresh.goTo(startChapter)
            return fresh
        }
    }

    /**
     * Render the current page for formats that are rasterised lazily (PDF).
     * Only one page image is kept in memory at a time.
     */
    fun ensureCurrentPageImage(): Boolean {
        if (format != BookFormat.Pdf || !usesPageImages) return true
        val raster = rasterizer ?: return false
        val index = chapter
        if (book.chapters.getOrNull(index)?.image != null) return true
        val image = try {
            raster.renderPage(sourcePath, index, PDF_RENDER_WIDTH)
        } catch (error: Exception) {
            null
        } ?: return false

        val cleared = book.chapters.mapIndexed { position, page ->
            if (position == index) page.copy(image = image) else page.copy(image = null)
        }
        book = EpubBook(
            title = book.title,
            author = book.author,
            language = book.language,
            publisher = book.publisher,
            cover = book.cover,
            chapters = cleared,
        )
        return true
    }

    fun total(): Int = book.chapters.size

    fun current(): Chapter? = book.chapters.getOrNull(chapter)

    fun isEmpty(): Boolean = book.chapters.isEmpty()

    /** Progress through the book, based on the chapter being read. */
    fun progress(): Float {
        val total = total()
        return if (total == 0) 0f else ((chapter + 1).toFloat() / total).coerceIn(0f, 1f)
    }

    fun progressPercent(): Int = Math.round(progress() * 100f)

    fun canGoPrev(): Boolean = chapter > 0

    fun canGoNext(): Boolean = !isEmpty() && chapter + 1 < total()

    /** Move to a chapter, clamped to the book. Returns whether it changed. */
    fun goTo(index: Int): Boolean {
        val total = total()
        if (total == 0) return false
        val next = index.coerceIn(0, total - 1)
        if (next == chapter) return false
        chapter = next
        // A new chapter starts at its first line; the previous position belonged
        // to the chapter we just left.
        chapterOffset = 0f
        ensureCurrentPageImage()
        return true
    }

    /** Record how far into the current chapter the reader has scrolled. */
    fun setChapterOffset(fraction: Float) {
        chapterOffset = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    }

    fun next(): Boolean = goTo(chapter + 1)

    fun prev(): Boolean = if (chapter == 0) false else goTo(chapter - 1)

    /** Chapter labels for the table of contents. */
    fun toc(): List<String> = book.chapters.mapIndexed { index, chapter ->
        chapter.title.trim().ifEmpty { "Chapter ${index + 1}" }
    }

}
