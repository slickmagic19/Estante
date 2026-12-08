package dev.estante.core.theme

/**
 * One colour per UI token, in hex or `rgba(...)` form.
 *
 * These are the desktop palette's tokens, carried over unchanged so the Android
 * app looks like the same product and so the WCAG checks guard one set of
 * values instead of two.
 */
data class Palette(
    val accent: String,
    val accentHover: String,
    val accentMuted: String,
    val onAccent: String,
    val neutral: String,
    val backgroundSurface: String,
    val backgroundBody: String,
    val backgroundCard: String,
    val overlayHover: String,
    val overlayPressed: String,
    val textPrimary: String,
    val textSecondary: String,
    val textDisabled: String,
    val iconSecondary: String,
    val border: String,
    val borderEmphasized: String,
    val track: String,
    val error: String,
    val errorMuted: String,
    val textError: String,
    val success: String,
    val textSuccess: String,
    val warning: String,
    val textWarning: String,
) {
    companion object {
        val Light = Palette(
            accent = "#1b1b1b",
            accentHover = "#000000",
            accentMuted = "#d4d4d4",
            onAccent = "#ffffff",
            neutral = "rgba(0, 0, 0, 0.06)",
            backgroundSurface = "#ffffff",
            backgroundBody = "#f1f1f1",
            backgroundCard = "#ffffff",
            overlayHover = "rgba(0, 0, 0, 0.05)",
            overlayPressed = "rgba(0, 0, 0, 0.10)",
            textPrimary = "#1b1b1b",
            textSecondary = "#474747",
            textDisabled = "#919191",
            iconSecondary = "#6a6a6a",
            border = "rgba(0, 0, 0, 0.08)",
            borderEmphasized = "#d4d4d4",
            track = "#ccd3db",
            error = "#c9303a",
            errorMuted = "#ffc4be",
            textError = "#ad1d25",
            success = "#198100",
            textSuccess = "#2f7d33",
            warning = "#ffce2f",
            textWarning = "#836700",
        )

        val Dark = Palette(
            accent = "#f1f1f1",
            accentHover = "#e2e2e2",
            accentMuted = "#474747",
            onAccent = "#111111",
            neutral = "rgba(255, 255, 255, 0.10)",
            backgroundSurface = "#262626",
            backgroundBody = "#1b1b1b",
            backgroundCard = "#1b1b1b",
            overlayHover = "rgba(255, 255, 255, 0.05)",
            overlayPressed = "rgba(255, 255, 255, 0.10)",
            textPrimary = "#f1f1f1",
            textSecondary = "#9e9e9e",
            textDisabled = "#525252",
            iconSecondary = "#9e9e9e",
            border = "rgba(255, 255, 255, 0.10)",
            borderEmphasized = "#525252",
            track = "#5a5e66",
            error = "#ff705d",
            errorMuted = "rgba(255, 152, 144, 0.24)",
            textError = "#ffaea7",
            success = "#64af4c",
            textSuccess = "#90ca90",
            warning = "#ffce2f",
            textWarning = "#eec448",
        )
    }
}

/** The three page themes the reader offers, with their own surfaces. */
data class ReaderPalette(
    val background: String,
    val text: String,
    val muted: String,
    val border: String,
    val surface: String,
    val accent: String,
    val onAccent: String,
    val hover: String,
    val current: String,
) {
    companion object {
        val Light = ReaderPalette(
            background = "#ffffff",
            text = "#111111",
            muted = "#525252",
            border = "#e2e2e2",
            surface = "#ffffff",
            accent = "#1b1b1b",
            onAccent = "#ffffff",
            hover = "rgba(0, 0, 0, 0.05)",
            current = "rgba(0, 0, 0, 0.06)",
        )

        val Sepia = ReaderPalette(
            background = "#f6f1e6",
            text = "#1b1b1b",
            muted = "#5c5549",
            border = "#e3dccd",
            surface = "#fbf7ee",
            accent = "#1b1b1b",
            onAccent = "#ffffff",
            hover = "rgba(27, 27, 27, 0.05)",
            current = "rgba(27, 27, 27, 0.07)",
        )

        val Dark = ReaderPalette(
            background = "#111111",
            text = "#e2e2e2",
            muted = "#9e9e9e",
            border = "#2a2a2a",
            surface = "#1b1b1b",
            accent = "#f1f1f1",
            onAccent = "#111111",
            hover = "rgba(255, 255, 255, 0.06)",
            current = "rgba(255, 255, 255, 0.08)",
        )
    }
}
