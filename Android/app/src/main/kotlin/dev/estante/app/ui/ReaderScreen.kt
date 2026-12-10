package dev.estante.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import dev.estante.core.config.LineSpacing
import dev.estante.core.config.ReaderFont
import dev.estante.core.config.ReaderSettings
import dev.estante.core.config.ReaderTheme
import dev.estante.core.config.ReaderWidth
import dev.estante.core.text.ChapterImage
import dev.estante.core.text.Paragraph
import dev.estante.core.text.ParagraphStyle
import kotlin.math.roundToInt

/**
 * The reading surface: a top bar, the chapter itself, a footer for navigation,
 * and two overlays — the table of contents and the reading settings.
 */
@Composable
fun ReaderScreen(
    page: ReaderPage,
    settings: ReaderSettings,
    onSettingsChange: (ReaderSettings) -> Unit,
    onChapterChange: (Int) -> Unit,
    onPositionChange: (Float) -> Unit = {},
    onClose: () -> Unit,
) {
    val colors = ReaderColors.forTheme(settings.theme)
    var showToc by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // Back closes an overlay first, then the page; the shelf is one more step
    // behind that, handled by the app root.
    BackHandler(enabled = showToc || showSettings) {
        showToc = false
        showSettings = false
    }

    // A chapter opens on the spot recorded for it, so reopening a book lands on
    // the same line instead of the top. Reporting the position back only starts
    // once that jump has landed: the empty list reports 0 before it.
    LaunchedEffect(page.index, page.chapterOffset) {
        listState.scrollToItem(0)
        if (page.chapterOffset > 0f) {
            val info = snapshotFlow { listState.layoutInfo }.first { layout ->
                layout.totalItemsCount > 0 && layout.visibleItemsInfo.isNotEmpty() &&
                    layout.visibleItemsInfo.first().size > 0
            }
            val item = info.visibleItemsInfo.first()
            val viewport = info.viewportEndOffset - info.viewportStartOffset
            val scrollable = (item.size - viewport).coerceAtLeast(0)
            if (scrollable > 0) {
                listState.scrollToItem(
                    index = 0,
                    scrollOffset = (page.chapterOffset.coerceIn(0f, 1f) * scrollable).roundToInt(),
                )
            }
        }
        // Report how far down the chapter the reader scrolls, so the position
        // survives leaving the book.
        snapshotFlow { listState.readingFraction() }
            .distinctUntilChanged()
            .collect { fraction -> onPositionChange(fraction) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("reader"),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            ReaderTopBar(
                page = page,
                colors = colors,
                settingsOpen = showSettings,
                onBack = onClose,
                onContents = {
                    showSettings = false
                    showToc = true
                },
                onSettings = {
                    showToc = false
                    showSettings = !showSettings
                },
            )

            if (page.isEmpty) {
                EmptyBook(page.bookTitle, colors, onClose)
            } else if (page.pageImage != null) {
                // A PDF page is a picture of a page: it fills the reading area and
                // zooms, rather than being squeezed into the text column.
                PdfPageViewer(
                    bytes = page.pageImage,
                    pageIndex = page.index,
                    colors = colors,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(page.index) {
                            detectTapGestures { offset ->
                                val third = size.width / 3f
                                when {
                                    offset.x < third && page.canGoPrev -> onChapterChange(page.index - 1)
                                    offset.x > size.width - third && page.canGoNext ->
                                        onChapterChange(page.index + 1)
                                }
                            }
                        },
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag("reader-scroll"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        item {
                            ChapterBody(page = page, settings = settings, colors = colors)
                        }
                    }
                }
            }

            if (!page.isEmpty) {
                ReaderFooter(page = page, colors = colors, onChapterChange = onChapterChange)
            }
        }

        if (showToc || showSettings) {
            Scrim(onClick = {
                showToc = false
                showSettings = false
            })
        }

        if (showToc) {
            TocDrawer(
                page = page,
                colors = colors,
                onSelect = { index ->
                    showToc = false
                    if (index != page.index) onChapterChange(index)
                },
                onClose = { showToc = false },
            )
        }

        if (showSettings) {
            SettingsPanel(
                settings = settings,
                colors = colors,
                onChange = onSettingsChange,
                onClose = { showSettings = false },
            )
        }
    }
}

/**
 * How far down the chapter the reader sits, as a fraction of the distance the
 * chapter can scroll.
 *
 * A chapter is one lazy item, so the list's own scroll offset inside that item
 * is the chapter's position; the range it moves through is the item's height
 * less the height of the window showing it.
 */
internal fun LazyListState.readingFraction(): Float {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 } ?: return 0f
    val viewport = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
    val scrollable = item.size - viewport
    if (scrollable <= 0) return 0f
    return (firstVisibleItemScrollOffset.toFloat() / scrollable).coerceIn(0f, 1f)
}

@Composable
private fun ReaderTopBar(
    page: ReaderPage,
    colors: ReaderColors,
    settingsOpen: Boolean,
    onBack: () -> Unit,
    onContents: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReaderIconButton("Back to library", colors, onBack) {
            Icon(Icons.Filled.ArrowBack, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
        }
        Box(Modifier.weight(1f)) {
            Column {
                Text(
                    text = page.bookTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = colors.text,
                )
                Text(
                    text = page.author,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    color = colors.muted,
                )
            }
        }
        if (page.total > 0) {
            ReaderIconButton("Contents", colors, onContents) {
                Icon(Icons.Filled.List, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
            }
        }
        Box(
            modifier = Modifier
                .heightIn(min = 32.dp)
                .widthIn(min = 32.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (settingsOpen) colors.hover else Color.Transparent)
                .clickable(role = Role.Button, onClick = onSettings)
                .semantics { contentDescription = "Reading settings" }
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Aa", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.muted)
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
}

@Composable
private fun ReaderIconButton(
    description: String,
    colors: ReaderColors,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun ChapterBody(page: ReaderPage, settings: ReaderSettings, colors: ReaderColors) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxWidth = when (settings.pageWidth) {
        ReaderWidth.Narrow -> 560.dp
        ReaderWidth.Standard -> 720.dp
        ReaderWidth.Wide -> 900.dp
    }.coerceAtMost((screenWidthDp - 24).dp)

    Column(
        modifier = Modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (page.pageImage == null) {
            Text(
                text = "Chapter ${page.index + 1} of ${page.total}",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.muted,
            )
            if (page.chapterTitle.isNotBlank()) {
                Text(
                    text = page.chapterTitle,
                    fontFamily = if (settings.font == ReaderFont.Serif) LoraFamily else InterFamily,
                    fontSize = (settings.fontSize + 8).sp,
                    lineHeight = ((settings.fontSize + 8) * 1.25f).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
            if (page.paragraphs.isEmpty() && page.images.isEmpty()) {
                Text(
                    "This chapter has no readable text.",
                    fontSize = settings.fontSize.sp,
                    color = colors.muted,
                )
            }
            for (paragraph in page.paragraphs) {
                ParagraphBlock(paragraph, settings, colors)
            }
            for (image in page.images) {
                ChapterIllustration(image, colors)
            }
        }
    }
}

@Composable
private fun ParagraphBlock(paragraph: Paragraph, settings: ReaderSettings, colors: ReaderColors) {
    val family = if (settings.font == ReaderFont.Serif) LoraFamily else InterFamily
    val size = settings.fontSize.sp
    val line = (settings.fontSize * settings.lineHeight).sp
    if (paragraph.text.isEmpty()) {
        Spacer(Modifier.height((settings.fontSize * settings.lineHeight).dp))
        return
    }
    when (paragraph.style) {
        ParagraphStyle.Verbatim -> Text(
            text = paragraph.text,
            fontFamily = MonoFamily,
            fontSize = (settings.fontSize * 0.86f).sp,
            lineHeight = (settings.fontSize * settings.lineHeight * 0.94f).sp,
            color = colors.text,
            modifier = Modifier.fillMaxWidth(),
        )

        ParagraphStyle.Quote -> Text(
            text = paragraph.text,
            fontFamily = family,
            fontStyle = FontStyle.Italic,
            fontSize = size,
            lineHeight = line,
            color = colors.muted,
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp),
        )

        ParagraphStyle.Heading -> Text(
            text = paragraph.text,
            fontFamily = family,
            fontSize = (settings.fontSize * 1.2f).sp,
            lineHeight = (settings.fontSize * 1.5f).sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.text,
        )

        ParagraphStyle.Verse -> Text(
            text = paragraph.text,
            fontFamily = family,
            fontStyle = FontStyle.Italic,
            fontSize = size,
            lineHeight = line,
            color = colors.text,
            modifier = Modifier.padding(start = 16.dp),
        )

        ParagraphStyle.Body -> Text(
            text = paragraph.text,
            fontFamily = family,
            fontSize = size,
            lineHeight = line,
            color = colors.text,
            textAlign = if (settings.justify) TextAlign.Justify else TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ChapterIllustration(image: ChapterImage, colors: ReaderColors) {
    val bitmap = rememberBitmap(image.bytes)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = image.altText(),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)),
        )
        if (image.alt.isNotBlank()) {
            Text(
                text = image.alt,
                fontSize = 12.sp,
                color = colors.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ReaderFooter(
    page: ReaderPage,
    colors: ReaderColors,
    onChapterChange: (Int) -> Unit,
) {
    var sliderValue by remember(page.index, page.total) { mutableFloatStateOf((page.index + 1).toFloat()) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.border))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FooterButton(
            description = "Previous chapter",
            enabled = page.canGoPrev,
            colors = colors,
            onClick = { if (page.canGoPrev) onChapterChange(page.index - 1) },
        ) {
            Icon(
                Icons.Filled.KeyboardArrowLeft,
                contentDescription = null,
                tint = if (page.canGoPrev) colors.muted else colors.border,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Chapter ${page.index + 1} of ${page.total} · ${page.percent}% read",
                fontSize = 11.sp,
                color = colors.muted,
                maxLines = 1,
            )
            if (page.total > 1) {
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = {
                        val target = sliderValue.toInt().coerceIn(1, page.total) - 1
                        if (target != page.index) onChapterChange(target)
                    },
                    valueRange = 1f..page.total.toFloat(),
                    steps = (page.total - 2).coerceAtLeast(0),
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.border,
                    ),
                    modifier = Modifier.testTag("chapter-slider"),
                )
            }
        }
        FooterButton(
            description = "Next chapter",
            enabled = page.canGoNext,
            colors = colors,
            onClick = { if (page.canGoNext) onChapterChange(page.index + 1) },
        ) {
            Icon(
                Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = if (page.canGoNext) colors.muted else colors.border,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun FooterButton(
    description: String,
    enabled: Boolean,
    colors: ReaderColors,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun Scrim(onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("reader-scrim"),
    )
}

@Composable
private fun TocDrawer(
    page: ReaderPage,
    colors: ReaderColors,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.82f)
                .widthIn(max = 320.dp)
                .background(colors.surface)
                .padding(vertical = 12.dp)
                .testTag("toc-drawer"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Contents", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = colors.text)
                    Text(
                        "${page.total} chapter${if (page.total == 1) "" else "s"}",
                        fontSize = 11.sp,
                        color = colors.muted,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button, onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Close contents",
                        tint = colors.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                items(page.chapterTitles.size) { index ->
                    val current = index == page.index
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (current) colors.current else Color.Transparent)
                            .clickable(role = Role.Button) { onSelect(index) }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            fontSize = 12.sp,
                            color = if (current) colors.text else colors.muted,
                            modifier = Modifier.widthIn(min = 18.dp),
                        )
                        Text(
                            text = page.chapterTitles[index],
                            fontSize = 13.sp,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            color = colors.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun SettingsPanel(
    settings: ReaderSettings,
    colors: ReaderColors,
    onChange: (ReaderSettings) -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopEnd,
    ) {
        Column(
            modifier = Modifier
                .padding(top = 8.dp, end = 8.dp)
                .fillMaxWidth(0.92f)
                .widthIn(max = 340.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surface)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .testTag("reader-settings"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Reading settings",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = colors.text,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.Button, onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Close reading settings",
                        tint = colors.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            SettingsField("Text size", colors) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StepButton("Decrease text size", "A−", colors) { onChange(settings.smallerFont()) }
                    Text(
                        "${settings.fontSize.toInt()} px · line ${settings.lineChoice().value}",
                        fontSize = 12.sp,
                        color = colors.muted,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                    )
                    StepButton("Increase text size", "A+", colors) { onChange(settings.largerFont()) }
                }
            }

            SettingsField("Line spacing", colors) {
                ReaderSegments(
                    options = LineSpacing.entries.map { it.label },
                    selected = LineSpacing.entries.indexOf(settings.lineChoice()),
                    colors = colors,
                ) { index -> onChange(settings.copy(lineHeight = LineSpacing.entries[index].value)) }
            }

            SettingsField("Typeface", colors) {
                ReaderSegments(
                    options = listOf("Serif", "Sans"),
                    selected = if (settings.font == ReaderFont.Serif) 0 else 1,
                    colors = colors,
                ) { index ->
                    onChange(settings.copy(font = if (index == 0) ReaderFont.Serif else ReaderFont.Sans))
                }
            }

            SettingsField("Page width", colors) {
                ReaderSegments(
                    options = ReaderWidth.entries.map { it.label },
                    selected = ReaderWidth.entries.indexOf(settings.pageWidth),
                    colors = colors,
                ) { index -> onChange(settings.copy(pageWidth = ReaderWidth.entries[index])) }
            }

            SettingsField("Text alignment", colors) {
                ReaderSegments(
                    options = listOf("Left", "Justified"),
                    selected = if (settings.justify) 1 else 0,
                    colors = colors,
                ) { index -> onChange(settings.copy(justify = index == 1)) }
            }

            SettingsField("Page theme", colors) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (theme in ReaderTheme.entries) {
                        val active = settings.theme == theme
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (active) colors.accent else colors.border,
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable(role = Role.Button) { onChange(settings.copy(theme = theme)) }
                                .padding(vertical = 8.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ReaderColors.forTheme(theme).background)
                                    .border(1.dp, colors.border, RoundedCornerShape(6.dp)),
                            )
                            Text(
                                theme.label,
                                fontSize = 11.sp,
                                color = colors.text,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                            Text(if (active) "✓" else " ", fontSize = 11.sp, color = colors.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsField(label: String, colors: ReaderColors, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.muted)
        content()
    }
}

@Composable
private fun StepButton(description: String, label: String, colors: ReaderColors, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(999.dp))
            .border(1.dp, colors.border, RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
    }
}

@Composable
private fun ReaderSegments(
    options: List<String>,
    selected: Int,
    colors: ReaderColors,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.hover)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, option ->
            val active = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) colors.surface else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) colors.text else colors.muted,
                )
            }
        }
    }
}

@Composable
private fun EmptyBook(title: String, colors: ReaderColors, onClose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, color = colors.text)
        Text("This file doesn’t contain any readable text.", color = colors.muted)
        AccentButton("Back to library", onClick = onClose)
    }
}
