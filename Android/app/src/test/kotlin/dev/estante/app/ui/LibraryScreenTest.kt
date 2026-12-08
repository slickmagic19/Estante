package dev.estante.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.estante.core.config.AppTheme
import dev.estante.core.library.Library
import dev.estante.core.library.SortMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var opened: String? = null
    private var favorited: String? = null
    private var removed: String? = null
    private var sort: SortMode = SortMode.Recent

    private fun show(library: Library = SampleData.library(), error: String? = null) {
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                LibraryScreen(
                    library = library,
                    sortMode = sort,
                    onSortChange = { sort = it },
                    onOpenBook = { opened = it },
                    onToggleFavorite = { favorited = it },
                    onRemoveBook = { removed = it },
                    onImport = {},
                    onGetBooks = {},
                    error = error,
                    onDismissError = {},
                )
            }
        }
    }

    @Test
    fun `the shelf shows every book and the continue-reading hero`() {
        show()
        compose.onNodeWithText("Your library").assertIsDisplayed()
        compose.onNodeWithText("Continue reading").assertIsDisplayed()
        compose.onAllNodesWithText("Piranesi")[0].assertIsDisplayed()
        compose.onNodeWithText("Dune").assertIsDisplayed()
        compose.onNodeWithText("Beloved").assertIsDisplayed()
        compose.onNodeWithText("Solaris").assertIsDisplayed()
        compose.onNodeWithText("4 books · 1 in progress · 1 finished").assertIsDisplayed()
    }

    @Test
    fun `picking the finished shelf hides unfinished books`() {
        show()
        compose.onNodeWithText("Finished").performClick()
        compose.onNodeWithText("Beloved").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Dune").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Solaris").fetchSemanticsNodes().size)
    }

    @Test
    fun `the favorites shelf keeps only favorites`() {
        show()
        compose.onNodeWithText("Favorites").performClick()
        compose.onNodeWithText("Dune").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Piranesi").fetchSemanticsNodes().size)
    }

    @Test
    fun `searching narrows the shelf by author`() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("morrison")
        compose.onNodeWithText("Beloved").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Dune").fetchSemanticsNodes().size)
    }

    @Test
    fun `tapping a card opens that book`() {
        show()
        compose.onAllNodesWithText("Solaris")[0].performClick()
        assertEquals("4", opened)
    }

    @Test
    fun `the favorite button reports the book without opening it`() {
        show()
        compose.onNodeWithTag("library-grid").performScrollToNode(hasTestTag("book-card-Piranesi"))
        compose.onNodeWithTag("favorite-1", useUnmergedTree = true).performClick()
        assertEquals("1", favorited)
        assertNull(opened)
    }

    @Test
    fun `removing asks for confirmation first`() {
        show()
        compose.onNodeWithTag("library-grid").performScrollToNode(hasTestTag("book-card-Piranesi"))
        compose.onNodeWithTag("remove-1", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Remove from library?").assertExists()
        assertNull(removed)
        compose.onNodeWithText("Remove").performClick()
        assertEquals("1", removed)
    }

    @Test
    fun `an empty library invites the reader to add books`() {
        show(Library())
        compose.onNodeWithText("Your shelf is empty").assertIsDisplayed()
        compose.onAllNodesWithText("Add books")[0].assertIsDisplayed()
    }

    @Test
    fun `an open error is shown in a banner`() {
        show(error = "Could not open this EPUB: bad archive")
        compose.onNodeWithText("Could not open this EPUB: bad archive").assertIsDisplayed()
    }

    @Test
    fun `sorting by author calls back with the new mode`() {
        show()
        compose.onNodeWithText("Author").performClick()
        assertEquals(SortMode.Author, sort)
    }
}
