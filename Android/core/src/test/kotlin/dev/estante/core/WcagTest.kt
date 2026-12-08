package dev.estante.core

import dev.estante.core.theme.Contrast
import dev.estante.core.theme.Palette
import dev.estante.core.theme.ReaderPalette
import dev.estante.core.theme.Rgba
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * WCAG 2.2 AA guards on the real palette.
 *
 * The Android UI draws from these same tokens, so the palette cannot drift away
 * from the accessible values without a test failing.
 */
class WcagTest {

    private fun assertText(name: String, foreground: String, background: String) {
        val ratio = Contrast.ratio(foreground, background)
        assertTrue(ratio >= 4.5, "$name: $foreground on $background is $ratio:1, needs 4.5:1")
    }

    private fun assertUi(name: String, foreground: String, background: String) {
        val ratio = Contrast.ratio(foreground, background)
        assertTrue(ratio >= 3.0, "$name: contrast $ratio:1, needs 3:1 for non-text UI")
    }

    private fun assertTextOverLayer(name: String, foreground: String, layer: String, base: String) {
        val ratio = Contrast.ratioOverLayer(foreground, layer, base)
        assertTrue(ratio >= 4.5, "$name: text on $layer over $base is $ratio:1, needs 4.5:1")
    }

    private fun checkAppPalette(name: String, palette: Palette) {
        for (background in listOf(palette.backgroundBody, palette.backgroundSurface)) {
            assertText("$name primary text", palette.textPrimary, background)
            assertText("$name secondary text", palette.textSecondary, background)
        }
        assertText("$name primary button label", palette.onAccent, palette.accent)
        assertText("$name error text", palette.textError, palette.backgroundSurface)
        assertTextOverLayer(
            "$name error text on the error banner",
            palette.textError,
            palette.errorMuted,
            palette.backgroundSurface,
        )
        assertTextOverLayer(
            "$name primary text on a selected row",
            palette.textPrimary,
            palette.neutral,
            palette.backgroundBody,
        )
        assertTextOverLayer(
            "$name secondary text on a selected row",
            palette.textSecondary,
            palette.neutral,
            palette.backgroundBody,
        )
        assertUi("$name focus ring on the page", palette.accent, palette.backgroundBody)
        assertUi("$name focus ring on a card", palette.accent, palette.backgroundSurface)
        assertUi("$name progress fill against the track", palette.accent, palette.track)
    }

    private fun checkReaderPalette(name: String, palette: ReaderPalette) {
        for (background in listOf(palette.background, palette.surface)) {
            assertText("$name body text", palette.text, background)
            assertText("$name secondary text", palette.muted, background)
        }
        assertUi("$name accent against the page", palette.accent, palette.background)
        val current = Rgba.parse(palette.current).over(Rgba.parse(palette.background))
        val ratio = Contrast.ratio(Rgba.parse(palette.text), current)
        assertTrue(ratio >= 4.5, "$name text on the current chapter row is $ratio:1")
        assertText("$name button label", palette.onAccent, palette.accent)
    }

    @Test
    fun `the light app palette passes AA`() {
        checkAppPalette("light", Palette.Light)
    }

    @Test
    fun `the dark app palette passes AA`() {
        checkAppPalette("dark", Palette.Dark)
    }

    @Test
    fun `every reader page theme passes AA`() {
        checkReaderPalette("sepia", ReaderPalette.Sepia)
        checkReaderPalette("light", ReaderPalette.Light)
        checkReaderPalette("dark", ReaderPalette.Dark)
    }

    @Test
    fun `contrast maths matches the WCAG reference values`() {
        // Black on white is 21:1, and a colour against itself is 1:1.
        assertTrue(Contrast.ratio("#000000", "#ffffff") > 20.9)
        assertTrue(Contrast.ratio("#ffffff", "#ffffff") < 1.01)
        // The 4.5 boundary: #767676 on white is the classic AA edge.
        assertTrue(Contrast.ratio("#767676", "#ffffff") > 4.5)
        assertTrue(Contrast.ratio("#777777", "#ffffff") < 4.7)
    }

    @Test
    fun `a nearly invisible layer still measures against the composited colour`() {
        val ratio = Contrast.ratioOverLayer("#000000", "rgba(0, 0, 0, 0.9)", "#ffffff")
        assertTrue(ratio < 2.0)
    }
}
