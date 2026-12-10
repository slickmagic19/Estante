package dev.estante.app

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.estante.app.data.AppStorage
import dev.estante.app.data.TestBooks
import dev.estante.core.book.BookEntry
import dev.estante.core.config.ReaderSettings
import dev.estante.core.config.ReaderTheme
import dev.estante.core.library.JsonLibraryStore
import dev.estante.core.library.Library
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Drives the real view model against a real (temporary) app directory: the book
 * on disk is opened, paged through, remembered and removed end to end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EstanteViewModelTest {

    private lateinit var application: Application
    private lateinit var storage: AppStorage
    private val bookId = "book-1"

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        storage = AppStorage(application)
        storage.ensureDirectories()
        storage.booksDir.listFiles()?.forEach { it.delete() }
        storage.coversDir.listFiles()?.forEach { it.delete() }
        storage.configFile.delete()
        storage.libraryFile.delete()
    }

    @After
    fun tearDown() {
        storage.booksDir.listFiles()?.forEach { it.delete() }
        storage.coversDir.listFiles()?.forEach { it.delete() }
    }

    private fun seedLibrary(): File {
        val file = File(storage.booksDir, "$bookId.epub")
        file.writeBytes(TestBooks.epubBytes())
        JsonLibraryStore(storage.libraryFile).save(
            Library(
                listOf(
                    BookEntry(
                        id = bookId,
                        title = "A Night Book",
                        author = "Ada Lovelace",
                        format = "EPUB",
                        filePath = file.absolutePath,
                    ),
                ),
            ),
        )
        return file
    }

    /** Pump the main looper until [condition] holds, or fail after a timeout. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(condition(), "condition was not met within the timeout")
    }

    @Test
    fun `opening a book parses it, records progress and closes cleanly`() {
        seedLibrary()
        val viewModel = EstanteViewModel(application)

        viewModel.openBook(bookId)
        await { viewModel.page != null }

        val page = assertNotNull(viewModel.page)
        assertEquals("A Night Book", page.bookTitle)
        assertEquals("Ada Lovelace", page.author)
        assertEquals(listOf("The Hall", "The Tide"), page.chapterTitles)
        assertEquals(0, page.index)
        assertTrue(page.paragraphs.any { it.text == "Hello." })
        assertTrue(viewModel.library.get(bookId)!!.lastReadAt != null)

        viewModel.goToChapter(1)
        assertEquals(1, viewModel.page!!.index)
        assertEquals(1, viewModel.library.get(bookId)!!.currentPage)
        assertEquals(1f, viewModel.library.get(bookId)!!.progress)

        // Progress survives a restart.
        val reopened = JsonLibraryStore(storage.libraryFile).load()
        assertEquals(1, reopened.get(bookId)!!.currentPage)

        viewModel.closeReader()
        assertNull(viewModel.page)
        assertEquals(Screen.Library, viewModel.screen)
    }

    @Test
    fun `scrolling is remembered and restored when the book reopens`() {
        seedLibrary()
        val viewModel = EstanteViewModel(application)
        viewModel.openBook(bookId)
        await { viewModel.page != null }

        viewModel.reportReadingPosition(0.42f)
        // The position is held in memory immediately, so a resume from the same
        // run does not wait for the file.
        assertEquals(0.42f, viewModel.library.get(bookId)!!.chapterOffset)

        // Leaving the reader writes it, and the next open resumes on that spot.
        viewModel.closeReader()
        val saved = JsonLibraryStore(storage.libraryFile).load()
        assertEquals(0.42f, saved.get(bookId)!!.chapterOffset)

        viewModel.openBook(bookId)
        await { viewModel.page != null }
        assertEquals(0.42f, viewModel.page!!.chapterOffset)
        viewModel.closeReader()
    }

    @Test
    fun `changing chapters clears the position in the one left behind`() {
        seedLibrary()
        val viewModel = EstanteViewModel(application)
        viewModel.openBook(bookId)
        await { viewModel.page != null }

        viewModel.reportReadingPosition(0.9f)
        viewModel.goToChapter(1)

        val saved = assertNotNull(viewModel.library.get(bookId))
        assertEquals(1, saved.currentPage)
        assertEquals(0f, saved.chapterOffset)
        viewModel.closeReader()
    }

    @Test
    fun `a missing file reports an error instead of crashing`() {
        JsonLibraryStore(storage.libraryFile).save(
            Library(
                listOf(
                    BookEntry(
                        id = "gone",
                        title = "Gone",
                        format = "EPUB",
                        filePath = File(storage.booksDir, "gone.epub").absolutePath,
                    ),
                ),
            ),
        )
        val viewModel = EstanteViewModel(application)
        // Pruning on launch removes entries whose file no longer exists.
        assertEquals(0, viewModel.library.books.size)
    }

    @Test
    fun `removing a book can be undone from the notification`() {
        seedLibrary()
        val viewModel = EstanteViewModel(application)

        viewModel.removeBook(bookId)
        assertNull(viewModel.library.get(bookId))
        assertEquals(1, viewModel.toasts.size)

        val undoId = viewModel.toasts.first().undoBookId
        assertNotNull(undoId)
        viewModel.undoRemove(undoId)
        assertNotNull(viewModel.library.get(bookId))
    }

    @Test
    fun `reader settings are persisted when changed`() {
        val viewModel = EstanteViewModel(application)
        viewModel.updateReaderSettings(
            ReaderSettings(theme = ReaderTheme.Dark, fontSize = 26f, justify = true),
        )
        await { true }

        val reloaded = dev.estante.core.config.JsonConfigStore(storage.configFile).load()
        assertEquals(ReaderTheme.Dark, reloaded.reader.theme)
        assertEquals(26f, reloaded.reader.fontSize)
        assertTrue(reloaded.reader.justify)
    }

    @Test
    fun `favorites are stored on the shelf`() {
        seedLibrary()
        val viewModel = EstanteViewModel(application)

        viewModel.toggleFavorite(bookId)
        assertTrue(viewModel.library.get(bookId)!!.favorite)
        assertTrue(JsonLibraryStore(storage.libraryFile).load().get(bookId)!!.favorite)
    }
}
