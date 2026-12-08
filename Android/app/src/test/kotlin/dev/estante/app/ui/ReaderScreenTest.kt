package dev.estante.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.estante.core.config.AppTheme
import dev.estante.core.config.ReaderFont
import dev.estante.core.config.ReaderSettings
import dev.estante.core.config.ReaderTheme
import dev.estante.core.config.ReaderWidth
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
class ReaderScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(ReaderSettings())
    private var chapter = -1
    private var closed = false

    private fun show(page: ReaderPage = SampleData.page()) {
        settings = ReaderSettings()
        chapter = -1
        closed = false
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                ReaderScreen(
                    page = page,
                    settings = settings,
                    onSettingsChange = { settings = it },
                    onChapterChange = { chapter = it },
                    onClose = { closed = true },
                )
            }
        }
    }

    private fun openSettings() {
        compose.onNodeWithContentDescription("Reading settings").performClick()
    }

    @Test
    fun `the chapter is rendered with its title and prose`() {
        show()
        compose.onNodeWithText("Piranesi").assertIsDisplayed()
        compose.onNodeWithText("Chapter 2 of 3").assertIsDisplayed()
        compose.onNodeWithText("The letter arrived on a Tuesday.").assertIsDisplayed()
        compose.onNodeWithText("Never again.").assertIsDisplayed()
    }

    @Test
    fun `the next button moves to the following chapter`() {
        show()
        compose.onNodeWithContentDescription("Next chapter").performClick()
        assertEquals(2, chapter)
    }

    @Test
    fun `the previous button moves back a chapter`() {
        show()
        compose.onNodeWithContentDescription("Previous chapter").performClick()
        assertEquals(0, chapter)
    }

    @Test
    fun `the contents drawer lists every chapter and jumps to one`() {
        show()
        compose.onNodeWithContentDescription("Contents").performClick()
        compose.onNodeWithText("3 chapters").assertIsDisplayed()
        compose.onAllNodesWithText("Three")[0]
        compose.onNodeWithText("Three").performClick()
        assertEquals(2, chapter)
    }

    @Test
    fun `the back button closes the reader`() {
        show()
        compose.onNodeWithContentDescription("Back to library").performClick()
        assertTrue(closed)
    }

    @Test
    fun `the settings panel opens and larger text is requested`() {
        show()
        openSettings()
        compose.onNodeWithText("Reading settings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Increase text size").performClick()
        assertEquals(ReaderSettings().fontSize + ReaderSettings.FONT_STEP, settings.fontSize)
    }

    @Test
    fun `smaller text and the typeface can be changed`() {
        show()
        openSettings()
        compose.onNodeWithContentDescription("Decrease text size").performClick()
        assertEquals(ReaderSettings().fontSize - ReaderSettings.FONT_STEP, settings.fontSize)

        compose.onNodeWithText("Sans").performClick()
        assertEquals(ReaderFont.Sans, settings.font)
    }

    @Test
    fun `a page theme can be chosen from the settings`() {
        show()
        openSettings()
        compose.onNodeWithText("Dark").performClick()
        assertEquals(ReaderTheme.Dark, settings.theme)
    }

    @Test
    fun `justified text and the page width are settable`() {
        show()
        openSettings()
        compose.onNodeWithText("Justified").performClick()
        assertEquals(true, settings.justify)
        compose.onNodeWithText("Wide").performClick()
        assertEquals(ReaderWidth.Wide, settings.pageWidth)
    }

    @Test
    fun `an empty book explains that there is nothing to read`() {
        show(SampleData.page(index = 0, chapters = emptyList(), paragraphs = emptyList()))
        compose.onNodeWithText("This file doesn’t contain any readable text.").assertIsDisplayed()
    }

    @Test
    fun `a pdf page gets the zoomable viewer instead of the text column`() {
        val bitmap = android.graphics.Bitmap.createBitmap(40, 60, android.graphics.Bitmap.Config.ARGB_8888)
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        show(SampleData.page(paragraphs = emptyList(), pageImage = out.toByteArray()))

        compose.onNodeWithTag("pdf-page").assertIsDisplayed()
        compose.onNodeWithTag("pdf-zoom-controls").assertIsDisplayed()
        compose.onNodeWithText("100%").assertIsDisplayed()
        // The page footer stays: a PDF is still paged, and turning pages must not
        // depend on the tap zones the zoomable viewer swallows.
        compose.onNodeWithTag("chapter-slider").assertIsDisplayed()
    }

    @Test
    fun `a chapter whose page image cannot be decoded still shows the page label`() {
        show(SampleData.page(paragraphs = emptyList(), pageImage = byteArrayOf(1, 2, 3)))
        compose.onNodeWithText("Page 2 could not be drawn.").assertIsDisplayed()
    }
}
