package dev.estante.app.ui

import dev.estante.core.book.BookEntry
import dev.estante.core.zlib.SearchBook
import dev.estante.core.zlib.SearchOptions

/** One choice in a filter, matching the desktop app's pickers. */
data class FilterOption(val value: String, val label: String)

/**
 * File types the mirrors can return. The order is the desktop's, so a file type
 * means the same thing on both apps.
 */
val SEARCH_EXTENSIONS: List<FilterOption> = listOf(
    FilterOption("", "All"),
    FilterOption("epub", "EPUB"),
    FilterOption("pdf", "PDF"),
    FilterOption("mobi", "MOBI"),
    FilterOption("azw3", "AZW3"),
    FilterOption("txt", "TXT"),
    FilterOption("fb2", "FB2"),
)

/**
 * The language filter. English is the default the desktop app searches with,
 * and it is also the default here.
 */
val SEARCH_LANGUAGES: List<FilterOption> = listOf(
    FilterOption("", "Any language"),
    FilterOption("english", "English"),
    FilterOption("spanish", "Spanish"),
    FilterOption("french", "French"),
    FilterOption("german", "German"),
    FilterOption("italian", "Italian"),
    FilterOption("portuguese", "Portuguese"),
    FilterOption("russian", "Russian"),
    FilterOption("chinese", "Chinese"),
    FilterOption("japanese", "Japanese"),
    FilterOption("korean", "Korean"),
    FilterOption("arabic", "Arabic"),
    FilterOption("hindi", "Hindi"),
    FilterOption("dutch", "Dutch"),
    FilterOption("polish", "Polish"),
    FilterOption("turkish", "Turkish"),
    FilterOption("ukrainian", "Ukrainian"),
)

const val DEFAULT_SEARCH_LANGUAGE: String = "english"

/**
 * What the mirror is asked for: the query's filters as the API's
 * `extensions[]` and `languages[]` fields, omitting an empty "any" choice.
 */
fun searchOptions(
    ext: String,
    language: String,
    page: Int = 1,
    count: Int = 20,
): SearchOptions = SearchOptions(
    page = page,
    count = count,
    extensions = listOfNotNull(ext.trim().lowercase().takeIf { it.isNotEmpty() }),
    languages = listOfNotNull(language.trim().lowercase().takeIf { it.isNotEmpty() }),
)

/** Every format a mirror offers for one title, best format first. */
data class SearchGroup(
    val key: String,
    val title: String,
    val author: String,
    val year: String,
    val language: String,
    val cover: String,
    val formats: List<SearchBook>,
    /** Set when the shelf already holds this book, so the row offers Open. */
    val bookId: String? = null,
) {
    val preferred: SearchBook get() = formats.first()
}

/**
 * EPUB reads best here, then PDF, then the Kindle containers, then plain text —
 * the same order the desktop app sorts formats in.
 */
fun formatRank(extension: String): Int = when (extension.trim().lowercase()) {
    "epub" -> 0
    "pdf" -> 1
    "mobi" -> 2
    "azw3" -> 3
    "fb2" -> 4
    "txt" -> 5
    else -> 6
}

/** First letters of the first two words, for the cover fallback. */
fun monogram(title: String): String = title
    .split(' ', '\t')
    .filter { it.isNotBlank() }
    .take(2)
    .mapNotNull { it.firstOrNull()?.uppercaseChar() }
    .joinToString("")

private fun normalise(value: String): String = value.trim().lowercase()

/**
 * Fold the mirror's per-file rows into one row per title+author, the way the
 * desktop app does, so a book available as EPUB and PDF is one choice.
 */
fun groupResults(books: List<SearchBook>): List<SearchGroup> {
    val groups = mutableListOf<SearchGroup>()
    for (book in books) {
        val key = "${normalise(book.title)}|${normalise(book.author)}"
        val index = groups.indexOfFirst { it.key == key }
        if (index >= 0) {
            val existing = groups[index]
            groups[index] = existing.copy(
                cover = existing.cover.ifBlank { book.cover },
                formats = existing.formats + book,
            )
        } else {
            groups += SearchGroup(
                key = key,
                title = book.title,
                author = book.author,
                year = book.year,
                language = book.language,
                cover = book.cover,
                formats = listOf(book),
            )
        }
    }
    return groups.map { group -> group.copy(formats = group.formats.sortedBy { formatRank(it.extension) }) }
}

/**
 * Results with their shelf state attached.
 *
 * A book counts as "in your library" when the shelf holds the same title and
 * either the same author or no author on one side — mirror metadata is loose,
 * so the match has to be too. A finished download also pins the exact entry it
 * created, which covers books whose stored metadata differs from the mirror's.
 */
fun searchRows(
    books: List<SearchBook>,
    library: List<BookEntry> = emptyList(),
    downloads: List<DownloadTask> = emptyList(),
): List<SearchGroup> = groupResults(books).map { group ->
    val title = normalise(group.title)
    val author = normalise(group.author)
    val shelf = library.firstOrNull { entry ->
        normalise(entry.title) == title &&
            (normalise(entry.author) == author ||
                normalise(entry.author).isEmpty() ||
                author.isEmpty())
    } ?: library.firstOrNull { entry ->
        downloads.any { task ->
            task.phase == DownloadPhase.Done &&
                task.bookId == entry.id &&
                normalise(task.title) == title
        }
    }
    group.copy(bookId = shelf?.id)
}

/** Starter picks shown before the first search; tapping one runs a search. */
val RECOMMENDED_BOOKS: List<SearchBook> = listOf(
    "The Great Gatsby" to "F. Scott Fitzgerald" to "1925",
    "Pride and Prejudice" to "Jane Austen" to "1813",
    "Nineteen Eighty-Four" to "George Orwell" to "1949",
    "To Kill a Mockingbird" to "Harper Lee" to "1960",
    "The Hobbit" to "J. R. R. Tolkien" to "1937",
    "Dune" to "Frank Herbert" to "1965",
    "The Odyssey" to "Homer" to "",
    "Jane Eyre" to "Charlotte Brontë" to "1847",
    "The Brothers Karamazov" to "Fyodor Dostoevsky" to "1880",
    "Moby-Dick" to "Herman Melville" to "1851",
    "Frankenstein" to "Mary Shelley" to "1818",
    "The Picture of Dorian Gray" to "Oscar Wilde" to "1890",
).map { (pair, year) ->
    val (title, author) = pair
    SearchBook(
        title = title,
        author = author,
        year = year,
        language = "English",
        extension = "epub",
    )
}
