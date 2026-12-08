package dev.estante.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.estante.core.config.AppTheme
import dev.estante.core.config.Config as EstanteConfig
import dev.estante.core.config.ReaderSettings
import dev.estante.core.config.ReaderTheme
import dev.estante.core.library.SortMode
import dev.estante.core.zlib.SearchBook
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.test.assertTrue

/**
 * Renders each screen and writes a PNG, so the UI can be looked at rather than
 * only asserted on.
 *
 * Robolectric cannot drive Compose's own screenshot capture (it waits for a
 * real redraw), so the view hierarchy is drawn straight onto a bitmap instead.
 * Each capture also checks that something was actually drawn.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outputDir = File("build/screenshots").apply { mkdirs() }
    private var config by mutableStateOf(EstanteConfig())
    private var settings by mutableStateOf(ReaderSettings())

    private fun capture(name: String): Bitmap {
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
        val colors = mutableSetOf<Int>()
        for (x in 0 until image.width step 37) {
            for (y in 0 until image.height step 37) colors += image.getPixel(x, y)
        }
        assertTrue(colors.size > 4, "$name looks blank (${colors.size} distinct colours)")
        return image
    }

    private fun library(theme: AppTheme, sort: SortMode) {
        compose.setContent {
            EstanteTheme(theme) {
                LibraryScreen(
                    library = SampleData.library(),
                    sortMode = sort,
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

    private fun reader(theme: ReaderTheme) {
        settings = settings.copy(theme = theme)
        compose.setContent {
            EstanteTheme(if (theme == ReaderTheme.Dark) AppTheme.Dark else AppTheme.Light) {
                ReaderScreen(
                    page = SampleData.readerPage(),
                    settings = settings,
                    onSettingsChange = { settings = it },
                    onChapterChange = {},
                    onClose = {},
                )
            }
        }
    }

    @Test
    fun `library in dark`() {
        library(AppTheme.Dark, SortMode.Recent)
        capture("library-dark")
    }

    @Test
    fun `library in light`() {
        library(AppTheme.Light, SortMode.Title)
        capture("library-light")
    }

    @Test
    fun `reader in sepia`() {
        reader(ReaderTheme.Sepia)
        capture("reader-sepia")
    }

    @Test
    fun `reader in dark`() {
        reader(ReaderTheme.Dark)
        capture("reader-dark")
    }

    @Test
    fun `reader pdf in sepia`() {
        // A page image stands in for what PdfRenderer hands the reader.
        val page = Bitmap.createBitmap(620, 840, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint().apply {
            color = 0xFF212121.toInt()
            textSize = 17f
        }
        for (line in 0 until 28) {
            canvas.drawText("Gutenberg sample line ${line + 1} of the page", 48f, 90f + line * 26f, paint)
        }
        val bytes = ByteArrayOutputStream().also { page.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        settings = settings.copy(theme = ReaderTheme.Sepia)
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                ReaderScreen(
                    page = SampleData.page(paragraphs = emptyList(), pageImage = bytes),
                    settings = settings,
                    onSettingsChange = { settings = it },
                    onChapterChange = {},
                    onClose = {},
                )
            }
        }
        capture("reader-pdf-sepia")
    }

    @Test
    fun `settings in dark`() {
        compose.setContent {
            EstanteTheme(AppTheme.Dark) {
                SettingsScreen(
                    config = config,
                    storageSummary = "4 books · 1.2 MB in /data/user/0/dev.estante.app/files/books",
                    onConfigChange = { config = it },
                    onImportFolder = {},
                    onSignOut = {},
                )
            }
        }
        capture("settings-dark")
    }

    @Test
    fun `search in light`() {
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                SearchScreen(
                    state = SearchUiState(
                        signedIn = true,
                        email = "reader@example.com",
                        searched = true,
                        results = listOf(
                            SearchBook("1", "abc", "Piranesi", "Susanna Clarke", "2020", "english", "", "epub", "2 MB", ""),
                            SearchBook("2", "def", "The Left Hand of Darkness", "Ursula K. Le Guin", "1969", "english", "", "epub", "4 MB", ""),
                            SearchBook("3", "ghi", "Solaris", "Stanisław Lem", "1961", "english", "", "pdf", "9 MB", ""),
                        ),
                    ),
                    onLogin = { _, _, _ -> },
                    onSearch = {},
                    onDownload = {},
                )
            }
        }
        capture("search-light")
    }

    @Test
    fun `search skeletons`() {
        compose.setContent {
            EstanteTheme(AppTheme.Light) {
                SearchScreen(
                    state = SearchUiState(
                        signedIn = true,
                        email = "reader@example.com",
                        searched = true,
                        busy = true,
                        query = "piranesi",
                    ),
                    onLogin = { _, _, _ -> },
                    onSearch = {},
                    onDownload = {},
                )
            }
        }
        capture("search-skeletons")
    }
}
