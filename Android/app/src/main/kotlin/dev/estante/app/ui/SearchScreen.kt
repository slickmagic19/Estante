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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.estante.core.zlib.SearchBook

/** Width below which a search result stacks its action under the cover and title. */
const val RESULT_ROW_INLINE_MIN_DP: Int = 300

/**
 * Search a Z-Library mirror and download straight into the library.
 *
 * Signing in is a one-time step the app stores, so the form only appears when
 * there is no saved session.
 */
@Composable
fun SearchScreen(
    state: SearchUiState,
    onLogin: (email: String, password: String, domain: String) -> Unit,
    onSearch: (query: String) -> Unit,
    onDownload: (SearchBook) -> Unit,
    rows: List<SearchGroup> = emptyList(),
    downloads: List<DownloadTask> = emptyList(),
    onExtensionChange: (String) -> Unit = {},
    onLanguageChange: (String) -> Unit = {},
    onOpenBook: (String) -> Unit = {},
    onClearSearch: () -> Unit = {},
    loadCover: suspend (String) -> ByteArray? = { null },
    loadRecommendationCover: suspend (SearchBook) -> ByteArray? = { null },
    onPreviousPage: () -> Unit = {},
    onNextPage: () -> Unit = {},
) {
    val colors = LocalEstanteColors.current
    val shown = rows.ifEmpty { groupResults(state.results) }
    var query by remember(state.query) { mutableStateOf(state.query) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(16.dp)
            .testTag("search-screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Get books", style = MaterialTheme.typography.headlineLarge, color = colors.textPrimary)
            Text(
                "Search a Z-Library mirror and download straight into your library.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
            )
        }

        if (!state.signedIn) {
            SignInCard(state = state, colors = colors, onLogin = onLogin)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    SearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Title, author or ISBN…",
                    )
                }
                AccentButton("Search") { onSearch(query.trim()) }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SegmentedRow(
                    options = SEARCH_EXTENSIONS.map { it.label },
                    selectedIndex = SEARCH_EXTENSIONS.indexOfFirst { it.value == state.ext }.coerceAtLeast(0),
                    onSelect = { index -> onExtensionChange(SEARCH_EXTENSIONS[index].value) },
                    modifier = Modifier.weight(1f).testTag("ext-filter"),
                    contentDescription = "File type filter",
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LanguagePicker(state = state, colors = colors, onLanguageChange = onLanguageChange)
                Text(
                    text = if (state.email.isBlank()) "Signed in" else "Signed in as ${state.email}",
                    fontSize = 11.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (state.status.isNotBlank() && !state.busy) {
            Text(state.status, fontSize = 12.sp, color = colors.textSecondary)
        }

        when {
            !state.signedIn -> Unit

            state.busy -> {
                SectionHeading("Searching", 0)
                SearchSkeletons(modifier = Modifier.fillMaxWidth().weight(1f))
            }

            !state.searched -> {
                SectionHeading("Recommended", RECOMMENDED_BOOKS.size)
                Recommendations(
                    loadCover = loadRecommendationCover,
                    books = RECOMMENDED_BOOKS,
                    onPick = { book -> query = book.title; onSearch(book.title) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }

            shown.isEmpty() -> {
                Text(
                    "No results for that search. Try another title, or clear the filters.",
                    fontSize = 13.sp,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 12.dp),
                )
                GhostButton("Clear filters") { onClearSearch() }
            }

            else -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        buildString {
                            append(shown.size)
                            append(if (shown.size == 1) " result" else " results")
                            if (state.totalPages > 1) append(" · page ${state.page} of ${state.totalPages}")
                        },
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    GhostButton("Clear search") { onClearSearch() }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("search-results"),
                ) {
                    items(shown, key = { it.key }) { group ->
                        ResultRow(
                            loadCover = loadCover,
                            group = group,
                            colors = colors,
                            download = downloads.firstOrNull {
                                it.title.equals(group.title, ignoreCase = true) && it.active
                            },
                            onDownload = onDownload,
                            onOpenBook = onOpenBook,
                        )
                    }
                }
                if (state.totalPages > 1) {
                    SearchPager(
                        page = state.page,
                        totalPages = state.totalPages,
                        colors = colors,
                        onPrevious = onPreviousPage,
                        onNext = onNextPage,
                    )
                }
            }
        }
    }
}

/** The mirror pages its results, so the shelf of results needs a way through them. */
@Composable
private fun SearchPager(
    page: Int,
    totalPages: Int,
    colors: EstanteColors,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("search-pager"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (page > 1) {
            GhostButton("Previous page") { onPrevious() }
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Text(
            "Page $page of $totalPages",
            fontSize = 12.sp,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = 14.dp).testTag("page-label"),
        )
        if (page < totalPages) {
            GhostButton("Next page") { onNext() }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** The language filter: a compact menu, since the list has sixteen languages. */
@Composable
private fun LanguagePicker(
    state: SearchUiState,
    colors: EstanteColors,
    onLanguageChange: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val label = SEARCH_LANGUAGES.firstOrNull { it.value == state.language }?.label ?: "Any language"

    Box {
        Row(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(colors.neutral)
                .clickable(role = Role.DropdownList) { open = true }
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("language-filter"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Language", fontSize = 11.sp, color = colors.textSecondary)
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SEARCH_LANGUAGES.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, fontSize = 13.sp) },
                    onClick = {
                        open = false
                        onLanguageChange(option.value)
                    },
                    modifier = Modifier.testTag("language-option-${option.value.ifBlank { "any" }}"),
                )
            }
        }
    }
}

/** Curated starter picks: tapping one searches for it. */
@Composable
private fun Recommendations(
    loadCover: suspend (SearchBook) -> ByteArray?,
    books: List<SearchBook>,
    onPick: (SearchBook) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalEstanteColors.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 104.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.testTag("recommendations"),
    ) {
        items(books, key = { it.title }) { book ->
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onPick(book) }
                    .testTag("rec-${book.title}"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RecommendedCover(
                    book = book,
                    load = loadCover,
                    modifier = Modifier.fillMaxWidth().height(96.dp),
                )
                Text(
                    book.title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    book.author,
                    fontSize = 10.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SignInCard(
    state: SearchUiState,
    colors: EstanteColors,
    onLogin: (String, String, String) -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(state.domain) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
            .padding(16.dp)
            .testTag("sign-in-card"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Sign in to Z-Library", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = colors.textPrimary)
        Text(
            "Your session is remembered, so this is a one-time step.",
            fontSize = 12.sp,
            color = colors.textSecondary,
        )
        LabeledField("Email", email, KeyboardType.Email, colors) { email = it }
        LabeledField("Password", password, KeyboardType.Password, colors, masked = true) { password = it }
        LabeledField("Mirror", domain, KeyboardType.Uri, colors) { domain = it }
        AccentButton(
            "Sign in",
            enabled = email.isNotBlank() && password.isNotBlank(),
        ) { onLogin(email.trim(), password, domain.trim()) }
    }
}

@Composable
private fun LabeledField(
    label: String,
    value: String,
    keyboard: KeyboardType,
    colors: EstanteColors,
    masked: Boolean = false,
    onChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 11.sp, color = colors.textSecondary)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.background)
                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.textPrimary),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().testTag("field-$label"),
            )
        }
    }
}

/**
 * One book: its preferred format, a picker when the mirror offers more than
 * one, and either Download or Open when the shelf already has it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultRow(
    loadCover: suspend (String) -> ByteArray?,
    group: SearchGroup,
    colors: EstanteColors,
    download: DownloadTask?,
    onDownload: (SearchBook) -> Unit,
    onOpenBook: (String) -> Unit,
) {
    var selected by remember(group.key) { mutableStateOf(0) }
    val current = group.formats.getOrNull(selected) ?: group.preferred
    val percent = download?.percent ?: 0

    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .padding(10.dp)
            .testTag("result-${group.title}"),
    ) {
        val stacked = maxWidth < RESULT_ROW_INLINE_MIN_DP.dp * fontScale
        val body: @Composable (Modifier) -> Unit = { modifier ->
            Row(
                modifier = modifier,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteCover(
                    url = group.cover,
                    title = group.title,
                    load = loadCover,
                    modifier = Modifier.size(width = 44.dp, height = 64.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        group.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                    )
                    Text(group.author, fontSize = 12.sp, color = colors.textSecondary, maxLines = 1)
                    Text(
                        listOf(current.extension.uppercase(), current.size, current.year)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        fontSize = 11.sp,
                        color = colors.textSecondary,
                    )
                    if (group.bookId != null) {
                        Text("In your library", fontSize = 11.sp, color = colors.textSuccess)
                    }
                    if (group.formats.size > 1) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            group.formats.forEachIndexed { index, format ->
                                FormatChip(
                                    label = format.extension.uppercase(),
                                    active = index == selected,
                                    colors = colors,
                                    modifier = Modifier.testTag("format-${group.key}-${format.extension}"),
                                ) { selected = index }
                            }
                        }
                    }
                }
                if (!stacked) {
                    ResultRowAction(
                        percent = percent,
                        download = download,
                        bookId = group.bookId,
                        onDownload = { onDownload(current) },
                        onOpenBook = onOpenBook,
                    )
                }
            }
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                body(Modifier.fillMaxWidth())
                ResultRowAction(
                    percent = percent,
                    download = download,
                    bookId = group.bookId,
                    stacked = true,
                    onDownload = { onDownload(current) },
                    onOpenBook = onOpenBook,
                )
            }
        } else {
            body(Modifier.fillMaxWidth())
        }
    }
}

/** The trailing control on a result row: progress, Open, or Download. */
@Composable
private fun ResultRowAction(
    percent: Int,
    download: DownloadTask?,
    bookId: String?,
    stacked: Boolean = false,
    onDownload: () -> Unit,
    onOpenBook: (String) -> Unit,
) {
    val colors = LocalEstanteColors.current
    val fill = if (stacked) Modifier.fillMaxWidth() else Modifier
    when {
        download != null -> {
            if (stacked) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProgressBar(progress = percent / 100f, modifier = Modifier.weight(1f))
                    Text("${percent}%", fontSize = 11.sp, color = colors.textSecondary)
                }
            } else {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${percent}%", fontSize = 11.sp, color = colors.textSecondary)
                    ProgressBar(progress = percent / 100f, modifier = Modifier.widthIn(min = 64.dp))
                }
            }
        }
        bookId != null -> AccentButton("Open", modifier = fill) { onOpenBook(bookId) }
        else -> GhostButton("Download", modifier = fill) { onDownload() }
    }
}

@Composable
private fun FormatChip(
    label: String,
    active: Boolean,
    colors: EstanteColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) colors.textPrimary else colors.neutral)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) colors.background else colors.textPrimary,
        )
    }
}

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTask>,
    onOpenBook: (String) -> Unit,
    onRetry: (SearchBook) -> Unit = {},
) {
    val colors = LocalEstanteColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(16.dp)
            .testTag("downloads-screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Downloads", style = MaterialTheme.typography.headlineLarge, color = colors.textPrimary)
        Text(
            downloadSummary(tasks).ifBlank { "Nothing is downloading right now." },
            fontSize = 12.sp,
            color = colors.textSecondary,
        )
        if (tasks.isEmpty()) {
            Text(
                "Books you download from Get books appear here while they arrive.",
                fontSize = 13.sp,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(tasks, key = { it.id }) { task ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surface)
                        .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                        .clickable(enabled = task.bookId != null) { task.bookId?.let(onOpenBook) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            task.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            task.error ?: task.phase.label,
                            fontSize = 11.sp,
                            color = if (task.phase == DownloadPhase.Failed) colors.textError else colors.textSecondary,
                        )
                        if (task.active) {
                            ProgressBar(
                                progress = task.percent / 100f,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                        }
                    }
                    if (task.phase == DownloadPhase.Done) {
                        GhostButton("Open") { task.bookId?.let(onOpenBook) }
                    } else if (task.phase == DownloadPhase.Failed) {
                        val retry = task.book
                        if (retry != null) {
                            GhostButton("Try again") { onRetry(retry) }
                        }
                    }
                }
            }
        }
    }
}
