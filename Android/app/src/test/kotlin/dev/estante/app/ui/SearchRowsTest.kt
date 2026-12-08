package dev.estante.app.ui

import dev.estante.core.book.BookEntry
import dev.estante.core.zlib.SearchBook
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The result list's shape: mirrors return one row per file, and the desktop app
 * folds those into one row per book with the best format preselected.
 */
class SearchRowsTest {

    private fun book(
        title: String,
        author: String = "Someone",
        extension: String = "epub",
        id: String = title,
        size: String = "1 MB",
        year: String = "2000",
    ) = SearchBook(
        id = id,
        title = title,
        author = author,
        extension = extension,
        size = size,
        year = year,
        language = "English",
        downloadUrl = "https://example.test/$id",
    )

    private fun entry(id: String, title: String, author: String = "Someone") = BookEntry(
        id = id,
        title = title,
        author = author,
        format = "EPUB",
        filePath = "/books/$id.epub",
    )

    @Test
    fun `formats of one book collapse into a single row`() {
        val rows = groupResults(
            listOf(
                book("Piranesi", extension = "pdf", id = "1"),
                book("Piranesi", extension = "epub", id = "2"),
                book("Piranesi", extension = "mobi", id = "3"),
            ),
        )
        assertEquals(1, rows.size)
        assertEquals(3, rows[0].formats.size)
        assertEquals(listOf("epub", "pdf", "mobi"), rows[0].formats.map { it.extension })
        assertEquals("2", rows[0].preferred.id)
    }

    @Test
    fun `matching ignores case and surrounding space`() {
        val rows = groupResults(
            listOf(
                book("Piranesi ", author = "Susanna Clarke"),
                book("piranesi", author = "SUSANNA CLARKE", extension = "pdf"),
            ),
        )
        assertEquals(1, rows.size)
        assertEquals(2, rows[0].formats.size)
    }

    @Test
    fun `different authors stay apart`() {
        val rows = groupResults(
            listOf(book("Dune", author = "Frank Herbert"), book("Dune", author = "Someone Else")),
        )
        assertEquals(2, rows.size)
    }

    @Test
    fun `the format ranking prefers epub then pdf then kindle then text`() {
        assertEquals(listOf("epub", "pdf", "mobi", "azw3", "fb2", "txt", "cbz").map { formatRank(it) },
            listOf(0, 1, 2, 3, 4, 5, 6))
        assertEquals(0, formatRank("EPUB"))
        assertEquals(6, formatRank("whatever"))
    }

    @Test
    fun `a book on the shelf is marked with its library id`() {
        val rows = searchRows(
            books = listOf(book("Dune", author = "Frank Herbert")),
            library = listOf(entry("lib-1", "Dune", "Frank Herbert")),
        )
        assertEquals("lib-1", rows.single().bookId)
    }

    @Test
    fun `a blank author on either side still matches`() {
        val looseMirror = searchRows(
            books = listOf(book("Solaris", author = "")),
            library = listOf(entry("lib-2", "Solaris", "Stanisław Lem")),
        )
        assertEquals("lib-2", looseMirror.single().bookId)

        val looseShelf = searchRows(
            books = listOf(book("Solaris", author = "Stanisław Lem")),
            library = listOf(entry("lib-3", "Solaris", "")),
        )
        assertEquals("lib-3", looseShelf.single().bookId)
    }

    @Test
    fun `a finished download pins the entry it created`() {
        val rows = searchRows(
            books = listOf(book("Beloved", author = "Toni Morrison")),
            library = listOf(entry("lib-4", "Beloved", "T. Morrison")),
            downloads = listOf(
                DownloadTask(
                    id = "task-1",
                    title = "Beloved",
                    format = "EPUB",
                    phase = DownloadPhase.Done,
                    bookId = "lib-4",
                ),
            ),
        )
        assertEquals("lib-4", rows.single().bookId)
    }

    @Test
    fun `a book that is still downloading is not on the shelf`() {
        val rows = searchRows(
            books = listOf(book("Beloved", author = "Toni Morrison")),
            library = listOf(entry("lib-5", "Beloved", "T. Morrison")),
            downloads = listOf(
                DownloadTask(
                    id = "task-2",
                    title = "Beloved",
                    format = "EPUB",
                    phase = DownloadPhase.Downloading,
                    bookId = "lib-5",
                ),
            ),
        )
        assertNull(rows.single().bookId)
    }

    @Test
    fun `english is the default language and any language clears the filter`() {
        assertEquals("english", DEFAULT_SEARCH_LANGUAGE)
        assertEquals("english", SearchUiState().language)
        assertEquals("", SearchUiState().ext)
        assertEquals("English", SEARCH_LANGUAGES.first { it.value == DEFAULT_SEARCH_LANGUAGE }.label)
        assertTrue(SEARCH_LANGUAGES.any { it.value == "" })
        assertEquals(17, SEARCH_LANGUAGES.size)
        assertEquals(
            listOf("", "epub", "pdf", "mobi", "azw3", "txt", "fb2"),
            SEARCH_EXTENSIONS.map { it.value },
        )
    }

    @Test
    fun `the filters become the mirror's query fields`() {
        val default = searchOptions(ext = "", language = DEFAULT_SEARCH_LANGUAGE)
        assertEquals(listOf("english"), default.languages)
        assertTrue(default.extensions.isEmpty())
        assertEquals(20, default.count)

        val filtered = searchOptions(ext = "PDF", language = "french", page = 2)
        assertEquals(listOf("pdf"), filtered.extensions)
        assertEquals(listOf("french"), filtered.languages)
        assertEquals(2, filtered.page)

        // "Any language" means no language field at all, not an empty one.
        assertTrue(searchOptions(ext = "", language = "").languages.isEmpty())
    }

    @Test
    fun `the recommended shelf is the desktop's twelve picks`() {
        assertEquals(12, RECOMMENDED_BOOKS.size)
        assertEquals("The Great Gatsby", RECOMMENDED_BOOKS.first().title)
        assertEquals("The Picture of Dorian Gray", RECOMMENDED_BOOKS.last().title)
        assertEquals(12, RECOMMENDED_BOOKS.map { it.title }.distinct().size)
        assertTrue(RECOMMENDED_BOOKS.all { it.author.isNotBlank() })
    }
}
