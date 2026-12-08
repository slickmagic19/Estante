package dev.estante.app.data

import android.content.Context
import dev.estante.core.epub.EpubReader
import dev.estante.core.fb2.Fb2Reader
import dev.estante.core.format.BookFormat
import dev.estante.core.format.BookFormats
import dev.estante.core.book.BookEntry
import dev.estante.core.cover.Covers
import dev.estante.core.mobi.MobiReader
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Every place Estante keeps its files inside the app's private storage. */
class AppStorage(context: Context) {
    val root: File = context.filesDir
    val booksDir: File = File(root, "books")
    val coversDir: File = File(root, "covers")
    val downloadsDir: File = File(root, "downloads")
    val configFile: File = File(root, "config.json")
    val libraryFile: File = File(root, "library.json")

    fun ensureDirectories() {
        booksDir.mkdirs()
        coversDir.mkdirs()
        downloadsDir.mkdirs()
    }

    /** Book files, in bytes, excluding covers and downloads. */
    fun booksSizeBytes(): Long =
        booksDir.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
}

/** Metadata already known about a file, e.g. from a search result. */
data class ImportHints(val title: String? = null, val author: String? = null, val format: String? = null)

/**
 * Copies a book into the library and reads what it can from the file itself.
 *
 * The format is decided from the bytes, so a PDF served with an `.epub` name is
 * stored and opened as a PDF.
 */
class BookImporter(private val storage: AppStorage) {

    fun importStream(input: InputStream, displayName: String, hints: ImportHints = ImportHints()): BookEntry {
        storage.ensureDirectories()
        val temp = File.createTempFile("estante-import", ".part", storage.root)
        try {
            input.use { source ->
                temp.outputStream().use { target -> source.copyTo(target) }
            }
            return store(temp, displayName, hints)
        } finally {
            temp.delete()
        }
    }

    fun importFile(file: File, displayName: String = file.name, hints: ImportHints = ImportHints()): BookEntry =
        file.inputStream().use { importStream(it, displayName, hints) }

    private fun store(temp: File, displayName: String, hints: ImportHints): BookEntry {
        val head = ByteArray(4096)
        val read = temp.inputStream().use { it.read(head) }.coerceAtLeast(0)
        val detected = BookFormats.detect(displayName, head.copyOf(read))
        val format = detected.format

        val id = UUID.randomUUID().toString()
        val destination = File(storage.booksDir, "$id.${format.extension}")
        if (!temp.renameTo(destination)) {
            temp.copyTo(destination, overwrite = true)
        }

        val stem = displayName.substringBeforeLast('.', displayName).trim()
        var title = hints.title?.takeIf { it.isNotBlank() } ?: stem.ifBlank { "Untitled" }
        var author = hints.author?.takeIf { it.isNotBlank() } ?: "Unknown"
        var coverPath: String? = null
        var pageCount = 0

        when (format) {
            BookFormat.Epub -> runCatching { EpubReader.open(destination) }.getOrNull()?.let { book ->
                if (book.title.isNotBlank() && book.title != "Untitled") title = book.title
                if (book.author.isNotBlank() && book.author != "Unknown") author = book.author
                pageCount = book.chapters.size
                book.cover?.let { cover -> coverPath = saveCover(id, cover.bytes) }
            }

            BookFormat.Fb2 -> runCatching { Fb2Reader.open(destination) }.getOrNull()?.let { book ->
                if (book.title.isNotBlank() && book.title != "Untitled") title = book.title
                if (book.author.isNotBlank() && book.author != "Unknown") author = book.author
                pageCount = book.chapters.size
                book.cover?.let { cover -> coverPath = saveCover(id, cover.bytes) }
            }

            BookFormat.Mobi, BookFormat.Azw3 -> runCatching { MobiReader.open(destination) }.getOrNull()?.let { book ->
                if (book.title.isNotBlank() && book.title != "Untitled") title = book.title
                if (book.author.isNotBlank() && book.author != "Unknown") author = book.author
                pageCount = book.chapters.size
                book.cover?.let { cover -> coverPath = saveCover(id, cover.bytes) }
            }

            else -> Unit
        }

        return BookEntry(
            id = id,
            title = title,
            author = author,
            format = hints.format?.takeIf { it.isNotBlank() } ?: format.label,
            filePath = destination.absolutePath,
            coverPath = coverPath,
            pageCount = pageCount,
        )
    }

    /**
     * The cover for a book already in the library, for entries added before a
     * format's artwork was read. PDFs have no cover of their own, so their first
     * page stands in for one.
     */
    fun coverFor(entry: BookEntry): String? {
        val file = File(entry.filePath)
        if (!file.isFile) return null
        val head = ByteArray(4096)
        val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        val format = BookFormats.detect(file.name, head.copyOf(read)).format
        val cover = when (format) {
            BookFormat.Epub -> runCatching { EpubReader.open(file) }.getOrNull()?.cover
            BookFormat.Fb2 -> runCatching { Fb2Reader.open(file) }.getOrNull()?.cover
            BookFormat.Mobi, BookFormat.Azw3 -> runCatching { MobiReader.open(file) }.getOrNull()?.cover
            BookFormat.Pdf -> firstPage(entry.filePath)
            else -> null
        } ?: return null
        return saveCover(entry.id, cover.bytes)
    }

    /** A PDF's first page, drawn small, as its cover. */
    private fun firstPage(path: String): dev.estante.core.text.CoverImage? =
        runCatching { PdfPageRasterizer().renderPage(path, 0, COVER_WIDTH) }.getOrNull()

    /** Keep artwork that came from somewhere other than the book file. */
    fun saveCoverFor(id: String, bytes: ByteArray): String? = saveCover(id, bytes)

    private fun saveCover(id: String, bytes: ByteArray): String? = runCatching {
        storage.coversDir.mkdirs()
        val mime = Covers.mimeFor(bytes)
        val file = File(storage.coversDir, "$id.${Covers.extensionFor(mime)}")
        file.writeBytes(bytes)
        file.absolutePath
    }.getOrNull()

    fun deleteBookFiles(entry: BookEntry) {
        runCatching { File(entry.filePath).delete() }
        entry.coverPath?.let { runCatching { File(it).delete() } }
    }

    fun absoluteBooksDir(): String = storage.booksDir.absolutePath

    private companion object {
        /** Covers are thumbnails: this is wide enough for a shelf card. */
        const val COVER_WIDTH = 480
    }
}
