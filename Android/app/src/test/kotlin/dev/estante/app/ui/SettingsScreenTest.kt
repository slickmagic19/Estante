package dev.estante.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.estante.core.config.AppTheme
import dev.estante.core.config.Config as EstanteConfig
import dev.estante.core.library.SortMode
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
class SettingsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var config by mutableStateOf(EstanteConfig())
    private var signedOut = false
    private var importedFolder = false

    private fun show(start: EstanteConfig = EstanteConfig()) {
        config = start
        signedOut = false
        importedFolder = false
        compose.setContent {
            EstanteTheme(start.theme) {
                SettingsScreen(
                    config = config,
                    storageSummary = "4 books · 1.2 MB in /data/files/books",
                    onConfigChange = { config = it },
                    onImportFolder = { importedFolder = true },
                    onSignOut = { signedOut = true },
                )
            }
        }
    }

    @Test
    fun `every settings group is on screen`() {
        show()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
        compose.onNodeWithText("Reading").assertIsDisplayed()
        compose.onNodeWithText("Storage").assertIsDisplayed()
        compose.onNodeWithText("Z-Library account").assertExists()
        compose.onNodeWithText("4 books · 1.2 MB in /data/files/books").assertExists()
    }

    @Test
    fun `choosing the light theme updates the config`() {
        show()
        compose.onAllNodesWithText("Light")[0].performClick()
        assertEquals(AppTheme.Light, config.theme)
    }

    @Test
    fun `larger text updates the reading default`() {
        show()
        val start = config.reader.fontSize
        compose.onNodeWithText("A+").performClick()
        assertEquals(start + 1f, config.reader.fontSize)
        compose.onNodeWithText("A−").performClick()
        assertEquals(start, config.reader.fontSize)
    }

    @Test
    fun `the default sort can be changed`() {
        show()
        compose.onNodeWithText("Author").performClick()
        assertEquals(SortMode.Author, config.defaultSort)
    }

    @Test
    fun `keeping the screen awake can be turned off`() {
        show()
        assertTrue(config.keepScreenOn)
        compose.onNodeWithText("Keep the screen awake while reading").performClick()
        assertEquals(false, config.keepScreenOn)
    }

    @Test
    fun `importing a folder is offered`() {
        show()
        compose.onNodeWithText("Import a folder").performScrollTo().performClick()
        assertTrue(importedFolder)
    }

    @Test
    fun `a signed-in account can sign out`() {
        show(EstanteConfig(zlibEmail = "reader@example.com"))
        compose.onNodeWithText("Signed in as reader@example.com").assertExists()
        compose.onNodeWithText("Sign out").performScrollTo().performClick()
        assertTrue(signedOut)
    }

    @Test
    fun `justified text and the page theme are settable`() {
        show()
        compose.onNodeWithText("Justified text").performClick()
        assertEquals(true, config.reader.justify)
        compose.onNodeWithText("Sepia").performClick()
        assertEquals(dev.estante.core.config.ReaderTheme.Sepia, config.reader.theme)
    }
}
