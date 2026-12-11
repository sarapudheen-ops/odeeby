package com.odeeby.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Odeeby's design tokens.
 *
 * The app is used in a garage, often at dusk, on a phone propped against a
 * windscreen. That drives three rules: a near-black canvas so the screen does
 * not wash out the view, one accent (ice blue) reserved for what can be
 * tapped, and status colour that always means the same thing — green ok,
 * amber attention, red fault — never decoration.
 */

/** Colours that are not part of the Material scheme but are part of the language. */
data class OdeebyColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val outline: Color,
    val outlineSoft: Color,
    val text: Color,
    val dim: Color,
    val faint: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val ok: Color,
    val okContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val neutralContainer: Color,
)

/** The instrument-panel palette the screens are drawn for. */
val OdeebyDarkColors = OdeebyColors(
    background = Color(0xFF070B0E),
    surface = Color(0xFF0F161B),
    surfaceRaised = Color(0xFF161F26),
    outline = Color(0xFF243139),
    outlineSoft = Color(0xFF17222A),
    text = Color(0xFFE8EFF4),
    dim = Color(0xFF9FB0BC),
    faint = Color(0xFF78899A),
    primary = Color(0xFF5CCFE6),
    onPrimary = Color(0xFF04222B),
    primaryContainer = Color(0xFF0D2831),
    onPrimaryContainer = Color(0xFFBFE9F4),
    ok = Color(0xFF54D98C),
    okContainer = Color(0xFF11281C),
    warn = Color(0xFFF5B556),
    warnContainer = Color(0xFF2A2010),
    danger = Color(0xFFFF6B6B),
    dangerContainer = Color(0xFF2A1417),
    neutralContainer = Color(0xFF161F26),
)

/** The same language on paper: daylight, still calm, still no decoration. */
val OdeebyLightColors = OdeebyColors(
    background = Color(0xFFF2F6F8),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFE9F0F4),
    outline = Color(0xFFD3DFE6),
    outlineSoft = Color(0xFFE6EEF2),
    text = Color(0xFF0A1418),
    dim = Color(0xFF52646F),
    faint = Color(0xFF71838F),
    primary = Color(0xFF0A6E88),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6EEF5),
    onPrimaryContainer = Color(0xFF04404F),
    ok = Color(0xFF17784A),
    okContainer = Color(0xFFDCF4E6),
    warn = Color(0xFF8A5A00),
    warnContainer = Color(0xFFFFF0D2),
    danger = Color(0xFFB3261E),
    dangerContainer = Color(0xFFFBE3E1),
    neutralContainer = Color(0xFFE9F0F4),
)

private val DarkScheme = darkColorScheme(
    primary = OdeebyDarkColors.primary,
    onPrimary = OdeebyDarkColors.onPrimary,
    primaryContainer = OdeebyDarkColors.primaryContainer,
    onPrimaryContainer = OdeebyDarkColors.onPrimaryContainer,
    secondary = OdeebyDarkColors.dim,
    onSecondary = OdeebyDarkColors.background,
    background = OdeebyDarkColors.background,
    onBackground = OdeebyDarkColors.text,
    surface = OdeebyDarkColors.surface,
    onSurface = OdeebyDarkColors.text,
    surfaceVariant = OdeebyDarkColors.surfaceRaised,
    onSurfaceVariant = OdeebyDarkColors.dim,
    outline = OdeebyDarkColors.outline,
    outlineVariant = OdeebyDarkColors.outlineSoft,
    error = OdeebyDarkColors.danger,
    onError = OdeebyDarkColors.background,
    errorContainer = OdeebyDarkColors.dangerContainer,
    onErrorContainer = OdeebyDarkColors.danger,
    // Material 3 1.3 surface roles, set explicitly so dividers and menus match.
    surfaceContainer = OdeebyDarkColors.surface,
    surfaceContainerHigh = OdeebyDarkColors.surfaceRaised,
    surfaceContainerHighest = OdeebyDarkColors.surfaceRaised,
    surfaceDim = OdeebyDarkColors.background,
    surfaceBright = OdeebyDarkColors.surfaceRaised,
)

private val LightScheme = lightColorScheme(
    primary = OdeebyLightColors.primary,
    onPrimary = OdeebyLightColors.onPrimary,
    primaryContainer = OdeebyLightColors.primaryContainer,
    onPrimaryContainer = OdeebyLightColors.onPrimaryContainer,
    secondary = OdeebyLightColors.dim,
    onSecondary = OdeebyLightColors.surface,
    background = OdeebyLightColors.background,
    onBackground = OdeebyLightColors.text,
    surface = OdeebyLightColors.surface,
    onSurface = OdeebyLightColors.text,
    surfaceVariant = OdeebyLightColors.surfaceRaised,
    onSurfaceVariant = OdeebyLightColors.dim,
    outline = OdeebyLightColors.outline,
    outlineVariant = OdeebyLightColors.outlineSoft,
    error = OdeebyLightColors.danger,
    onError = OdeebyLightColors.onPrimary,
    errorContainer = OdeebyLightColors.dangerContainer,
    onErrorContainer = OdeebyLightColors.danger,
    surfaceContainer = OdeebyLightColors.surface,
    surfaceContainerHigh = OdeebyLightColors.surfaceRaised,
    surfaceContainerHighest = OdeebyLightColors.surfaceRaised,
    surfaceDim = OdeebyLightColors.surfaceRaised,
    surfaceBright = OdeebyLightColors.surface,
)

/** Spacing scale. Every gap in the app is one of these. */
object Space {
    val hair = 2.dp
    val tight = 4.dp
    val snug = 8.dp
    val card = 12.dp
    val body = 16.dp
    val block = 20.dp
    val section = 28.dp
    val gutter = 20.dp
}

/** Corner radii. Cards are soft, controls are pills. */
object Corners {
    val card = 20.dp
    val inner = 14.dp
    val pill = 100.dp
}

/**
 * Type scale.
 *
 * Numbers that can change (rpm, volts, codes) use tabular figures so they do
 * not jitter while polling, and every numeric value is monospaced where it
 * represents a machine string rather than prose.
 */
object OdeebyType {
    val wordmark = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.4.sp,
    )
    val screenTitle = TextStyle(
        fontSize = 27.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    )
    val hero = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
    )
    val cardTitle = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val sectionLabel = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
    )
    val body = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    )
    val caption = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    )
    val micro = TextStyle(
        fontSize = 10.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.Medium,
    )
    val value = TextStyle(
        fontSize = 21.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )
    val gaugeValue = TextStyle(
        fontSize = 30.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 17.sp,
    )
    val monoSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 10.5.sp,
        lineHeight = 16.sp,
    )
    val button = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.1.sp,
    )
}

private val OdeebyTypography = Typography().let { base ->
    base.copy(
        headlineLarge = OdeebyType.screenTitle,
        headlineMedium = OdeebyType.hero,
        titleLarge = OdeebyType.cardTitle.copy(fontSize = 18.sp),
        titleMedium = OdeebyType.cardTitle,
        titleSmall = OdeebyType.cardTitle.copy(fontSize = 13.5.sp),
        bodyLarge = OdeebyType.body.copy(fontSize = 15.sp),
        bodyMedium = OdeebyType.body,
        bodySmall = OdeebyType.caption,
        labelLarge = OdeebyType.button,
        labelMedium = OdeebyType.micro,
        labelSmall = OdeebyType.micro,
    )
}

/** Makes the token set available to every composable without threading it down. */
val LocalOdeeby = staticCompositionLocalOf { OdeebyDarkColors }

/** Convenience accessor: [Odeeby.colors] inside any composable. */
object Odeeby {
    val colors: OdeebyColors
        @Composable get() = LocalOdeeby.current
}

@Composable
fun OdeebyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val tokens = if (darkTheme) OdeebyDarkColors else OdeebyLightColors
    CompositionLocalProvider(LocalOdeeby provides tokens) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = OdeebyTypography,
            content = content,
        )
    }
}
