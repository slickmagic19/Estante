package dev.estante.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.estante.core.config.AppTheme
import dev.estante.core.zlib.SearchBook
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var opened: String? = null
    private var retried: SearchBook? = null

    private fun show(tasks: List<DownloadTask>) {
        opened = null
        retried = null
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                DownloadsScreen(
                    tasks = tasks,
                    onOpenBook = { opened = it },
                    onRetry = { retried = it },
                )
            }
        }
    }

    @Test
    fun `an empty tracker explains what lands here`() {
        show(emptyList())
        compose.onNodeWithText("Nothing is downloading right now.").assertIsDisplayed()
        compose.onNodeWithText("Books you download from Get books appear here while they arrive.")
            .assertIsDisplayed()
    }

    @Test
    fun `each task shows its phase and a finished one can be opened`() {
        show(
            listOf(
                DownloadTask(
                    id = "1",
                    title = "Piranesi",
                    format = "EPUB",
                    phase = DownloadPhase.Done,
                    bookId = "book-1",
                ),
                DownloadTask(
                    id = "2",
                    title = "Dune",
                    format = "PDF",
                    phase = DownloadPhase.Downloading,
                    bytes = 50,
                    alreadyKnown = 100,
                ),
                DownloadTask(
                    id = "3",
                    title = "Solaris",
                    format = "EPUB",
                    phase = DownloadPhase.Failed,
                    error = "download failed (HTTP 403)",
                ),
            ),
        )
        compose.onAllNodesWithText("Piranesi")[0].assertIsDisplayed()
        compose.onNodeWithText("In your library").assertIsDisplayed()
        compose.onNodeWithText("Downloading").assertIsDisplayed()
        compose.onNodeWithText("download failed (HTTP 403)").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        assertEquals("book-1", opened)
    }

    @Test
    fun `a failed download offers the book again`() {
        val book = SearchBook(
            id = "9",
            hash = "abc",
            title = "Solaris",
            author = "Stanisław Lem",
            extension = "epub",
            downloadUrl = "https://example.test/eapi/book/9/abc/file",
        )
        show(
            listOf(
                DownloadTask(
                    id = "3",
                    title = "Solaris",
                    format = "EPUB",
                    phase = DownloadPhase.Failed,
                    error = "the mirror sent an error page instead of the book",
                    book = book,
                ),
            ),
        )
        compose.onNodeWithText("Try again").performClick()
        assertEquals(book, retried)
    }

    @Test
    fun `the summary counts what is happening`() {
        val tasks = listOf(
            DownloadTask(id = "1", title = "A", format = "EPUB", phase = DownloadPhase.Downloading),
            DownloadTask(id = "2", title = "B", format = "EPUB", phase = DownloadPhase.Done),
            DownloadTask(id = "3", title = "C", format = "EPUB", phase = DownloadPhase.Failed),
        )
        show(tasks)
        compose.onNodeWithText("1 downloading · 1 added · 1 failed").assertIsDisplayed()
        assertEquals(3, tasks.size)
        assertTrue(downloadSummary(tasks).contains("failed"))
    }
}
