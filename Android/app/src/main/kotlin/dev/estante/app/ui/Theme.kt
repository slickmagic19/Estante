package dev.estante.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.estante.app.R
import dev.estante.core.config.AppTheme
import dev.estante.core.config.ReaderTheme
import dev.estante.core.theme.Palette
import dev.estante.core.theme.ReaderPalette
import dev.estante.core.theme.Rgba

/** The reading serif the desktop app embeds. */
val LoraFamily = FontFamily(Font(R.font.lora, FontWeight.Normal))
val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)
val MonoFamily = FontFamily.Monospace

fun String.toColor(): Color {
    val rgba = Rgba.parse(this)
    return Color(rgba.r / 255f, rgba.g / 255f, rgba.b / 255f, rgba.a)
}

@Immutable
data class EstanteColors(
    val background: Color,
    val surface: Color,
    val card: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textDisabled: Color,
    val border: Color,
    val borderEmphasized: Color,
    val track: Color,
    val accent: Color,
    val onAccent: Color,
    val accentMuted: Color,
    val neutral: Color,
    val error: Color,
    val errorMuted: Color,
    val textError: Color,
    val success: Color,
    val textSuccess: Color,
    val textWarning: Color,
    val isDark: Boolean,
) {
    companion object {
        fun from(palette: Palette, dark: Boolean) = EstanteColors(
            background = palette.backgroundBody.toColor(),
            surface = palette.backgroundSurface.toColor(),
            card = palette.backgroundCard.toColor(),
            textPrimary = palette.textPrimary.toColor(),
            textSecondary = palette.textSecondary.toColor(),
            textDisabled = palette.textDisabled.toColor(),
            border = palette.border.toColor(),
            borderEmphasized = palette.borderEmphasized.toColor(),
            track = palette.track.toColor(),
            accent = palette.accent.toColor(),
            onAccent = palette.onAccent.toColor(),
            accentMuted = palette.accentMuted.toColor(),
            neutral = palette.neutral.toColor(),
            error = palette.error.toColor(),
            errorMuted = palette.errorMuted.toColor(),
            textError = palette.textError.toColor(),
            success = palette.success.toColor(),
            textSuccess = palette.textSuccess.toColor(),
            textWarning = palette.textWarning.toColor(),
            isDark = dark,
        )
    }
}

/** The reader's own palette, so a page can be sepia while the app stays dark. */
@Immutable
data class ReaderColors(
    val background: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val surface: Color,
    val accent: Color,
    val onAccent: Color,
    val hover: Color,
    val current: Color,
) {
    companion object {
        fun forTheme(theme: ReaderTheme): ReaderColors {
            val palette = when (theme) {
                ReaderTheme.Sepia -> ReaderPalette.Sepia
                ReaderTheme.Light -> ReaderPalette.Light
                ReaderTheme.Dark -> ReaderPalette.Dark
            }
            return ReaderColors(
                background = palette.background.toColor(),
                text = palette.text.toColor(),
                muted = palette.muted.toColor(),
                border = palette.border.toColor(),
                surface = palette.surface.toColor(),
                accent = palette.accent.toColor(),
                onAccent = palette.onAccent.toColor(),
                hover = palette.hover.toColor(),
                current = palette.current.toColor(),
            )
        }
    }
}

val LocalEstanteColors = staticCompositionLocalOf {
    EstanteColors.from(Palette.Dark, dark = true)
}

val EstanteTypography = Typography(
    headlineLarge = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 29.sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = InterFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
)

@Composable
fun EstanteTheme(theme: AppTheme, content: @Composable () -> Unit) {
    val dark = theme == AppTheme.Dark
    val colors = remember(theme) {
        EstanteColors.from(if (dark) Palette.Dark else Palette.Light, dark)
    }
    val scheme = remember(theme) {
        if (dark) {
            darkColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.background,
                onBackground = colors.textPrimary,
                surface = colors.surface,
                onSurface = colors.textPrimary,
                surfaceVariant = colors.card,
                onSurfaceVariant = colors.textSecondary,
                outline = colors.borderEmphasized,
                error = colors.textError,
            )
        } else {
            lightColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.background,
                onBackground = colors.textPrimary,
                surface = colors.surface,
                onSurface = colors.textPrimary,
                surfaceVariant = colors.card,
                onSurfaceVariant = colors.textSecondary,
                outline = colors.borderEmphasized,
                error = colors.textError,
            )
        }
    }
    CompositionLocalProvider(LocalEstanteColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = EstanteTypography, content = content)
    }
}
