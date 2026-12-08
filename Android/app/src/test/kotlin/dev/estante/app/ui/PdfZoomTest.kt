package dev.estante.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The zoom maths behind the PDF viewer, checked without a screen. */
class PdfZoomTest {

    private val viewport = IntSize(1000, 2000)
    private val portraitPage = 0.6f // width / height

    @Test
    fun `a page that fits inside the viewport cannot be panned`() {
        val offset = clampPdfOffset(Offset(500f, 500f), 1f, viewport, portraitPage)
        assertEquals(Offset.Zero, offset)
    }

    @Test
    fun `panning stops at the edge of the page`() {
        // A portrait page fitted to 1000x2000 is 1000 wide and ~1667 tall.
        val atTwoTimes = clampPdfOffset(Offset(10_000f, 10_000f), 2f, viewport, portraitPage)
        assertEquals(500f, atTwoTimes.x, 0.01f) // (1000 * 2 - 1000) / 2
        assertEquals(666.67f, atTwoTimes.y, 1f) // (1667 * 2 - 2000) / 2
        val otherWay = clampPdfOffset(Offset(-10_000f, -10_000f), 2f, viewport, portraitPage)
        assertEquals(-500f, otherWay.x, 0.01f)
        assertEquals(-666.67f, otherWay.y, 1f)
    }

    @Test
    fun `a landscape page is limited by its own aspect`() {
        val landscape = 1.5f
        // Fit uses the shorter side first: the page becomes 1000x667, so at rest
        // it is exactly as wide as the viewport and cannot move at all.
        assertEquals(Offset.Zero, clampPdfOffset(Offset(10_000f, 10_000f), 1f, viewport, landscape))

        // Zoomed in, the page may move horizontally up to its own edge.
        val atTwoTimes = clampPdfOffset(Offset(10_000f, 10_000f), 2f, viewport, landscape)
        assertEquals(500f, atTwoTimes.x, 0.01f)
        assertEquals(0f, atTwoTimes.y, 0.01f) // 1333 tall: still shorter than the viewport
    }

    @Test
    fun `zooming around a point keeps that point under the finger`() {
        val focus = Offset(250f, 500f)
        val offset = zoomAround(Offset.Zero, 1f, 2f, focus, viewport, portraitPage)
        // Doubling the zoom around that point moves the page by exactly the
        // distance from the centre to the point.
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        assertEquals(-(focus.x - center.x), offset.x, 0.01f)
        assertEquals(-(focus.y - center.y), offset.y, 0.01f)
    }

    @Test
    fun `zooming back out returns the page to the middle`() {
        var offset = Offset.Zero
        offset = zoomAround(offset, 1f, 4f, Offset(900f, 1900f), viewport, portraitPage)
        assertTrue(offset != Offset.Zero)
        offset = zoomAround(offset, 4f, 1f, Offset(900f, 1900f), viewport, portraitPage)
        assertEquals(Offset.Zero, offset)
    }

    @Test
    fun `an empty viewport is harmless`() {
        assertEquals(Offset.Zero, clampPdfOffset(Offset(10f, 10f), 3f, IntSize.Zero, 0.6f))
        assertEquals(Offset.Zero, clampPdfOffset(Offset(10f, 10f), 3f, viewport, 0f))
    }

    @Test
    fun `the zoom range is sensible`() {
        assertTrue(PDF_MIN_ZOOM == 1f)
        assertTrue(PDF_MAX_ZOOM > PDF_DOUBLE_TAP_ZOOM)
        assertTrue(PDF_ZOOM_STEP > 1f)
    }
}
