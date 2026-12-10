package dev.estante.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.estante.app.EstanteViewModel
import dev.estante.app.Screen

/** What a system back press does: close the book, go to the shelf, or leave. */
enum class BackAction { CloseReader, GoToLibrary, LeaveApp }

/**
 * Back walks the app's own history instead of quitting from wherever the reader
 * happens to be: a book closes to the shelf, and any other tab returns to it.
 * Only the shelf lets the press through, so back there leaves the app.
 */
fun backAction(reading: Boolean, screen: Screen): BackAction = when {
    reading -> BackAction.CloseReader
    screen != Screen.Library -> BackAction.GoToLibrary
    else -> BackAction.LeaveApp
}

/** From this width up there is room for a side rail instead of a bottom bar. */
const val WIDE_LAYOUT_MIN_DP: Int = 600

fun isWideLayout(widthDp: Int): Boolean = widthDp >= WIDE_LAYOUT_MIN_DP

/**
 * The app's own navigation around a screen: a rail down the side when the window
 * is tablet-shaped, a bar along the bottom when it is not.
 */
@Composable
fun NavigationChrome(
    wide: Boolean,
    current: Screen,
    downloads: Int,
    onSelect: (Screen) -> Unit,
    content: @Composable () -> Unit,
) {
    if (wide) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            SideNav(current = current, downloads = downloads, onSelect = onSelect)
            Box(Modifier.weight(1f)) { content() }
        }
    } else {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Box(Modifier.weight(1f)) { content() }
            BottomNav(current = current, downloads = downloads, onSelect = onSelect)
        }
    }
}

/** The whole app: shelf tabs when browsing, full-screen when reading. */
@Composable
fun EstanteRoot(
    viewModel: EstanteViewModel,
    onAddBooks: () -> Unit,
    onImportFolder: () -> Unit,
) {
    val colors = LocalEstanteColors.current
    val page = viewModel.page

    val back = backAction(reading = page != null, screen = viewModel.screen)
    // While a book is opening the app is busy: back is swallowed like every other
    // input, so a second press cannot stack another action behind the first.
    BackHandler(enabled = viewModel.opening || back != BackAction.LeaveApp) {
        if (!viewModel.opening) {
            when (back) {
                BackAction.CloseReader -> viewModel.closeReader()
                BackAction.GoToLibrary -> viewModel.navigate(Screen.Library)
                BackAction.LeaveApp -> Unit
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background)) {
        val wide = isWideLayout(maxWidth.value.toInt())
        if (page != null) {
            ReaderScreen(
                page = page,
                settings = viewModel.config.reader,
                onSettingsChange = viewModel::updateReaderSettings,
                onChapterChange = viewModel::goToChapter,
                onPositionChange = viewModel::reportReadingPosition,
                onClose = viewModel::closeReader,
            )
        } else {
            NavigationChrome(
                wide = wide,
                current = viewModel.screen,
                downloads = viewModel.downloads.count { it.active },
                onSelect = viewModel::navigate,
            ) {
                    when (viewModel.screen) {
                        Screen.Library -> LibraryScreen(
                            library = viewModel.library,
                            sortMode = viewModel.config.defaultSort,
                            onSortChange = { viewModel.updateConfig(viewModel.config.copy(defaultSort = it)) },
                            onOpenBook = viewModel::openBook,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onRemoveBook = viewModel::removeBook,
                            onImport = onAddBooks,
                            onGetBooks = { viewModel.navigate(Screen.Search) },
                            error = viewModel.error,
                            onDismissError = viewModel::dismissError,
                        )

                        Screen.Search -> SearchScreen(
                            state = viewModel.search,
                            rows = viewModel.searchGroups,
                            downloads = viewModel.downloads,
                            onLogin = viewModel::signIn,
                            onSearch = viewModel::searchBooks,
                            onExtensionChange = viewModel::setSearchExtension,
                            onLanguageChange = viewModel::setSearchLanguage,
                            onDownload = viewModel::download,
                            onOpenBook = viewModel::openBook,
                            onClearSearch = viewModel::clearSearch,
                            loadCover = viewModel::coverBytes,
                            loadRecommendationCover = viewModel::recommendationCover,
                            onPreviousPage = viewModel::previousSearchPage,
                            onNextPage = viewModel::nextSearchPage,
                        )

                        Screen.Downloads -> DownloadsScreen(
                            tasks = viewModel.downloads,
                            onOpenBook = viewModel::openBook,
                            onRetry = viewModel::download,
                        )

                        Screen.Settings -> SettingsScreen(
                            config = viewModel.config,
                            storageSummary = viewModel.storageSummary(),
                            onConfigChange = viewModel::updateConfig,
                            onImportFolder = onImportFolder,
                            onSignOut = viewModel::signOut,
                            appVersion = viewModel.appVersion,
                            update = viewModel.update,
                            onCheckUpdates = viewModel::checkForUpdates,
                            onInstallUpdate = viewModel::installUpdate,
                            onOpenReleases = viewModel::openReleasesPage,
                        )
                    }
            }
        }

        LoadingOverlay(
            visible = viewModel.opening,
            message = "Opening your book…",
        )

        ToastStack(
            toasts = viewModel.toasts,
            onUndo = viewModel::undoRemove,
            onDismiss = viewModel::dismissToast,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        )
    }
}

@Composable
private fun SideNav(current: Screen, downloads: Int, onSelect: (Screen) -> Unit) {
    val colors = LocalEstanteColors.current
    NavigationRail(
        containerColor = colors.surface,
        modifier = Modifier.testTag("side-nav"),
    ) {
        RailItem("Library", Icons.Filled.List, current == Screen.Library, colors) { onSelect(Screen.Library) }
        RailItem("Get books", Icons.Filled.Search, current == Screen.Search, colors) { onSelect(Screen.Search) }
        RailItem(
            if (downloads > 0) "Downloads ($downloads)" else "Downloads",
            Icons.Filled.Add,
            current == Screen.Downloads,
            colors,
        ) { onSelect(Screen.Downloads) }
        RailItem("Settings", Icons.Filled.Settings, current == Screen.Settings, colors) { onSelect(Screen.Settings) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.RailItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    colors: EstanteColors,
    onClick: () -> Unit,
) {
    NavigationRailItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
        colors = androidx.compose.material3.NavigationRailItemDefaults.colors(
            selectedIconColor = colors.accent,
            selectedTextColor = colors.accent,
            indicatorColor = colors.accent.copy(alpha = 0.16f),
            unselectedIconColor = colors.textSecondary,
            unselectedTextColor = colors.textSecondary,
        ),
    )
}

@Composable
private fun BottomNav(current: Screen, downloads: Int, onSelect: (Screen) -> Unit) {
    val colors = LocalEstanteColors.current
    NavigationBar(containerColor = colors.surface, modifier = Modifier.testTag("bottom-nav")) {
        NavItem("Library", Icons.Filled.List, current == Screen.Library, colors.accent, colors.textSecondary) {
            onSelect(Screen.Library)
        }
        NavItem("Get books", Icons.Filled.Search, current == Screen.Search, colors.accent, colors.textSecondary) {
            onSelect(Screen.Search)
        }
        NavItem(
            if (downloads > 0) "Downloads ($downloads)" else "Downloads",
            Icons.Filled.Add,
            current == Screen.Downloads,
            colors.accent,
            colors.textSecondary,
        ) { onSelect(Screen.Downloads) }
        NavItem("Settings", Icons.Filled.Settings, current == Screen.Settings, colors.accent, colors.textSecondary) {
            onSelect(Screen.Settings)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    onClick: () -> Unit,
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
            selectedIconColor = activeColor,
            selectedTextColor = activeColor,
            unselectedIconColor = inactiveColor,
            unselectedTextColor = inactiveColor,
            indicatorColor = Color.Transparent,
        ),
    )
}

@Composable
fun ToastStack(
    toasts: List<Toast>,
    onUndo: (String) -> Unit,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (toasts.isEmpty()) return
    val colors = LocalEstanteColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp)
            .testTag("toast-stack"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (toast in toasts) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.textPrimary)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = toast.message,
                    color = colors.background,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                val undo = toast.undoBookId
                if (undo != null) {
                    Text(
                        text = "Undo",
                        color = colors.background,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .border(1.dp, colors.background.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                            .clickable(role = Role.Button) {
                                onUndo(undo)
                                onDismiss(toast.id)
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button) { onDismiss(toast.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Dismiss notification",
                        tint = colors.background,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}
