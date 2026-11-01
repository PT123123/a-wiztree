package com.mediaguardian.core.designsystem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val DarkScheme = darkColorScheme(
    primary = Palette.Primary,
    onPrimary = Palette.SurfaceSunken,
    secondary = Palette.Secondary,
    onSecondary = Palette.SurfaceSunken,
    tertiary = Palette.Tertiary,
    background = Palette.SurfaceBottom,
    onBackground = Palette.OnSurface,
    surface = Palette.SurfaceTop,
    onSurface = Palette.OnSurface,
    surfaceVariant = Palette.SurfaceRaised,
    onSurfaceVariant = Palette.OnSurfaceMuted,
    error = Palette.Danger,
    onError = Color.White,
    outline = Palette.OnSurfaceFaint,
)

/**
 * Monospace is not decoration here: paths, byte counts and Hamming distances all need to line up
 * column-wise when the user is comparing sizes.
 */
private val GuardianTypography = Typography(
    headlineMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 24.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 16.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal, fontSize = 13.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 13.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 11.sp),
)

/**
 * Always dark. A storage inspector is read against a dense visualisation, and a light theme would
 * wash out the treemap ramp more than it helps.
 */
@Composable
fun MediaGuardianTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = GuardianTypography,
        shapes = GuardianShapes,
        content = { GradientBackground(content = content) },
    )
}

/**
 * The app-wide vertical gradient: theme-dark at the top, deep blue at the bottom. Applied once per
 * screen root so scrolling content stays legible over it.
 *
 * It also sets the ambient content color, which matters more than it looks: every screen's `Scaffold`
 * is transparent so this gradient shows through, and a transparent container gives Material no
 * `onSurface` to derive. Without the provider below, any `Text` that does not pass an explicit color
 * falls back to `LocalContentColor`'s own default — black — and disappears on the dark background.
 */
@Composable
fun GradientBackground(
    modifier: Modifier = Modifier,
    top: Color = Palette.SurfaceTop,
    bottom: Color = Palette.SurfaceBottom,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = listOf(top, bottom))),
    ) {
        CompositionLocalProvider(LocalContentColor provides Palette.OnSurface, content = content)
    }
}
