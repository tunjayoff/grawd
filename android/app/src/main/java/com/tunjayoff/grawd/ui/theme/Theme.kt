package com.tunjayoff.grawd.ui.theme

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ThemeMode

@Immutable
data class GrawdPalette(
    val isDark: Boolean,
    val chrome: Color,
    val canvas: Color,
    val surface: Color,
    val surfaceSubtle: Color,
    val pill: Color,
    val composerBg: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val emerald: Color,
    val amber: Color,
    val rose: Color,
    val userBubble: Color,
    val codeBg: Color,
    val inlineCodeBg: Color,
    val inlineCodeFg: Color,
    val diffAddBg: Color,
    val diffDelBg: Color,
)

internal val DarkPalette = GrawdPalette(
    isDark = true,
    chrome = Color(0xFF0E0E0F),
    canvas = Color(0xFF171718),
    surface = Color(0xFF1E1F22),
    surfaceSubtle = Color(0xFF25262A),
    pill = Color(0xFF232428),
    composerBg = Color(0xFA1B1C1F),
    border = Color(0xFF28292E),
    textPrimary = Color(0xFFEAE8E4),
    textSecondary = Color(0xFF96979E),
    textMuted = Color(0xFF676870),
    accent = Color(0xFF6C9BFF),
    accentSoft = Color(0x226C9BFF),
    emerald = Color(0xFF4ADE9B),
    amber = Color(0xFFF3B34C),
    rose = Color(0xFFF27D7D),
    userBubble = Color(0xFF26272B),
    codeBg = Color(0xFF121316),
    inlineCodeBg = Color(0xFF25272C),
    inlineCodeFg = Color(0xFF9AB8F8),
    diffAddBg = Color(0x224ADE9B),
    diffDelBg = Color(0x22F27D7D),
)

internal val LightPalette = GrawdPalette(
    isDark = false,
    chrome = Color(0xFFEFEFEB),
    canvas = Color(0xFFFAF9F7),
    surface = Color(0xFFF2F1EC),
    surfaceSubtle = Color(0xFFE8E7E1),
    pill = Color(0xFFE9E8E3),
    composerBg = Color(0xFAFAF9F7),
    border = Color(0xFFDFDED8),
    textPrimary = Color(0xFF1A1A1D),
    textSecondary = Color(0xFF5D5E66),
    textMuted = Color(0xFF8C8D96),
    accent = Color(0xFF3A6CE2),
    accentSoft = Color(0x1A3A6CE2),
    emerald = Color(0xFF158F62),
    amber = Color(0xFFC87D14),
    rose = Color(0xFFD14343),
    userBubble = Color(0xFFECEBE5),
    codeBg = Color(0xFFF2F2EE),
    inlineCodeBg = Color(0xFFEAECEF),
    inlineCodeFg = Color(0xFF335BB8),
    diffAddBg = Color(0x1C158F62),
    diffDelBg = Color(0x1CD14343),
)

val LocalGrawdPalette = staticCompositionLocalOf { DarkPalette }

private val GrawdTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.5.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

@Composable
fun GrawdTheme(
    themeMode: ThemeMode,
    language: AppLanguage = AppLanguage.SYSTEM,
    content: @Composable () -> Unit,
) {
    val strings = AppStrings.resolve(language)
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val palette = if (useDark) DarkPalette else LightPalette
    val window = LocalActivity.current?.window
    if (window != null) {
        // The theme of the app can differ from that of the system, which these icons follow by default
        SideEffect {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !useDark
                isAppearanceLightNavigationBars = !useDark
            }
        }
    }
    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = Color.White,
            background = palette.chrome,
            onBackground = palette.textPrimary,
            surface = palette.canvas,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            error = palette.rose,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = Color.White,
            background = palette.chrome,
            onBackground = palette.textPrimary,
            surface = palette.canvas,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            error = palette.rose,
        )
    }

    CompositionLocalProvider(
        LocalGrawdPalette provides palette,
        LocalStrings provides strings,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = GrawdTypography,
            content = content,
        )
    }
}
