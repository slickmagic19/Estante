package dev.estante.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import dev.estante.app.ui.EstanteRoot
import dev.estante.app.ui.EstanteTheme
import dev.estante.core.config.AppTheme
import dev.estante.core.config.ReaderTheme
import dev.estante.core.format.BookFormat

class MainActivity : ComponentActivity() {

    private val viewModel: EstanteViewModel by viewModels()

    private val pickBooks = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importUris(uris)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.importTree(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            val config = viewModel.config
            EstanteTheme(config.theme) {
                val view = LocalView.current
                LaunchedEffect(viewModel.isReading, config.keepScreenOn) {
                    // Reading a page is the one time the screen should not sleep.
                    view.keepScreenOn = viewModel.isReading && config.keepScreenOn
                }
                // The app is edge to edge, so the system bar icons have to flip
                // with the theme the user is actually looking at.
                val darkBars = if (viewModel.isReading) {
                    viewModel.config.reader.theme == ReaderTheme.Dark
                } else {
                    config.theme == AppTheme.Dark
                }
                LaunchedEffect(darkBars) {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !darkBars
                        isAppearanceLightNavigationBars = !darkBars
                    }
                }
                EstanteRoot(
                    viewModel = viewModel,
                    onAddBooks = { pickBooks.launch(bookMimeTypes()) },
                    onImportFolder = { pickFolder.launch(null) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { viewModel.importUris(listOf(it)) }
        }
    }

    private fun bookMimeTypes(): Array<String> = arrayOf(
        "application/epub+zip",
        "application/pdf",
        "text/plain",
        "application/x-mobipocket-ebook",
        "application/octet-stream",
        "*/*",
    )

    @Suppress("unused")
    private fun supportedExtensions(): List<String> = BookFormat.importableExtensions
}
