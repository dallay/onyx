package com.dallay.onyx

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours of the launcher, named for the role they play rather than for their value.
 *
 * Every colour a component draws comes from here through [Onyx.colors]; a component never spells a
 * colour out, so a palette change is one edit and the two modes cannot drift apart. Each pair in
 * [OnyxDarkColors] and [OnyxLightColors] keeps a measured contrast ratio against the surfaces it is
 * drawn on (see the table in `design/README.md`).
 */
@Immutable
data class OnyxColors(
    /** The window behind the main area; what the launcher's right column sits on. */
    val window: Color,
    /** The vault sidebar; a step darker than [window] so the columns read apart without a shadow. */
    val sidebar: Color,
    /** The action surface and any other panel that must lift off [window]. */
    val surface: Color,
    /** A second panel step: the icon tile, the hovered action surface. */
    val surfaceMuted: Color,
    /** Body copy and anything the user reads first. */
    val textPrimary: Color,
    /** Supporting copy: descriptions, the path of a vault, pane labels. */
    val textSecondary: Color,
    /** The quietest copy: version, footer note, section headers. */
    val textTertiary: Color,
    /** Hairlines: panel outlines, dividers, the file-list chrome. */
    val border: Color,
    /** The outline of a hovered or focused panel edge, where [border] would vanish. */
    val borderStrong: Color,
    /** The background of a row under the pointer. */
    val hover: Color,
    /** The background of the selected row. */
    val selected: Color,
    /** The one accent: the primary action, the selected marker and the focus ring. */
    val accent: Color,
    /** The accent while the primary action is held down. */
    val accentPressed: Color,
    /** The label colour on top of [accent]. */
    val onAccent: Color,
    /** The ring drawn inside a keyboard-focused row. */
    val focusRing: Color,
    /** Text that reports a failure or an unavailable vault. */
    val dangerText: Color,
    /** The surface behind [dangerText]. */
    val dangerSurface: Color,
    /** Whether this is the dark palette; the theme needs it for the system default. */
    val isDark: Boolean,
)

/**
 * The dark palette: the one the app opens in.
 *
 * Neutral greys with a faint blue cast, one lavender accent, and no gradient or glow anywhere.
 * Contrast of every text token against every surface it is drawn on is at least 4.5:1.
 */
val OnyxDarkColors: OnyxColors = OnyxColors(
    window = Color(0xFF17181B),
    sidebar = Color(0xFF121316),
    surface = Color(0xFF1E2024),
    surfaceMuted = Color(0xFF23262B),
    textPrimary = Color(0xFFECEDEF),
    textSecondary = Color(0xFFA6ABB2),
    textTertiary = Color(0xFF8E939B),
    border = Color(0xFF2C2F34),
    borderStrong = Color(0xFF3A3E44),
    hover = Color(0xFF202226),
    selected = Color(0xFF272A2F),
    accent = Color(0xFFA99BF7),
    accentPressed = Color(0xFF9484E8),
    onAccent = Color(0xFF14121F),
    focusRing = Color(0xFFA99BF7),
    dangerText = Color(0xFFF0A492),
    dangerSurface = Color(0xFF2B2120),
    isDark = true,
)

/**
 * The light palette.
 *
 * Not the app's default, but a real mode: the same roles, the same measured contrast floor, so a
 * window that opens in daylight is not a half-finished inversion.
 */
val OnyxLightColors: OnyxColors = OnyxColors(
    window = Color(0xFFF7F7F8),
    sidebar = Color(0xFFEFEFF1),
    surface = Color(0xFFFFFFFF),
    surfaceMuted = Color(0xFFF2F3F5),
    textPrimary = Color(0xFF17181A),
    textSecondary = Color(0xFF5B5F65),
    textTertiary = Color(0xFF5F646C),
    border = Color(0xFFDCDDE0),
    borderStrong = Color(0xFFC3C5CA),
    hover = Color(0xFFE8E9EB),
    selected = Color(0xFFE2E3E7),
    accent = Color(0xFF5B4BC4),
    accentPressed = Color(0xFF4A3BAA),
    onAccent = Color(0xFFFFFFFF),
    focusRing = Color(0xFF5B4BC4),
    dangerText = Color(0xFFA33A24),
    dangerSurface = Color(0xFFFBEDEA),
    isDark = false,
)

/** Which palette the window draws with. Chosen once, at the window's root. */
enum class OnyxThemeMode {
    /** Follow the desktop's own appearance setting. */
    System,
    Light,
    Dark,
    ;

    /** The palette this mode resolves to right now. */
    @Composable
    @ReadOnlyComposable
    fun resolve(): OnyxColors = when (this) {
        System -> if (isSystemInDarkTheme()) OnyxDarkColors else OnyxLightColors
        Light -> OnyxLightColors
        Dark -> OnyxDarkColors
    }
}

/**
 * The spacing scale: a four-point grid with the two half steps the dense rows need.
 *
 * Laid out one step apart so a gap is always one of these and never a number invented at the call
 * site; [Onyx.space] is the only place a padding value comes from.
 */
object OnyxSpace {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 6.dp
    val md: Dp = 8.dp
    val lg: Dp = 12.dp
    val xl: Dp = 16.dp
    val xxl: Dp = 20.dp
    val xxxl: Dp = 24.dp
    val huge: Dp = 32.dp
    val giant: Dp = 40.dp
    val colossus: Dp = 56.dp
}

/**
 * The radius scale: restrained on purpose.
 *
 * Controls stay at [control], panels at [panel], and nothing in the launcher is pill-shaped.
 */
object OnyxRadius {
    val chip: Dp = 4.dp
    val control: Dp = 6.dp
    val panel: Dp = 10.dp
    val icon: Dp = 7.dp
}

/** The sizes and weights the launcher uses, named for their job. */
@Immutable
data class OnyxType(
    /** The wordmark. */
    val display: TextStyle,
    /** The heading of a panel row, and pane titles. */
    val title: TextStyle,
    /** The line under a title. */
    val body: TextStyle,
    /** Paths, counts, metadata. */
    val caption: TextStyle,
    /** Section headers above a group of rows. */
    val sectionHeader: TextStyle,
    /** A small badge, and the version chip. */
    val badge: TextStyle,
    /** The label inside a button. */
    val button: TextStyle,
)

private val OnyxTypeValue = OnyxType(
    display = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    title = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    body = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
    ),
    caption = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
    ),
    sectionHeader = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.7.sp,
    ),
    badge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.3.sp,
    ),
    button = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
    ),
)

/**
 * The theme object: one place the launcher reads its colours, spacing, radii and type from.
 *
 * [OnyxTheme] puts the values in the composition; `Onyx.colors`, `Onyx.type`, [Onyx.space] and
 * [Onyx.radius] take them out. A component that reaches for a literal is a bug in this file, not
 * a shortcut in that one.
 */
object Onyx {
    val colors: OnyxColors
        @Composable
        @ReadOnlyComposable
        get() = LocalOnyxColors.current

    val type: OnyxType
        @Composable
        @ReadOnlyComposable
        get() = LocalOnyxType.current

    val space: OnyxSpace get() = OnyxSpace

    val radius: OnyxRadius get() = OnyxRadius
}

private val LocalOnyxColors = staticCompositionLocalOf { OnyxDarkColors }
private val LocalOnyxType = staticCompositionLocalOf { OnyxTypeValue }

/**
 * Provides the palette and type for everything inside [content], and material's own scheme so the
 * vault screen — which is built from material components — speaks the same colours.
 *
 * [mode] is passed at the window's root once, from `main`, so neither screen decides its own
 * appearance and the two can never disagree.
 */
@Composable
fun OnyxTheme(mode: OnyxThemeMode = OnyxThemeMode.System, content: @Composable () -> Unit) {
    val colors = mode.resolve()
    CompositionLocalProvider(
        LocalOnyxColors provides colors,
        LocalOnyxType provides OnyxTypeValue,
    ) {
        MaterialTheme(
            colorScheme = if (colors.isDark) darkScheme(colors) else lightScheme(colors),
            typography = materialTypography(),
            content = content,
        )
    }
}

/** Material's scheme, filled from the tokens so a material component cannot introduce a colour. */
private fun darkScheme(c: OnyxColors) = darkColorScheme(
    primary = c.accent,
    onPrimary = c.onAccent,
    primaryContainer = c.selected,
    onPrimaryContainer = c.textPrimary,
    secondary = c.textSecondary,
    onSecondary = c.onAccent,
    secondaryContainer = c.selected,
    onSecondaryContainer = c.textPrimary,
    tertiary = c.accent,
    onTertiary = c.onAccent,
    background = c.window,
    onBackground = c.textPrimary,
    surface = c.window,
    onSurface = c.textPrimary,
    surfaceVariant = c.surfaceMuted,
    onSurfaceVariant = c.textSecondary,
    surfaceTint = c.accent,
    // Material's own container steps are mapped too: a menu or a dialog that reads one of them
    // must land on a token, never on the default grey that ships with darkColorScheme.
    surfaceBright = c.surfaceMuted,
    surfaceDim = c.sidebar,
    surfaceContainer = c.surface,
    surfaceContainerLow = c.surface,
    surfaceContainerLowest = c.window,
    surfaceContainerHigh = c.surface,
    surfaceContainerHighest = c.surfaceMuted,
    outline = c.borderStrong,
    outlineVariant = c.border,
    error = c.dangerText,
    onError = c.dangerSurface,
    errorContainer = c.dangerSurface,
    onErrorContainer = c.dangerText,
    scrim = Color(0x99000000),
)

private fun lightScheme(c: OnyxColors) = lightColorScheme(
    primary = c.accent,
    onPrimary = c.onAccent,
    primaryContainer = c.selected,
    onPrimaryContainer = c.textPrimary,
    secondary = c.textSecondary,
    onSecondary = c.onAccent,
    secondaryContainer = c.selected,
    onSecondaryContainer = c.textPrimary,
    tertiary = c.accent,
    onTertiary = c.onAccent,
    background = c.window,
    onBackground = c.textPrimary,
    surface = c.window,
    onSurface = c.textPrimary,
    surfaceVariant = c.surfaceMuted,
    onSurfaceVariant = c.textSecondary,
    surfaceTint = c.accent,
    surfaceBright = c.surfaceMuted,
    surfaceDim = c.sidebar,
    surfaceContainer = c.surface,
    surfaceContainerLow = c.surface,
    surfaceContainerLowest = c.window,
    surfaceContainerHigh = c.surface,
    surfaceContainerHighest = c.surfaceMuted,
    outline = c.borderStrong,
    outlineVariant = c.border,
    error = c.dangerText,
    onError = c.dangerSurface,
    errorContainer = c.dangerSurface,
    onErrorContainer = c.dangerText,
)

/** Material's type scale, built from [OnyxTypeValue] so both systems step together. */
private fun materialTypography(): Typography {
    val base = Typography()
    return base.copy(
        displayLarge = OnyxTypeValue.display,
        displayMedium = OnyxTypeValue.display,
        displaySmall = OnyxTypeValue.display,
        headlineLarge = OnyxTypeValue.display,
        headlineMedium = OnyxTypeValue.display,
        headlineSmall = OnyxTypeValue.title.copy(fontSize = 18.sp, lineHeight = 24.sp),
        titleLarge = OnyxTypeValue.title.copy(fontSize = 16.sp, lineHeight = 22.sp),
        titleMedium = OnyxTypeValue.title,
        titleSmall = OnyxTypeValue.title.copy(fontSize = 12.5.sp),
        bodyLarge = OnyxTypeValue.body.copy(fontSize = 13.sp, lineHeight = 20.sp),
        bodyMedium = OnyxTypeValue.body,
        bodySmall = OnyxTypeValue.caption,
        labelLarge = OnyxTypeValue.button,
        labelMedium = OnyxTypeValue.caption,
        labelSmall = OnyxTypeValue.badge,
    )
}
