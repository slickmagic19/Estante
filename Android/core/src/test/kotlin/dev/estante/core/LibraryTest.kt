package dev.estante.core

import dev.estante.core.book.BookEntry
import dev.estante.core.library.JsonLibraryStore
import dev.estante.core.library.Library
import dev.estante.core.library.LibraryFilter
import dev.estante.core.library.SortMode
import dev.estante.core.library.continueReading
import dev.estante.core.library.filteredBooks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryTest {

    private fun book(
        title: String,
        author: String = "Someone",
        path: String = "/books/$title.epub",
        progress: Float = 0f,
        favorite: Boolean = false,
        lastRead: Long? = null,
        added: Long = 1000L,
    ) = BookEntry(
        title = title,
        author = author,
        format = "EPUB",
        filePath = path,
        progress = progress,
        favorite = favorite,
        lastReadAt = lastRead,
        addedAt = added,
    )

    @Test
    fun `adding a book twice replaces the entry for the same file`() {
        val first = book("A", path = "/tmp/a.epub")
        val library = Library().add(first).add(first.copy(title = "B"))
        assertEquals(1, library.books.size)
        assertEquals("B", library.books[0].title)
    }

    @Test
    fun `remove returns the entry so it can be restored`() {
        val entry = book("A")
        val library = Library().add(entry)
        val (afterRemoval, removed) = library.remove(entry.id)
        assertNotNull(removed)
        assertNull(afterRemoval.get(entry.id))

        val restored = afterRemoval.add(removed!!)
        assertEquals(1, restored.books.size)
        assertNull(afterRemoval.remove("missing").second)
    }

    @Test
    fun `search matches title and author case-insensitively`() {
        val library = Library().add(
            book("The Left Hand of Darkness", author = "Ursula K. Le Guin"),
        ).add(book("Piranesi", author = "Susanna Clarke"))
        val byTitle = filteredBooks(library.books, "piranesi", LibraryFilter.All, SortMode.Title)
        assertEquals(listOf("Piranesi"), byTitle.map { it.title })

        val byAuthor = filteredBooks(library.books, "le guin", LibraryFilter.All, SortMode.Title)
        assertEquals(listOf("The Left Hand of Darkness"), byAuthor.map { it.title })

        assertEquals(2, filteredBooks(library.books, "   ", LibraryFilter.All, SortMode.Title).size)
    }

    @Test
    fun `sorting by title author and recency`() {
        val library = Library()
            .add(book("Zebra", author = "Alice"))
            .add(book("Apple", author = "Carol"))
            .add(book("Mango", author = "Bob"))

        val titles = filteredBooks(library.books, "", LibraryFilter.All, SortMode.Title).map { it.title }
        assertEquals(listOf("Apple", "Mango", "Zebra"), titles)

        val authors = filteredBooks(library.books, "", LibraryFilter.All, SortMode.Author).map { it.author }
        assertEquals(listOf("Alice", "Bob", "Carol"), authors)

        val read = library.books.first { it.title == "Mango" }
        val reopened = library.copy(
            books = library.books.map { if (it.id == read.id) it.copy(lastReadAt = 5000L) else it },
        )
        assertEquals("Mango", filteredBooks(reopened.books, "", LibraryFilter.All, SortMode.Recent).first().title)
    }

    @Test
    fun `shelves separate reading, finished and favorites`() {
        val library = Library()
            .add(book("Reading", progress = 0.4f))
            .add(book("Finished", progress = 1f))
            .add(book("Unread"))
            .add(book("Favorite", favorite = true))

        assertEquals(listOf("Reading"), filteredBooks(library.books, "", LibraryFilter.Reading, SortMode.Title).map { it.title })
        assertEquals(listOf("Finished"), filteredBooks(library.books, "", LibraryFilter.Finished, SortMode.Title).map { it.title })
        assertEquals(listOf("Favorite"), filteredBooks(library.books, "", LibraryFilter.Favorites, SortMode.Title).map { it.title })
        assertEquals(4, filteredBooks(library.books, "", LibraryFilter.All, SortMode.Title).size)
    }

    @Test
    fun `continue reading skips unopened and finished books`() {
        val library = Library()
            .add(book("Unread", progress = 0f, lastRead = 9000L))
            .add(book("Finished", progress = 1f, lastRead = 9000L))
            .add(book("Idle", progress = 0.25f, lastRead = 3000L))
            .add(book("Active", progress = 0.5f, lastRead = 8000L))

        assertEquals("Active", continueReading(library.books)?.title)
        assertNull(continueReading(Library().books))
    }

    @Test
    fun `recording progress stores the resume chapter`() {
        val entry = book("Book")
        val library = Library().add(entry)

        val updated = library.recordProgress(entry.id, 2, 5, now = 42L)
        val saved = requireNotNull(updated.get(entry.id))
        assertEquals(2, saved.currentPage)
        assertEquals(5, saved.pageCount)
        assertEquals(0.6f, saved.progress)
        assertEquals(42L, saved.lastReadAt)

        val clamped = updated.recordProgress(entry.id, 99, 5)
        assertEquals(4, clamped.get(entry.id)!!.currentPage)
        assertEquals(1f, clamped.get(entry.id)!!.progress)

        val empty = library.recordProgress(entry.id, 3, 0)
        assertEquals(0f, empty.get(entry.id)!!.progress)

        assertEquals(library, library.recordProgress("missing", 1, 2))
    }

    @Test
    fun `recording progress keeps the spot inside the chapter`() {
        val entry = book("Book")
        val updated = Library().add(entry).recordProgress(entry.id, 2, 5, offset = 0.75f)
        val saved = requireNotNull(updated.get(entry.id))
        assertEquals(2, saved.currentPage)
        assertEquals(0.75f, saved.chapterOffset)

        // Out-of-range offsets are clamped into the chapter.
        val clamped = updated.recordProgress(entry.id, 1, 5, offset = 4f)
        assertEquals(1f, clamped.get(entry.id)!!.chapterOffset)
        val negative = updated.recordProgress(entry.id, 1, 5, offset = -2f)
        assertEquals(0f, negative.get(entry.id)!!.chapterOffset)

        // A book with no chapters forgets the position.
        val empty = updated.recordProgress(entry.id, 0, 0, offset = 0.5f)
        assertEquals(0f, empty.get(entry.id)!!.chapterOffset)
    }

    @Test
    fun `a saved library without an offset still loads`() {
        val json = """
            {"books":[{"id":"b1","title":"Old","format":"EPUB","filePath":"/b.epub",
            "progress":0.5,"pageCount":10,"currentPage":4}]}
        """.trimIndent()
        val library = dev.estante.core.EstanteJson.instance.decodeFromString<Library>(json)
        val saved = requireNotNull(library.get("b1"))
        assertEquals(4, saved.currentPage)
        assertEquals(0f, saved.chapterOffset)
    }

    @Test
    fun `favorites toggle both ways`() {
        val entry = book("Book")
        val (favorited, on) = Library().add(entry).toggleFavorite(entry.id)
        assertTrue(on)
        assertTrue(favorited.get(entry.id)!!.favorite)

        val (unfavorited, off) = favorited.toggleFavorite(entry.id)
        assertEquals(false, off)
        assertEquals(false, unfavorited.get(entry.id)!!.favorite)

        assertEquals(false, Library().toggleFavorite("missing").second)
    }

    @Test
    fun `missing files are pruned but empty paths are kept`() {
        val library = Library()
            .add(book("Here", path = "kept.epub"))
            .add(book("Gone", path = "gone.epub"))
            .add(book("Link", path = ""))

        val pruned = library.pruneMissing { it == "kept.epub" }
        assertEquals(listOf("Here", "Link"), pruned.books.map { it.title })
    }

    @Test
    fun `the summary line describes the shelf`() {
        val library = Library()
            .add(book("One", progress = 0.5f))
            .add(book("Two", progress = 1f))
            .add(book("Three"))
        assertEquals("3 books · 1 in progress · 1 finished", library.summary())
        assertEquals("1 book", Library().add(book("Solo")).summary())
    }

    @Test
    fun `the library survives a save and load cycle`() {
        val dir = Fixtures.tempDir()
        val file = java.io.File(dir, "library.json")
        val store = JsonLibraryStore(file)

        val entry = book("Persisted", author = "Writer").copy(progress = 0.42f, favorite = true)
        store.save(Library().add(entry))

        val loaded = store.load()
        assertEquals(1, loaded.books.size)
        assertEquals("Persisted", loaded.books[0].title)
        assertEquals(0.42f, loaded.books[0].progress)
        assertTrue(loaded.books[0].favorite)
    }

    @Test
    fun `a corrupt library file reads as empty instead of failing`() {
        val dir = Fixtures.tempDir()
        val file = java.io.File(dir, "library.json")
        file.writeText("{ not json")
        assertEquals(0, JsonLibraryStore(file).load().books.size)
        assertEquals(0, JsonLibraryStore(java.io.File(dir, "absent.json")).load().books.size)
    }

    @Test
    fun `covers can be replaced later`() {
        val entry = book("Book")
        val library = Library().add(entry).withCover(entry.id, "/covers/1.png")
        assertEquals("/covers/1.png", library.get(entry.id)!!.coverPath)
    }
}
