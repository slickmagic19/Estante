package dev.estante.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import dev.estante.core.config.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/**
 * A loading book is a modal state: the spinner says what is happening and
 * nothing under it takes a tap, so the user cannot open a second book or move
 * tabs while the first is still being parsed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingOverlayTest {

    @get:Rule
    val compose = createComposeRule()

    private var taps = 0

    private fun show(visible: Boolean) {
        taps = 0
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                Box(Modifier.fillMaxSize()) {
                    Text(
                        "Shelf row",
                        modifier = Modifier
                            .size(width = 240.dp, height = 120.dp)
                            .clickable { taps++ }
                            .testTag("behind"),
                    )
                    LoadingOverlay(visible = visible, message = "Opening your book…")
                }
            }
        }
    }

    @Test
    fun `the spinner names what is loading`() {
        show(visible = true)
        compose.onNodeWithTag("loading-overlay").assertIsDisplayed()
        compose.onNodeWithTag("loading-spinner").assertIsDisplayed()
        compose.onNodeWithText("Opening your book…").assertIsDisplayed()
    }

    @Test
    fun `nothing behind the overlay takes a tap`() {
        show(visible = true)
        compose.onNodeWithTag("behind").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(0, taps, "a tap landed on the screen behind the spinner")
    }

    @Test
    fun `the screen is live again once loading ends`() {
        show(visible = false)
        compose.onNodeWithTag("behind").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, taps)
    }
}
