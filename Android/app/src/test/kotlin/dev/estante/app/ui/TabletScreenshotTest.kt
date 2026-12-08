package dev.estante.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.estante.app.Screen
import dev.estante.core.config.AppTheme
import dev.estante.core.library.SortMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.test.assertTrue

/** The same screens on a tablet window, so the wide layout can be looked at. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabletScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outputDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val image = Bitmap.createBitmap(
            view.width.coerceAtLeast(1),
            view.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        compose.runOnUiThread { view.draw(Canvas(image)) }
        FileOutputStream(File(outputDir, "$name.png")).use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val colours = mutableSetOf<Int>()
        for (x in 0 until image.width step 43) {
            for (y in 0 until image.height step 43) colours += image.getPixel(x, y)
        }
        assertTrue(colours.size > 4, "$name looks blank (${colours.size} distinct colours)")
    }

    @Test
    fun `the shelf on a tablet`() {
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                NavigationChrome(wide = true, current = Screen.Library, downloads = 0, onSelect = {}) {
                    LibraryScreen(
                        library = dev.estante.app.ui.SampleData.library(),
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
        }
        capture("tablet-library")
    }

    @Test
    fun `a tablet window gets the rail`() {
        assertTrue(isWideLayout(1280))
    }
}
