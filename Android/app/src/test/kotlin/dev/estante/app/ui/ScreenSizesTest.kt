package dev.estante.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import dev.estante.core.config.AppTheme
import dev.estante.core.config.Config
import dev.estante.core.config.ReaderSettings
import dev.estante.core.library.SortMode
import dev.estante.core.zlib.SearchBook
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The same screens on every screen shape Estante meets: a small phone, a normal
 * phone, a phone on its side, and a large tablet — each also at a doubled system
 * font size, which is where a layout built for one size falls apart.
 *
 * Nothing may spill outside the window, and every control has to grow with the
 * font rather than clip its label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenSizesTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var fontScale by mutableStateOf(1f)

    private fun walk(node: SemanticsNode, out: MutableList<SemanticsNode>) {
        out += node
        node.children.forEach { walk(it, out) }
    }

    private fun textOf(node: SemanticsNode): String {
        var text = ""
        node.config.forEach { entry ->
            if (entry.key.name == "Text") text += entry.value.toString()
        }
        return text
    }

    private fun mount(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = fontScale)) {
                EstanteTheme(AppTheme.Light) { content() }
            }
        }
    }

    private fun rootWidthDp(): Float {
        val root = compose.onRoot().fetchSemanticsNode()
        return root.boundsInWindow.width / root.layoutInfo.density.density
    }

    /** Fail when a node's own layout bounds reach past the right edge. */
    private fun assertNothingSpills(label: String) {
        compose.waitForIdle()
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        val width = root.boundsInWindow.width / density
        val nodes = mutableListOf<SemanticsNode>()
        walk(root, nodes)
        val spills = nodes.mapNotNull { node ->
            val left = node.positionInRoot.x / density
            val right = left + node.size.width / density
            if (node.size.width <= 0) return@mapNotNull null
            if (right > width + 0.5f || left < -0.5f) {
                "'${textOf(node).ifBlank { "node" }.take(30)}' $left..$right in ${width}dp"
            } else {
                null
            }
        }
        assertEquals(emptyList(), spills, "$label spilled past the window")
    }

    /** How tall each piece of text is drawn at the current font scale. */
    private fun textHeights(): Map<String, Float> {
        compose.waitForIdle()
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        val nodes = mutableListOf<SemanticsNode>()
        walk(root, nodes)
        return nodes.mapNotNull { node ->
            val text = textOf(node)
            if (text.isBlank() || node.size.height <= 0) null else text to node.size.height / density
        }.toMap()
    }

    /** Height of each piece of text, at the current font scale. */
    private fun heightsOf(label: String): Float {
        compose.waitForIdle()
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        val nodes = mutableListOf<SemanticsNode>()
        walk(root, nodes)
        val match = nodes.firstOrNull { textOf(it).contains(label) }
        assertTrue(match != null, "no text containing '$label'")
        return match!!.size.height / density
    }

    /**
     * A control that keeps its height when the system font doubles is clipping
     * its label: it needs to grow with the text inside it.
     */
    private fun assertLabelGrows(control: String) {
        fontScale = 1f
        val before = heightsOf(control)
        fontScale = 2f
        val after = heightsOf(control)
        assertTrue(
            after > before * 1.5f,
            "$control stayed ${"%.1f".format(after)}dp tall at a doubled font size (was ${"%.1f".format(before)}dp)",
        )
    }

    /**
     * A label that wraps character by character into a tall sliver means the
     * column it sits in was squeezed by a neighbour, not that the text is simply
     * long. Nothing on screen may be drawn that narrow.
     */
    private fun assertNothingSqueezed(label: String) {
        compose.waitForIdle()
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val density = root.layoutInfo.density.density
        val nodes = mutableListOf<SemanticsNode>()
        walk(root, nodes)
        val squeezed = nodes.mapNotNull { node ->
            val text = textOf(node)
            val width = node.size.width / density
            val height = node.size.height / density
            // Single characters ("4", "Aa") are legitimately narrow; a word
            // that has to wrap one letter per line is not.
            if (text.trim().length < 4 || width <= 0f) return@mapNotNull null
            if (height < width * 2f || width >= 64f) return@mapNotNull null
            "'${text.take(24)}' ${"%.0f".format(width)}x${"%.0f".format(height)}dp"
        }
        assertEquals(emptyList(), squeezed, "$label squeezed a label into a column")
    }

    private fun shelf() {
        mount {
            LibraryScreen(
                library = SampleData.library(),
                sortMode = SortMode.Recent,
                onSortChange = {},
                onOpenBook = {},
                onToggleFavorite = {},
                onRemoveBook = {},
                onImport = {},
                onGetBooks = {},
            )
        }
    }

    private fun reader() {
        mount {
            ReaderScreen(
                page = SampleData.readerPage(),
                settings = ReaderSettings(),
                onSettingsChange = {},
                onChapterChange = {},
                onClose = {},
            )
        }
    }

    private fun settings() {
        mount {
            SettingsScreen(
                config = Config(),
                storageSummary = "4 books · 1.2 MB",
                onConfigChange = {},
                onImportFolder = {},
                onSignOut = {},
            )
        }
    }

    private fun search() {
        mount {
            SearchScreen(
                state = SearchUiState(
                    query = "piranesi",
                    signedIn = true,
                    searched = true,
                    page = 1,
                    totalPages = 3,
                    results = listOf(
                        SearchBook(
                            id = "1",
                            title = "Piranesi and the Long Title of the House",
                            author = "Susanna Clarke",
                            year = "2020",
                            language = "English",
                            extension = "epub",
                            size = "1.2 MB",
                            downloadUrl = "https://example.com/1",
                        ),
                    ),
                ),
                onLogin = { _, _, _ -> },
                onSearch = {},
                onDownload = {},
            )
        }
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `the shelf fits a small phone`() {
        shelf()
        assertNothingSpills("shelf on 320dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w891dp-h411dp-xhdpi")
    fun `the shelf fits a phone on its side`() {
        shelf()
        assertNothingSpills("shelf landscape")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w2560dp-h1600dp-xhdpi")
    fun `the shelf fits a large tablet`() {
        shelf()
        assertNothingSpills("shelf on 2560dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `the reader fits a small phone`() {
        reader()
        assertNothingSpills("reader on 320dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `the shelf header buttons grow with the font size`() {
        shelf()
        assertEquals(320f, rootWidthDp(), "expected the small-phone window")
        assertLabelGrows("Get books")
        assertLabelGrows("Add books")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `the shelf filter chips grow with the font size`() {
        shelf()
        assertLabelGrows("Favorites")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
    fun `settings segmented pickers grow with the font size`() {
        settings()
        assertLabelGrows("Sepia")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
    fun `reader controls grow with the font size`() {
        reader()
        assertLabelGrows("Aa")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `a small phone with large text still keeps everything on screen`() {
        fontScale = 2f
        shelf()
        assertNothingSpills("shelf at 2x on 320dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `settings keeps everything on screen with large text`() {
        fontScale = 2f
        settings()
        assertNothingSpills("settings at 2x on 320dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `no label is squeezed into a sliver on a small phone with large text`() {
        fontScale = 2f
        shelf()
        assertNothingSqueezed("shelf at 2x on 320dp")
    }

    @Test
    @RoboConfig(sdk = [34], qualifiers = "w320dp-h480dp-mdpi")
    fun `search results are not squeezed on a small phone with large text`() {
        fontScale = 2f
        search()
        assertNothingSpills("search at 2x on 320dp")
        assertNothingSqueezed("search at 2x on 320dp")
    }
}
