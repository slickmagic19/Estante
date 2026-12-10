package dev.estante.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.estante.core.book.BookEntry
import dev.estante.core.library.Library
import dev.estante.core.library.LibraryFilter
import dev.estante.core.library.SortMode
import dev.estante.core.library.continueReading
import dev.estante.core.library.filteredBooks

/** Width below which the shelf header stacks its actions under the heading. */
const val LIBRARY_HEADER_INLINE_MIN_DP: Int = 340

/** Width below which the continue-reading card stacks its resume action. */
const val CONTINUE_INLINE_MIN_DP: Int = 300

/**
 * The shelf: continue-reading hero, search, shelf filters, sort and the cover
 * grid. Every action is a callback so the screen stays a pure function of state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    library: Library,
    sortMode: SortMode,
    onSortChange: (SortMode) -> Unit,
    onOpenBook: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onRemoveBook: (String) -> Unit,
    onImport: () -> Unit,
    onGetBooks: () -> Unit,
    error: String? = null,
    onDismissError: () -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(LibraryFilter.All) }

    val colors = LocalEstanteColors.current
    val books = filteredBooks(library.books, query, filter, sortMode)
    val hero = if (query.isBlank() && filter == LibraryFilter.All) continueReading(library.books) else null

    val counts = mapOf(
        LibraryFilter.All to library.books.size,
        LibraryFilter.Reading to library.inProgressCount(),
        LibraryFilter.Finished to library.finishedCount(),
        LibraryFilter.Favorites to library.favoriteCount(),
    )

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 158.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("library-grid"),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val fontScale = LocalDensity.current.fontScale
                BoxWithConstraints {
                    val actions: @Composable () -> Unit = {
                        GhostButton("Get books", onClick = onGetBooks)
                        AccentButton("Add books", icon = true, onClick = onImport)
                    }
                    val heading: @Composable () -> Unit = {
                        Text(
                            text = "Your library",
                            style = MaterialTheme.typography.headlineLarge,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = library.summary(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                    if (maxWidth < LIBRARY_HEADER_INLINE_MIN_DP.dp * fontScale) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column { heading() }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { actions() }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) { heading() }
                            actions()
                        }
                    }
                }

                if (error != null) {
                    ErrorBanner(message = error, onDismiss = onDismissError)
                }

                if (hero != null) {
                    ContinueCard(book = hero, onOpen = { onOpenBook(hero.id) })
                }

                if (library.books.isNotEmpty()) {
                    SearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Search by title or author…",
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (option in LibraryFilter.all()) {
                            ShelfChip(
                                label = option.label,
                                count = counts[option] ?: 0,
                                selected = filter == option,
                                onClick = { filter = option },
                            )
                        }
                    }
                    SegmentedRow(
                        options = SortMode.all().map { it.label },
                        selectedIndex = SortMode.all().indexOf(sortMode),
                        onSelect = { onSortChange(SortMode.all()[it]) },
                        modifier = Modifier.fillMaxWidth(),
                        contentDescription = "Sort books",
                    )
                    SectionHeading(
                        title = when (filter) {
                            LibraryFilter.All -> "All books"
                            LibraryFilter.Reading -> "Currently reading"
                            LibraryFilter.Finished -> "Finished books"
                            LibraryFilter.Favorites -> "Favorites"
                        },
                        count = books.size,
                    )
                }
            }
        }

        if (library.books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyShelf(onImport = onImport, onGetBooks = onGetBooks)
            }
        } else if (books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                ) {
                    Text("No books match", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    Text(
                        "Try a different title or author, or clear the filters to see your whole shelf.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    GhostButton("Clear filters") {
                        query = ""
                        filter = LibraryFilter.All
                    }
                }
            }
        } else {
            items(books, key = { it.id }) { book ->
                BookCard(
                    book = book,
                    onOpen = { onOpenBook(book.id) },
                    onToggleFavorite = { onToggleFavorite(book.id) },
                    onRemove = { onRemoveBook(book.id) },
                )
            }
        }
    }
}

@Composable
fun BookCard(
    book: BookEntry,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalEstanteColors.current
    var confirming by remember { mutableStateOf(false) }
    val percent = book.progressPercent()

    Box {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .testTag("book-card-${book.title}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.66f)
                .padding(8.dp),
        ) {
            CoverArt(title = book.title, coverPath = book.coverPath, modifier = Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.TopStart).padding(4.dp)) { FormatPill(book.format) }
            Row(
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SmallIconButton(
                    description = if (book.favorite) "Remove from favorites" else "Add to favorites",
                    tint = if (book.favorite) Color(0xFFF2C744) else Color.White,
                    testTag = "favorite-${book.id}",
                    onClick = onToggleFavorite,
                ) {
                    Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                SmallIconButton(
                    description = "Remove ${book.title} from library",
                    testTag = "remove-${book.id}",
                    onClick = { confirming = true },
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                }
            }
        }

        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp, top = 2.dp)) {
            Text(
                text = book.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
            )
            Text(
                text = book.author,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                ProgressBar(progress = book.progress, modifier = Modifier.weight(1f))
                Text(
                    text = if (percent == 0) "New" else "$percent%",
                    fontSize = 11.sp,
                    color = colors.textSecondary,
                )
            }
            AccentButton(
                label = book.readLabel,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                onClick = onOpen,
            )
        }
    }

    if (confirming) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surface)
                .clickable(enabled = false) {}
                .padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Remove from library?",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    "“${book.title}” will be removed from your shelf. The file stays on your device, and you can undo this from the notification.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Cancel") { confirming = false }
                    AccentButton("Remove") {
                        confirming = false
                        onRemove()
                    }
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContinueCard(book: BookEntry, onOpen: () -> Unit) {
    val colors = LocalEstanteColors.current
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen)
            .padding(12.dp),
    ) {
        val stackAction = maxWidth < CONTINUE_INLINE_MIN_DP.dp * fontScale
        val details: @Composable (Modifier) -> Unit = { modifier ->
            Row(
                modifier = modifier,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(
                    title = book.title,
                    coverPath = book.coverPath,
                    modifier = Modifier.size(width = 62.dp, height = 92.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Continue reading",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                    Text(
                        book.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                    )
                    Text(book.author, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    FlowRow(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProgressBar(progress = book.progress, modifier = Modifier.weight(1f))
                        Text("${book.progressPercent()}% complete", fontSize = 11.sp, color = colors.textSecondary)
                    }
                }
                if (!stackAction) {
                    AccentButton("Resume", onClick = onOpen)
                }
            }
        }
        if (stackAction) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                details(Modifier.fillMaxWidth())
                AccentButton("Resume", modifier = Modifier.fillMaxWidth(), onClick = onOpen)
            }
        } else {
            details(Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun EmptyShelf(onImport: () -> Unit, onGetBooks: () -> Unit) {
    val colors = LocalEstanteColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
    ) {
        Text("Your shelf is empty", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
        Text(
            "Add books from your device, or find something new to read.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AccentButton("Add books", icon = true, onClick = onImport)
            GhostButton("Get books", onClick = onGetBooks)
        }
    }
}

@Composable
fun SearchField(query: String, onQueryChange: (String) -> Unit, placeholder: String) {
    val colors = LocalEstanteColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(placeholder, color = colors.textSecondary, fontSize = 14.sp)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.textPrimary),
                modifier = Modifier.fillMaxWidth().testTag("search-field"),
            )
        }
        if (query.isNotEmpty()) {
            SmallIconButton(description = "Clear search", onClick = { onQueryChange("") }) {
                Icon(Icons.Filled.Close, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
fun AccentButton(
    label: String,
    modifier: Modifier = Modifier,
    icon: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalEstanteColors.current
    Row(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (enabled) colors.accent else colors.neutral)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = if (enabled) colors.onAccent else colors.textDisabled,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) colors.onAccent else colors.textDisabled,
            maxLines = 1,
        )
    }
}

@Composable
fun GhostButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalEstanteColors.current
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(999.dp))
            .border(1.dp, colors.border, RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, color = colors.textPrimary, maxLines = 1)
    }
}

@Composable
fun SmallIconButton(
    description: String,
    onClick: () -> Unit,
    tint: Color = Color.White,
    testTag: String? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(role = Role.Button) { onClick() }
            .semantics { contentDescription = description }
            .let { if (testTag != null) it.testTag(testTag) else it },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides tint,
        ) { content() }
    }
}

@Composable
fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    val colors = LocalEstanteColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.errorMuted)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = message,
            color = colors.textError,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        SmallIconButton(description = "Dismiss", tint = colors.textError, onClick = onDismiss) {
            Icon(Icons.Filled.Close, contentDescription = null, tint = colors.textError, modifier = Modifier.size(14.dp))
        }
    }
}
