package dev.estante.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How far a PDF page can be magnified. */
const val PDF_MIN_ZOOM: Float = 1f
const val PDF_MAX_ZOOM: Float = 8f

/** The step the zoom buttons take. */
const val PDF_ZOOM_STEP: Float = 1.5f

/** Where a double tap lands when the page is at its resting zoom. */
const val PDF_DOUBLE_TAP_ZOOM: Float = 2.5f

/** The zoom after one gesture or button press, kept inside the readable range. */
fun nextZoom(current: Float, factor: Float): Float =
    (current * factor).coerceIn(PDF_MIN_ZOOM, PDF_MAX_ZOOM)

/**
 * Keep a zoomed page inside its viewport.
 *
 * The page is drawn with `ContentScale.Fit`, so at rest it is centred with a
 * margin; once it is larger than the viewport the pan is bounded so no edge of
 * the page can be dragged past the edge of the screen.
 */
fun clampPdfOffset(offset: Offset, scale: Float, viewport: IntSize, imageAspect: Float): Offset {
    if (viewport.width <= 0 || viewport.height <= 0 || imageAspect <= 0f) return Offset.Zero
    val width = viewport.width.toFloat()
    val height = viewport.height.toFloat()
    val displayWidth = min(width, height * imageAspect)
    val displayHeight = displayWidth / imageAspect
    val maxX = max(0f, (displayWidth * scale - width) / 2f)
    val maxY = max(0f, (displayHeight * scale - height) / 2f)
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

/**
 * The offset that keeps the point under [focus] still while the zoom changes
 * from [fromScale] to [toScale].
 */
fun zoomAround(
    offset: Offset,
    fromScale: Float,
    toScale: Float,
    focus: Offset,
    viewport: IntSize,
    imageAspect: Float,
): Offset {
    if (fromScale <= 0f) return clampPdfOffset(offset, toScale, viewport, imageAspect)
    val center = Offset(viewport.width / 2f, viewport.height / 2f)
    val delta = focus - center
    val ratio = toScale / fromScale
    return clampPdfOffset((offset - delta) * ratio + delta, toScale, viewport, imageAspect)
}

/**
 * A PDF page you can actually read: pinch to zoom, drag to move around the page,
 * double tap to jump in and back out, and buttons for anyone who would rather
 * not pinch.
 */
@Composable
fun PdfPageViewer(
    bytes: ByteArray,
    pageIndex: Int,
    colors: ReaderColors,
    modifier: Modifier = Modifier,
) {
    val bitmap = rememberBitmap(bytes)
    if (bitmap == null) {
        Text(
            "Page ${pageIndex + 1} could not be drawn.",
            fontSize = 14.sp,
            color = colors.muted,
            modifier = Modifier.padding(24.dp),
        )
        return
    }
    PdfPageViewer(bitmap = bitmap, pageIndex = pageIndex, colors = colors, modifier = modifier)
}

/** The viewer over an already-decoded page, so tests need no image decoder. */
@Composable
internal fun PdfPageViewer(
    bitmap: ImageBitmap,
    pageIndex: Int,
    colors: ReaderColors,
    modifier: Modifier = Modifier,
) {
    val aspect = if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else 1f
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(pageIndex) { mutableFloatStateOf(PDF_MIN_ZOOM) }
    var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }

    fun setScale(target: Float, focus: Offset) {
        val next = target.coerceIn(PDF_MIN_ZOOM, PDF_MAX_ZOOM)
        offset = zoomAround(offset, scale, next, focus, viewport, aspect)
        scale = next
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("pdf-page")
            .onSizeChanged { viewport = it }
            .pointerInput(pageIndex, viewport) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val shouldZoom = zoom != 1f
                        val shouldPan = scale > PDF_MIN_ZOOM && pan != Offset.Zero
                        if (shouldZoom || shouldPan) {
                            val focus = event.changes.firstOrNull()?.position ?: Offset.Zero
                            if (shouldZoom) {
                                setScale(scale * zoom, focus)
                            }
                            if (shouldPan) {
                                offset = clampPdfOffset(offset + pan, scale, viewport, aspect)
                            }
                            event.changes.forEach { change: PointerInputChange ->
                                if (change.pressed) change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(pageIndex, viewport) {
                detectTapGestures(
                    onDoubleTap = { position ->
                        setScale(
                            if (scale > PDF_MIN_ZOOM + 0.01f) PDF_MIN_ZOOM else PDF_DOUBLE_TAP_ZOOM,
                            position,
                        )
                    },
                )
            },
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = "Page ${pageIndex + 1}",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )

        if (scale > PDF_MIN_ZOOM + 0.01f) {
            Text(
                text = "${(scale * 100).roundToInt()}% · double tap to fit",
                fontSize = 11.sp,
                color = colors.muted,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.background.copy(alpha = 0.82f))
                    .padding(horizontal = 10.dp, vertical = 3.dp)
                    .testTag("pdf-zoom-label"),
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(colors.surface.copy(alpha = 0.94f))
                .border(1.dp, colors.border, RoundedCornerShape(999.dp))
                .padding(2.dp)
                .testTag("pdf-zoom-controls"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ZoomButton(
                label = "−",
                description = "Zoom out",
                colors = colors,
                enabled = scale > PDF_MIN_ZOOM + 0.01f,
                tag = "pdf-zoom-out",
            ) {
                setScale(scale / PDF_ZOOM_STEP, Offset(viewport.width / 2f, viewport.height / 2f))
            }
            Box(
                modifier = Modifier
                    .widthIn(min = 46.dp)
                    .size(width = 46.dp, height = 32.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(role = Role.Button) {
                        offset = Offset.Zero
                        scale = PDF_MIN_ZOOM
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${(scale * 100).roundToInt()}%",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                )
            }
            ZoomButton(
                label = "+",
                description = "Zoom in",
                colors = colors,
                enabled = scale < PDF_MAX_ZOOM - 0.01f,
                tag = "pdf-zoom-in",
            ) {
                setScale(scale * PDF_ZOOM_STEP, Offset(viewport.width / 2f, viewport.height / 2f))
            }
        }
    }
}

@Composable
private fun ZoomButton(
    label: String,
    description: String,
    colors: ReaderColors,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (enabled) Color.Transparent else colors.border.copy(alpha = 0.25f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) colors.text else colors.muted.copy(alpha = 0.5f),
        )
    }
}
