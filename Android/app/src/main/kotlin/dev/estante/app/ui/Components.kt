package dev.estante.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.estante.core.cover.Covers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Load a cover or page image off the main thread. */
@Composable
fun rememberBitmap(path: String?): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = path) {
        value = if (path == null || !File(path).isFile) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
            }
        }
    }
    return bitmap
}

@Composable
fun rememberBitmap(bytes: ByteArray?): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = bytes) {
        value = if (bytes == null || bytes.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        }
    }
    return bitmap
}

/** A book cover: real artwork when there is any, otherwise a tonal fallback. */
@Composable
fun CoverArt(
    title: String,
    coverPath: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 10,
    /** Artwork that is not on disk yet, such as a freshly fetched remote cover. */
    bytes: ByteArray? = null,
) {
    val bitmap = rememberBitmap(coverPath) ?: rememberBitmap(bytes)
    val shape = RoundedCornerShape(cornerRadius.dp)
    Box(modifier = modifier.clip(shape).background(LocalEstanteColors.current.card)) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            val (start, end) = Covers.gradientHex(title)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Brush.linearGradient(listOf(start.toColor(), end.toColor()))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = Covers.monogram(title),
                    color = Color.White.copy(alpha = 0.92f),
                    fontFamily = InterFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 22.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * A cover the app has to fetch, such as a search result's artwork on the mirror.
 *
 * The tonal fallback shows while the bytes are on their way, so a slow mirror
 * never leaves a hole in the grid, and a cover that cannot be had leaves the
 * fallback in place.
 */
@Composable
fun RemoteCover(
    url: String,
    title: String,
    load: suspend (String) -> ByteArray?,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 10,
) {
    val bytes by produceState<ByteArray?>(initialValue = null, key1 = url) {
        value = if (url.isBlank()) null else load(url)
    }
    CoverArt(
        title = title,
        coverPath = null,
        modifier = modifier,
        cornerRadius = cornerRadius,
        bytes = bytes,
    )
}

/** The cover for a recommended title, which the mirror has to be asked about. */
@Composable
fun RecommendedCover(
    book: dev.estante.core.zlib.SearchBook,
    load: suspend (dev.estante.core.zlib.SearchBook) -> ByteArray?,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 10,
) {
    val key = "${book.title}|${book.author}"
    val bytes by produceState<ByteArray?>(initialValue = null, key1 = key) {
        value = load(book)
    }
    CoverArt(
        title = book.title,
        coverPath = null,
        modifier = modifier,
        cornerRadius = cornerRadius,
        bytes = bytes,
    )
}

/**
 * The busy state for work the user has to wait for, such as opening a book.
 *
 * The scrim swallows every touch, so nothing behind it can be tapped while the
 * app is working: no second book, no tab change, no card menu.
 */
@Composable
fun LoadingOverlay(
    visible: Boolean,
    message: String,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val colors = LocalEstanteColors.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            }
            .testTag("loading-overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surface)
                .padding(horizontal = 28.dp, vertical = 22.dp)
                .testTag("loading-card"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CircularProgressIndicator(
                color = colors.accent,
                strokeWidth = 3.dp,
                modifier = Modifier.size(34.dp).testTag("loading-spinner"),
            )
            Text(message, color = colors.textPrimary, fontSize = 13.sp)
        }
    }
}

/**
 * A placeholder block with a sweeping highlight, for content that is on its way.
 *
 * It uses the theme's own tones so a skeleton never looks like a broken card, and
 * the sweep is a plain animation rather than a library, so it costs nothing.
 */
@Composable
fun SkeletonBlock(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 6,
    shape: Shape = RoundedCornerShape(cornerRadius.dp),
) {
    val colors = LocalEstanteColors.current
    val transition = rememberInfiniteTransition(label = "skeleton")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_100),
            repeatMode = RepeatMode.Restart,
        ),
        label = "skeleton-sweep",
    )
    val base = colors.neutral
    val highlight = colors.surface
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(base, highlight, base),
                    start = Offset(x = -400f + phase * 900f, y = 0f),
                    end = Offset(x = 0f + phase * 900f, y = 0f),
                ),
            ),
    )
}

/** The result rows a search will fill in, so the wait has a shape. */
@Composable
fun SearchSkeletons(
    rows: Int = 6,
    modifier: Modifier = Modifier,
) {
    val colors = LocalEstanteColors.current
    Column(
        modifier = modifier.fillMaxWidth().testTag("search-skeletons"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(rows) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SkeletonBlock(Modifier.size(width = 44.dp, height = 64.dp), cornerRadius = 8)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBlock(Modifier.fillMaxWidth(0.72f).height(14.dp))
                    SkeletonBlock(Modifier.fillMaxWidth(0.45f).height(11.dp))
                    SkeletonBlock(Modifier.fillMaxWidth(0.30f).height(10.dp))
                }
                Spacer(Modifier.size(64.dp, 32.dp).clip(RoundedCornerShape(8.dp)).background(colors.neutral))
            }
        }
    }
}

/** The narrowest a segment may get before the control wraps onto another line. */
const val SEGMENT_MIN_WIDTH_DP: Int = 46

/** A segmented control, matching the desktop's shelf and settings pickers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentedRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val colors = LocalEstanteColors.current
    val fontScale = LocalDensity.current.fontScale
    // Options share the width evenly while their labels fit. Seven file types on
    // a small phone, or any picker at a doubled font size, would otherwise
    // ellipsize every label, so there the pills wrap onto extra lines instead of
    // scrolling out of the window.
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.neutral)
            .padding(2.dp),
    ) {
        val wraps = maxWidth < SEGMENT_MIN_WIDTH_DP.dp * fontScale * options.size
        val segment = @Composable { index: Int, option: String, segmentModifier: Modifier ->
            SegmentPill(
                label = option,
                active = index == selectedIndex,
                colors = colors,
                modifier = segmentModifier,
                onClick = { onSelect(index) },
            )
        }
        if (wraps) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEachIndexed { index, option -> segment(index, option, Modifier) }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEachIndexed { index, option ->
                    segment(index, option, Modifier.weight(1f))
                }
            }
        }
    }
}

/** One option in a [SegmentedRow]. */
@Composable
private fun SegmentPill(
    label: String,
    active: Boolean,
    colors: EstanteColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            // A minimum rather than a fixed height: the pill grows with the
            // system font size instead of clipping its label.
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) colors.surface else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { selected = active }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) colors.textPrimary else colors.textSecondary,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A count pill used on shelf filters. */
@Composable
fun CountPill(count: Int, active: Boolean) {
    val colors = LocalEstanteColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) colors.neutral else colors.neutral.copy(alpha = 0.7f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(
            text = count.toString(),
            fontSize = 11.sp,
            color = if (active) colors.textPrimary else colors.textSecondary,
        )
    }
}

@Composable
fun ShelfChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalEstanteColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) colors.textPrimary else colors.neutral)
            .border(1.dp, if (selected) Color.Transparent else colors.border, RoundedCornerShape(999.dp))
            .clickable(role = Role.Tab) { onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.background else colors.textPrimary,
        )
        if (count > 0) {
            Text(
                text = count.toString(),
                fontSize = 11.sp,
                color = if (selected) colors.background.copy(alpha = 0.8f) else colors.textSecondary,
            )
        }
    }
}

/** A thin reading-progress bar. */
@Composable
fun ProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Int = 3,
    fillColor: Color? = null,
    trackColor: Color? = null,
) {
    val colors = LocalEstanteColors.current
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(height.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(trackColor ?: colors.neutral),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(height.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(fillColor ?: colors.accent),
        )
    }
}

/** A format badge, e.g. EPUB. */
@Composable
fun FormatPill(format: String) {
    if (format.isBlank()) return
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = format, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SectionHeading(title: String, count: Int?) {
    val colors = LocalEstanteColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = colors.textPrimary)
        if (count != null) {
            Text(count.toString(), fontSize = 12.sp, color = colors.textSecondary)
        }
    }
}

@Composable
fun DividerLine(modifier: Modifier = Modifier) {
    val colors = LocalEstanteColors.current
    Box(modifier.fillMaxWidth().height(1.dp).background(colors.border))
}

@Composable
fun Spacer(width: Int = 0, height: Int = 0) {
    if (width > 0) Box(Modifier.size(width.dp, 1.dp)) else Box(Modifier.size(1.dp, height.dp))
}

@Composable
fun IconPlaceholder(size: Int = 16) {
    Box(Modifier.size(size.dp))
}
