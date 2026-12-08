package dev.estante.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.estante.app.Screen
import dev.estante.core.config.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The phone gets a bottom bar, a tablet gets a rail, and the content adapts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResponsiveTest {

    @get:Rule
    val compose = createComposeRule()

    private var selected: Screen? = null

    private fun show(wide: Boolean) {
        selected = null
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                NavigationChrome(
                    wide = wide,
                    current = Screen.Library,
                    downloads = 0,
                    onSelect = { selected = it },
                ) {
                    Box(Modifier.fillMaxSize().testTag("content")) {
                        Text("The shelf", modifier = Modifier.testTag("shelf-label"))
                    }
                }
            }
        }
    }

    @Test
    fun `a phone keeps the bottom bar and no rail`() {
        show(wide = false)
        compose.onNodeWithTag("bottom-nav").assertIsDisplayed()
        compose.onNodeWithText("Shelf row placeholder").assertDoesNotExist()
        compose.onNodeWithTag("shelf-label").assertIsDisplayed()
    }

    @Test
    fun `a tablet gets the side rail`() {
        show(wide = true)
        compose.onNodeWithTag("side-nav").assertIsDisplayed()
        compose.onNodeWithTag("content").assertIsDisplayed()
    }

    @Test
    fun `the rail switches screens`() {
        show(wide = true)
        compose.onNodeWithTag("side-nav").assertIsDisplayed()
        compose.onNodeWithText("Get books").performClick()
        assertEquals(Screen.Search, selected)
    }

    @Test
    fun `the breakpoint is a tablet width`() {
        assertFalse(isWideLayout(411))
        assertFalse(isWideLayout(599))
        assertTrue(isWideLayout(600))
        assertTrue(isWideLayout(1280))
    }
}
