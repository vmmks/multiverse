package com.vmmks.multiverse.ui

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection

private val DarkColors = darkColorScheme(
    primary = Color(0xFFAFA9EC),
    onPrimary = Color(0xFF26215C),
    primaryContainer = Color(0xFF534AB7),
    onPrimaryContainer = Color(0xFFEEEDFE),
    secondary = Color(0xFFCECBF6),
    onSecondary = Color(0xFF26215C),
    secondaryContainer = Color(0xFF3C3489),
    onSecondaryContainer = Color(0xFFEEEDFE),
    tertiary = Color(0xFFF0997B),
    background = Color(0xFF120F24),
    onBackground = Color(0xFFECEAF6),
    surface = Color(0xFF120F24),
    onSurface = Color(0xFFECEAF6),
    surfaceVariant = Color(0xFF2A2547),
    onSurfaceVariant = Color(0xFFC9C5DD),
    surfaceContainerLowest = Color(0xFF0D0B1A),
    surfaceContainerLow = Color(0xFF1A1631),
    surfaceContainer = Color(0xFF1E1A38),
    surfaceContainerHigh = Color(0xFF252042),
    surfaceContainerHighest = Color(0xFF2C274C),
    outline = Color(0xFF6E6894),
    error = Color(0xFFF09595),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF534AB7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEEEDFE),
    onPrimaryContainer = Color(0xFF26215C),
    secondary = Color(0xFF7F77DD),
    secondaryContainer = Color(0xFFCECBF6),
    onSecondaryContainer = Color(0xFF26215C),
    tertiary = Color(0xFFD85A30),
    background = Color(0xFFFBFAFF),
    surface = Color(0xFFFBFAFF),
    surfaceContainerLow = Color(0xFFF4F2FD),
    surfaceContainer = Color(0xFFEFEDFA),
    surfaceContainerHigh = Color(0xFFE9E7F6),
    surfaceContainerHighest = Color(0xFFE3E0F3),
    error = Color(0xFFA32D2D),
)

/** Vazirmatn when the font files were bundled at build time; null otherwise. */
@SuppressLint("DiscouragedApi")
private fun vazirmatn(ctx: Context): FontFamily? {
    val regular = ctx.resources.getIdentifier("vazirmatn_regular", "font", ctx.packageName)
    val bold = ctx.resources.getIdentifier("vazirmatn_bold", "font", ctx.packageName)
    if (regular == 0) return null
    val fonts = mutableListOf(Font(regular, FontWeight.Normal))
    if (bold != 0) {
        fonts.add(Font(bold, FontWeight.Medium))
        fonts.add(Font(bold, FontWeight.SemiBold))
        fonts.add(Font(bold, FontWeight.Bold))
    }
    return FontFamily(fonts)
}

private fun Typography.withFont(f: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = f),
    displayMedium = displayMedium.copy(fontFamily = f),
    displaySmall = displaySmall.copy(fontFamily = f),
    headlineLarge = headlineLarge.copy(fontFamily = f),
    headlineMedium = headlineMedium.copy(fontFamily = f),
    headlineSmall = headlineSmall.copy(fontFamily = f),
    titleLarge = titleLarge.copy(fontFamily = f),
    titleMedium = titleMedium.copy(fontFamily = f),
    titleSmall = titleSmall.copy(fontFamily = f),
    bodyLarge = bodyLarge.copy(fontFamily = f),
    bodyMedium = bodyMedium.copy(fontFamily = f),
    bodySmall = bodySmall.copy(fontFamily = f),
    labelLarge = labelLarge.copy(fontFamily = f),
    labelMedium = labelMedium.copy(fontFamily = f),
    labelSmall = labelSmall.copy(fontFamily = f),
)

@Composable
fun MultiverseTheme(dark: Boolean, lang: String, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val strings = stringsFor(lang)
    val font = remember { vazirmatn(ctx) }
    val typography = remember(lang, font) {
        if (strings.rtl && font != null) Typography().withFont(font) else Typography()
    }
    CompositionLocalProvider(
        LocalStrings provides strings,
        LocalLayoutDirection provides if (strings.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        val scheme = if (dark) DarkColors else LightColors
        // Screens sit on a transparent background, so give text the theme color explicitly
        // (otherwise it falls back to black, unreadable in dark mode).
        MaterialTheme(colorScheme = scheme, typography = typography) {
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}
