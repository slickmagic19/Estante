package dev.estante.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import dev.estante.core.config.ReaderTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfViewerTest {

    @get:Rule
    val compose = createComposeRule()

    /** A 40x60 page, drawn straight into a bitmap: no image decoding involved. */
    private fun pageBitmap(): ImageBitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(40, 60, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        return bitmap.asImageBitmap()
    }

    private fun show() {
        val page = pageBitmap()
        compose.setContent {
            EstanteTheme(dev.estante.core.config.AppTheme.Light) {
                // A fixed viewport, so the controls and labels are always on screen.
                Box(Modifier.size(360.dp, 640.dp)) {
                    PdfPageViewer(
                        bitmap = page,
                        pageIndex = 3,
                        colors = ReaderColors.forTheme(ReaderTheme.Sepia),
                    )
                }
            }
        }
    }

    @Test
    fun `a pdf page starts fitted and offers zoom controls`() {
        show()
        compose.onNodeWithTag("pdf-zoom-controls").assertIsDisplayed()
        compose.onNodeWithText("100%").assertIsDisplayed()
    }

    @Test
    fun `zooming in enlarges the page and can be undone`() {
        show()

        compose.onNodeWithTag("pdf-zoom-in").performClick()
        compose.onNodeWithText("150%").assertIsDisplayed()
        compose.onNodeWithTag("pdf-zoom-label").assertIsDisplayed()

        compose.onNodeWithTag("pdf-zoom-out").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
    }

    @Test
    fun `the percentage resets the page`() {
        show()
        repeat(3) { compose.onNodeWithTag("pdf-zoom-in").performClick() }
        compose.onNodeWithText("338%").assertIsDisplayed()

        compose.onNodeWithText("338%").performClick()
        compose.onNodeWithText("100%").assertIsDisplayed()
    }

    @Test
    fun `the zoom stops at the maximum and never collapses`() {
        // Six steps of 1.5x from 1x reach 11.4x, which the viewer caps at 8x.
        assertEquals(8f, nextZoom(7.59f, PDF_ZOOM_STEP))
        assertEquals(PDF_MIN_ZOOM, nextZoom(1f, 0.5f))
        assertEquals(1.5f, nextZoom(1f, PDF_ZOOM_STEP))
    }
}
