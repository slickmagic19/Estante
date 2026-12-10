package dev.estante.core.library

import dev.estante.core.EstanteJson
import dev.estante.core.book.BookEntry
import dev.estante.core.book.FINISHED_THRESHOLD
import kotlinx.serialization.Serializable
import java.io.File

/** How the library grid is ordered. */
@Serializable
enum class SortMode(val label: String) {
    Recent("Recent"),
    Title("Title"),
    Author("Author"),
    ;

    companion object {
        val default: SortMode = Recent

        fun all(): List<SortMode> = entries
    }
}

/** Quick shelf views offered above the library grid. */
enum class LibraryFilter(val label: String) {
    All("All"),
    Reading("Reading"),
    Finished("Finished"),
    Favorites("Favorites"),
    ;

    fun matches(book: BookEntry): Boolean = when (this) {
        All -> true
        Reading -> book.isInProgress
        Finished -> book.isFinished
        Favorites -> book.favorite
    }

    companion object {
        fun all(): List<LibraryFilter> = entries
    }
}

/** Books that match the current search and shelf filter, in display order. */
fun filteredBooks(
    books: List<BookEntry>,
    query: String,
    filter: LibraryFilter,
    sort: SortMode,
): List<BookEntry> {
    val needle = query.trim().lowercase()
    val visible = books.filter { book ->
        filter.matches(book) && (
            needle.isEmpty() ||
                book.title.lowercase().contains(needle) ||
                book.author.lowercase().contains(needle)
            )
    }

    return when (sort) {
        SortMode.Recent -> visible.sortedByDescending { it.activityAt }
        SortMode.Title -> visible.sortedWith(
            compareBy({ it.title.lowercase() }, { it.author.lowercase() }),
        )
        SortMode.Author -> visible.sortedWith(
            compareBy({ it.author.lowercase() }, { it.title.lowercase() }),
        )
    }
}

/** The book a reader is most likely to want to resume. */
fun continueReading(books: List<BookEntry>): BookEntry? =
    books.filter { it.isInProgress }.maxByOrNull { it.activityAt }

@Serializable
data class Library(val books: List<BookEntry> = emptyList()) {

    /**
     * Add a book, replacing any entry that points at the same file so that
     * re-importing a book does not duplicate it on the shelf.
     */
    fun add(book: BookEntry): Library {
        val existing = books.indexOfFirst { it.filePath == book.filePath }
        return if (existing >= 0) {
            copy(books = books.toMutableList().also { it[existing] = book })
        } else {
            copy(books = books + book)
        }
    }

    fun remove(id: String): Pair<Library, BookEntry?> {
        val book = books.firstOrNull { it.id == id } ?: return this to null
        return copy(books = books.filterNot { it.id == id }) to book
    }

    fun get(id: String): BookEntry? = books.firstOrNull { it.id == id }

    /**
     * Record which chapter was reached and refresh the resume position.
     *
     * [offset] is how far into that chapter the reader had scrolled, as a
     * fraction of the chapter's scrollable height, so reopening the book lands
     * on the same spot instead of the chapter's first line.
     */
    fun recordProgress(
        id: String,
        chapter: Int,
        total: Int,
        offset: Float = 0f,
        now: Long = System.currentTimeMillis(),
    ): Library {
        val book = get(id) ?: return this
        val within = if (offset.isNaN()) 0f else offset.coerceIn(0f, 1f)
        val updated = if (total == 0) {
            book.copy(
                pageCount = 0,
                progress = 0f,
                currentPage = 0,
                chapterOffset = 0f,
                lastReadAt = now,
            )
        } else {
            val clamped = chapter.coerceIn(0, total - 1)
            book.copy(
                pageCount = total,
                progress = ((clamped + 1).toFloat() / total.toFloat()).coerceIn(0f, 1f),
                currentPage = clamped,
                chapterOffset = within,
                lastReadAt = now,
            )
        }
        return copy(books = books.map { if (it.id == id) updated else it })
    }

    /** Flip the favorite flag. Returns whether the book is now a favorite. */
    fun toggleFavorite(id: String): Pair<Library, Boolean> {
        val book = get(id) ?: return this to false
        val next = !book.favorite
        return copy(books = books.map { if (it.id == id) it.copy(favorite = next) else it }) to next
    }

    /** Replace one book's cover path (used when artwork is imported later). */
    fun withCover(id: String, coverPath: String?): Library =
        copy(books = books.map { if (it.id == id) it.copy(coverPath = coverPath) else it })

    /** Remove entries whose backing file no longer exists. */
    fun pruneMissing(exists: (String) -> Boolean): Library =
        copy(books = books.filter { it.filePath.isEmpty() || exists(it.filePath) })

    fun inProgressCount(): Int = books.count { it.isInProgress }

    fun finishedCount(): Int = books.count { it.isFinished }

    fun favoriteCount(): Int = books.count { it.favorite }

    /** The shelf summary line, e.g. "4 books · 1 in progress · 1 finished". */
    fun summary(): String {
        val total = books.size
        val builder = StringBuilder("$total book${if (total == 1) "" else "s"}")
        val reading = inProgressCount()
        val finished = finishedCount()
        if (reading > 0) builder.append(" · $reading in progress")
        if (finished > 0) builder.append(" · $finished finished")
        return builder.toString()
    }

    companion object {
        const val FILE_NAME: String = "library.json"
        const val FINISHED_AT: Float = FINISHED_THRESHOLD
    }
}

/** Reads and writes the library file. */
interface LibraryStore {
    fun load(): Library
    fun save(library: Library)
}

class JsonLibraryStore(private val file: File) : LibraryStore {

    override fun load(): Library {
        if (!file.isFile) return Library()
        return runCatching {
            EstanteJson.instance.decodeFromString(Library.serializer(), file.readText())
        }.getOrElse { Library() }
    }

    override fun save(library: Library) {
        file.parentFile?.mkdirs()
        val bytes = EstanteJson.instance
            .encodeToString(Library.serializer(), library)
            .toByteArray(Charsets.UTF_8)
        // Write through a temporary file so a crash mid-write cannot destroy a
        // library the user spent time building.
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeBytes(bytes)
        if (file.exists()) file.delete()
        if (!temp.renameTo(file)) {
            file.writeBytes(bytes)
            temp.delete()
        }
    }
}
