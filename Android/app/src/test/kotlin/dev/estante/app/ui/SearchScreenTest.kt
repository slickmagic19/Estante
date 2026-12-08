package dev.estante.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var searched: String? = null
    private var downloaded: SearchBook? = null
    private var extension: String? = null
    private var language: String? = null
    private var opened: String? = null
    private var cleared = false

    private var coverLoads = 0
    private var pageMoves = mutableListOf<String>()

    private fun show(
        state: SearchUiState,
        rows: List<SearchGroup> = emptyList(),
        cover: ByteArray? = null,
    ) {
        searched = null
        downloaded = null
        extension = null
        language = null
        opened = null
        cleared = false
        coverLoads = 0
        pageMoves = mutableListOf()
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                SearchScreen(
                    state = state,
                    rows = rows,
                    onLogin = { _, _, _ -> },
                    onSearch = { searched = it },
                    onDownload = { downloaded = it },
                    onExtensionChange = { extension = it },
                    onLanguageChange = { language = it },
                    onOpenBook = { opened = it },
                    onClearSearch = { cleared = true },
                    loadCover = { cover },
                    loadRecommendationCover = { coverLoads++; cover },
                    onPreviousPage = { pageMoves += "previous" },
                    onNextPage = { pageMoves += "next" },
                )
            }
        }
    }

    private fun signedIn() = SearchUiState(signedIn = true, email = "reader@example.com")

    private val results = listOf(
        SearchBook(
            id = "1",
            hash = "abc",
            title = "Piranesi",
            author = "Susanna Clarke",
            year = "2020",
            extension = "epub",
            size = "2 MB",
            downloadUrl = "https://example.test/eapi/book/1/abc/file",
        ),
        SearchBook(
            id = "2",
            hash = "def",
            title = "Dune",
            author = "Frank Herbert",
            year = "1965",
            extension = "pdf",
            size = "8 MB",
            downloadUrl = "https://example.test/eapi/book/2/def/file",
        ),
    )

    @Test
    fun `signed out asks for a Z-Library account`() {
        show(SearchUiState(signedIn = false))
        compose.onNodeWithText("Sign in to Z-Library").assertIsDisplayed()
        compose.onNodeWithText("Email").assertIsDisplayed()
        compose.onNodeWithText("Password").assertIsDisplayed()
        compose.onNodeWithText("Sign in").assertIsDisplayed()
    }

    @Test
    fun `signed in shows the search field`() {
        show(signedIn())
        compose.onNodeWithText("Signed in as reader@example.com").assertIsDisplayed()
        compose.onAllNodesWithText("Search")[0]
    }

    @Test
    fun `a search is sent when the search button is pressed`() {
        show(signedIn())
        compose.onNodeWithText("Title, author or ISBN…").performClick()
        compose.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("piranesi")
        compose.onNodeWithText("Search").performClick()
        assertEquals("piranesi", searched)
    }

    @Test
    fun `results list their format and can be downloaded`() {
        show(signedIn().copy(results = results, searched = true))
        compose.onNodeWithText("2 results").assertIsDisplayed()
        compose.onNodeWithText("Piranesi").assertIsDisplayed()
        compose.onNodeWithText("EPUB · 2 MB · 2020").assertIsDisplayed()
        compose.onAllNodesWithText("Download")[0].performClick()
        assertEquals("Piranesi", downloaded?.title)
    }

    @Test
    fun `an empty result set says so`() {
        show(signedIn().copy(results = emptyList(), searched = true))
        compose.onNodeWithText("No results for that search. Try another title, or clear the filters.")
            .assertIsDisplayed()
    }

    @Test
    fun `status text is shown`() {
        show(signedIn().copy(status = "login failed: invalid credentials"))
        compose.onNodeWithText("login failed: invalid credentials").assertIsDisplayed()
    }

    @Test
    fun `the language filter defaults to English and can be changed`() {
        show(signedIn())
        compose.onNodeWithTag("language-filter").assertIsDisplayed()
        compose.onNodeWithText("English").assertIsDisplayed()

        compose.onNodeWithTag("language-filter").performClick()
        compose.onNodeWithTag("language-option-french").performClick()
        assertEquals("french", language)
    }

    @Test
    fun `any language can be chosen`() {
        show(signedIn().copy(language = "french"))
        compose.onNodeWithTag("language-filter").performClick()
        compose.onNodeWithTag("language-option-any").performClick()
        assertEquals("", language)
    }

    @Test
    fun `the file type filter sends the chosen format`() {
        show(signedIn())
        compose.onNodeWithText("PDF").performClick()
        assertEquals("pdf", extension)
    }

    @Test
    fun `recommendations are offered before the first search`() {
        show(signedIn())
        compose.onNodeWithText("Recommended").assertIsDisplayed()
        compose.onNodeWithText("The Great Gatsby").assertIsDisplayed()
        compose.onNodeWithTag("rec-Dune").performClick()
        assertEquals("Dune", searched)
    }

    @Test
    fun `clear filters resets an empty result set`() {
        show(signedIn().copy(results = emptyList(), searched = true, ext = "pdf"))
        compose.onNodeWithText("Clear filters").performClick()
        assertEquals(true, cleared)
    }

    @Test
    fun `several formats of one book become one row with a format picker`() {
        val rows = searchRows(
            listOf(
                results[0].copy(id = "e", extension = "epub", size = "2 MB"),
                results[0].copy(id = "p", extension = "pdf", size = "9 MB"),
            ),
        )
        show(signedIn().copy(results = results, searched = true), rows)
        compose.onNodeWithText("1 result").assertIsDisplayed()
        compose.onNodeWithText("EPUB · 2 MB · 2020").assertIsDisplayed()

        compose.onNodeWithTag("format-${rows[0].key}-pdf").performClick()
        compose.onNodeWithText("PDF · 9 MB · 2020").assertIsDisplayed()

        compose.onAllNodesWithText("Download")[0].performClick()
        assertEquals("p", downloaded?.id)
    }

    @Test
    fun `a book already on the shelf offers Open instead of Download`() {
        val rows = searchRows(
            books = results,
            library = listOf(SampleData.book("shelf-1", "Piranesi", author = "Susanna Clarke")),
        )
        show(signedIn().copy(results = results, searched = true), rows)
        compose.onNodeWithText("In your library").assertIsDisplayed()
        compose.onNodeWithText("Open").performClick()
        assertEquals("shelf-1", opened)
        assertNull(downloaded)
    }

    @Test
    fun `a row that is downloading shows progress instead of a button`() {
        val rows = searchRows(results)
        val task = DownloadTask(
            id = "task-1",
            title = "Piranesi",
            format = "EPUB",
            phase = DownloadPhase.Downloading,
            bytes = 50,
            alreadyKnown = 100,
        )
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                SearchScreen(
                    state = signedIn().copy(results = results, searched = true),
                    rows = rows,
                    downloads = listOf(task),
                    onLogin = { _, _, _ -> },
                    onSearch = { searched = it },
                    onDownload = { downloaded = it },
                )
            }
        }
        compose.onNodeWithText("50%").assertIsDisplayed()
    }

    @Test
    fun `a recommendation without artwork keeps its monogram`() {
        show(signedIn())
        compose.onNodeWithText("TG").assertIsDisplayed()
    }

    @Test
    fun `a recommended book shows the artwork the mirror serves`() {
        show(signedIn(), cover = artwork())
        assertTrue(coverLoads > 0, "the cover loader was never asked")
        // The image is decoded off the main thread, so the monogram goes away late.
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("TG").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `a result row uses the cover URL it came with`() {
        val rows = groupResults(
            listOf(
                SearchBook(
                    title = "Dune",
                    author = "Frank Herbert",
                    extension = "epub",
                    cover = "https://mirror.test/img/dune.jpg",
                    downloadUrl = "https://mirror.test/file/1",
                ),
            ),
        )
        show(signedIn().copy(searched = true, results = rows.first().formats), rows = rows, cover = artwork())
        compose.onNodeWithText("FR", substring = true).assertDoesNotExist()
    }

    /** A 1x1 PNG, enough for the image decoder to accept. */
    private fun artwork(): ByteArray = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGMAAQAABQABDQottAAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT,
    )

    @Test
    fun `a running search shows skeleton rows instead of nothing`() {
        show(signedIn().copy(busy = true, searched = true))
        compose.onNodeWithTag("search-skeletons").assertIsDisplayed()
        compose.onNodeWithTag("search-results").assertDoesNotExist()
    }

    @Test
    fun `skeletons give way to the results`() {
        val rows = groupResults(
            listOf(
                SearchBook(
                    title = "Dune",
                    author = "Frank Herbert",
                    extension = "epub",
                    downloadUrl = "https://mirror.test/file/1",
                ),
            ),
        )
        show(signedIn().copy(searched = true, results = rows.first().formats), rows = rows)
        compose.onNodeWithTag("search-skeletons").assertDoesNotExist()
        compose.onNodeWithTag("search-results").assertIsDisplayed()
    }

    @Test
    fun `results carry a pager when the mirror has more pages`() {
        val rows = groupResults(
            listOf(
                SearchBook(
                    title = "Dune",
                    author = "Frank Herbert",
                    extension = "epub",
                    downloadUrl = "https://mirror.test/file/1",
                ),
            ),
        )
        show(
            signedIn().copy(searched = true, results = rows.first().formats, page = 1, totalPages = 25),
            rows = rows,
        )
        compose.onNodeWithTag("search-pager").assertIsDisplayed()
        compose.onNodeWithTag("page-label").assertIsDisplayed()
        compose.onNodeWithText("Page 1 of 25").assertIsDisplayed()
        // There is no page before the first one.
        compose.onNodeWithText("Previous page").assertDoesNotExist()
        compose.onNodeWithText("Next page").performClick()
        assertEquals(listOf("next"), pageMoves)
    }

    @Test
    fun `a middle page can go both ways`() {
        val rows = groupResults(
            listOf(
                SearchBook(
                    title = "Dune",
                    author = "Frank Herbert",
                    extension = "epub",
                    downloadUrl = "https://mirror.test/file/1",
                ),
            ),
        )
        show(
            signedIn().copy(searched = true, results = rows.first().formats, page = 3, totalPages = 25),
            rows = rows,
        )
        compose.onNodeWithText("Page 3 of 25").assertIsDisplayed()
        compose.onNodeWithText("Previous page").performClick()
        compose.onNodeWithText("Next page").performClick()
        assertEquals(listOf("previous", "next"), pageMoves)
    }

    @Test
    fun `a single page of results has no pager`() {
        val rows = groupResults(
            listOf(
                SearchBook(
                    title = "Dune",
                    author = "Frank Herbert",
                    extension = "epub",
                    downloadUrl = "https://mirror.test/file/1",
                ),
            ),
        )
        show(signedIn().copy(searched = true, results = rows.first().formats, page = 1, totalPages = 1), rows = rows)
        compose.onNodeWithTag("search-pager").assertDoesNotExist()
    }
}
