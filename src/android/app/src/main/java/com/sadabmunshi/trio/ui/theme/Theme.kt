package com.sadabmunshi.trio.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Trio's fixed Material 3 brand palette. Dynamic color is intentionally not
// applied so the indigo / teal / amber system remains consistent across devices.
private val TrioLightPrimary = Color(0xFF4F46E5)
private val TrioLightOnPrimary = Color(0xFFFFFFFF)
private val TrioLightPrimaryContainer = Color(0xFFE0E7FF)
private val TrioLightOnPrimaryContainer = Color(0xFF1E1B4B)
private val TrioLightSecondary = Color(0xFF0D9488)
private val TrioLightOnSecondary = Color(0xFF00201D)
private val TrioLightSecondaryContainer = Color(0xFFCCFBF1)
private val TrioLightOnSecondaryContainer = Color(0xFF042F2E)
private val TrioLightTertiary = Color(0xFFD97706)
private val TrioLightOnTertiary = Color(0xFF2C1600)
private val TrioLightTertiaryContainer = Color(0xFFFEF3C7)
private val TrioLightOnTertiaryContainer = Color(0xFF451A03)
private val TrioLightOnBackground = Color(0xFF0F172A)
private val TrioLightOnSurface = Color(0xFF0F172A)
private val TrioLightOnSurfaceVariant = Color(0xFF475569)

private val TrioDarkPrimary = Color(0xFF818CF8)
private val TrioDarkOnPrimary = Color(0xFF1E1B4B)
private val TrioDarkPrimaryContainer = Color(0xFF3730A3)
private val TrioDarkOnPrimaryContainer = Color(0xFFE0E7FF)
private val TrioDarkSecondary = Color(0xFF2DD4BF)
private val TrioDarkOnSecondary = Color(0xFF00332E)
private val TrioDarkSecondaryContainer = Color(0xFF134E4A)
private val TrioDarkOnSecondaryContainer = Color(0xFF99F6E4)
private val TrioDarkTertiary = Color(0xFFFBBF24)
private val TrioDarkOnTertiary = Color(0xFF422006)
private val TrioDarkTertiaryContainer = Color(0xFF78350F)
private val TrioDarkOnTertiaryContainer = Color(0xFFFEF3C7)
private val TrioDarkOnBackground = Color(0xFFF8FAFC)
private val TrioDarkOnSurface = Color(0xFFE2E8F0)
private val TrioDarkOnSurfaceVariant = Color(0xFFCBD5E1)

// The page, cards and elevated surfaces use the same slate neutrals as the
// brand palette; outline roles stay distinct without competing with accents.
private val TrioLightBackground = Color(0xFFF8FAFC)
private val TrioLightSurface = Color(0xFFFFFFFF)
private val TrioLightSurfaceVariant = Color(0xFFF1F5F9)
private val TrioLightSurfaceElevated = Color(0xFFE2E8F0)
private val TrioLightOutline = Color(0xFF64748B)
private val TrioLightOutlineVariant = Color(0xFFCBD5E1)

private val TrioDarkBackground = Color(0xFF0F172A)
private val TrioDarkSurface = Color(0xFF1E293B)
private val TrioDarkSurfaceVariant = Color(0xFF334155)
private val TrioDarkSurfaceElevated = Color(0xFF253449)
private val TrioDarkOutline = Color(0xFF94A3B8)
private val TrioDarkOutlineVariant = Color(0xFF475569)

private val LightColorScheme = lightColorScheme(
    primary = TrioLightPrimary,
    onPrimary = TrioLightOnPrimary,
    primaryContainer = TrioLightPrimaryContainer,
    onPrimaryContainer = TrioLightOnPrimaryContainer,
    secondary = TrioLightSecondary,
    onSecondary = TrioLightOnSecondary,
    secondaryContainer = TrioLightSecondaryContainer,
    onSecondaryContainer = TrioLightOnSecondaryContainer,
    tertiary = TrioLightTertiary,
    onTertiary = TrioLightOnTertiary,
    tertiaryContainer = TrioLightTertiaryContainer,
    onTertiaryContainer = TrioLightOnTertiaryContainer,
    background = TrioLightBackground,
    onBackground = TrioLightOnBackground,
    surface = TrioLightSurface,
    onSurface = TrioLightOnSurface,
    surfaceVariant = TrioLightSurfaceVariant,
    onSurfaceVariant = TrioLightOnSurfaceVariant,
    surfaceContainerLowest = TrioLightSurface,
    surfaceContainerLow = TrioLightBackground,
    surfaceContainer = TrioLightSurface,
    surfaceContainerHigh = TrioLightSurfaceVariant,
    surfaceContainerHighest = TrioLightSurfaceElevated,
    outline = TrioLightOutline,
    outlineVariant = TrioLightOutlineVariant,
)

private val DarkColorScheme = darkColorScheme(
    primary = TrioDarkPrimary,
    onPrimary = TrioDarkOnPrimary,
    primaryContainer = TrioDarkPrimaryContainer,
    onPrimaryContainer = TrioDarkOnPrimaryContainer,
    secondary = TrioDarkSecondary,
    onSecondary = TrioDarkOnSecondary,
    secondaryContainer = TrioDarkSecondaryContainer,
    onSecondaryContainer = TrioDarkOnSecondaryContainer,
    tertiary = TrioDarkTertiary,
    onTertiary = TrioDarkOnTertiary,
    tertiaryContainer = TrioDarkTertiaryContainer,
    onTertiaryContainer = TrioDarkOnTertiaryContainer,
    background = TrioDarkBackground,
    onBackground = TrioDarkOnBackground,
    surface = TrioDarkSurface,
    onSurface = TrioDarkOnSurface,
    surfaceVariant = TrioDarkSurfaceVariant,
    onSurfaceVariant = TrioDarkOnSurfaceVariant,
    surfaceContainerLowest = TrioDarkBackground,
    surfaceContainerLow = TrioDarkSurfaceElevated,
    surfaceContainer = TrioDarkSurface,
    surfaceContainerHigh = TrioDarkSurfaceVariant,
    surfaceContainerHighest = TrioDarkSurfaceVariant,
    outline = TrioDarkOutline,
    outlineVariant = TrioDarkOutlineVariant,
)

// App-wide FAB accent color (warm beige, matching iOS New Chat button).
// Reads from ChatPalette so it follows the in-app theme override (theme_mode pref),
// not android.isSystemInDarkTheme(), which only tracks the system setting.
@Composable
fun trioFabColor(): Color = LocalChatPalette.current.fabAccent

// App-wide shape system — larger corners for a modern, friendly feel
// DropdownMenu uses extraSmall, Dialog uses extraLarge, BottomSheet uses extraLarge
private val TrioShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),   // DropdownMenu, Tooltip, OutlinedTextField default
    small = RoundedCornerShape(12.dp),        // Chip, TextField
    medium = RoundedCornerShape(20.dp),       // Card, Snackbar
    large = RoundedCornerShape(24.dp),        // NavigationDrawer
    extraLarge = RoundedCornerShape(28.dp),   // Dialog, BottomSheet
)

@Composable
fun TrioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val typography = scaledTypography(fontScale)
    val chatPalette = if (darkTheme) DarkChatPalette else LightChatPalette
    val configuration = appThemeConfiguration(LocalConfiguration.current, darkTheme)

    MaterialTheme(
        colorScheme = colorScheme,
        shapes = TrioShapes,
        typography = typography,
    ) {
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalChatPalette provides chatPalette,
            com.sadabmunshi.trio.ui.chat.LocalGlassPolicy provides com.sadabmunshi.trio.ui.chat.rememberGlassPolicy(),
            content = content,
        )
    }
}

/**
 * [UI-261108-01] The composition's Configuration with the night mode of the
 * theme Trio actually uses. Compose's isSystemInDarkTheme() reads
 * LocalConfiguration's uiMode, and Material3's ModalBottomSheet uses it to set
 * its own dialog window's status and navigation bar icons. With the phone in
 * dark mode and Trio set to Light, every sheet turned the status bar icons
 * white over a light page (and the reverse with Trio set to Dark), although
 * the sheet does not cover the status bar. Resources (stringResource,
 * colorResource) read the Context, not this, so only theme decisions follow.
 */
@Composable
private fun appThemeConfiguration(base: android.content.res.Configuration, darkTheme: Boolean): android.content.res.Configuration {
    val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
    val night = if (darkTheme) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
    return remember(base, darkTheme) {
        if (base.uiMode and mask == night) base
        else android.content.res.Configuration(base).apply { uiMode = (uiMode and mask.inv()) or night }
    }
}

/**
 * [T-multi-select-share] Re-themes a subtree light or dark regardless of the app's
 * own appearance, keeping the app's typography (font scale) and shapes. The chat
 * export uses it so a dark app can share a light page and the other way round:
 * every chat row reads its colours from MaterialTheme / LocalChatPalette.
 */
@Composable
fun TrioAppearance(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        shapes = MaterialTheme.shapes,
        typography = MaterialTheme.typography,
    ) {
        CompositionLocalProvider(
            LocalChatPalette provides if (darkTheme) DarkChatPalette else LightChatPalette,
            content = content,
        )
    }
}

private fun TextStyle.scale(factor: Float): TextStyle =
    if (factor == 1f) this else copy(fontSize = fontSize * factor)

/**
 * [T-fa-locale] Each paragraph takes its direction from its own text, but
 * stays left-aligned.
 *
 * The app keeps a left-to-right layout in every language (LocaleWrap.forceLtr),
 * and under an LTR layout Compose otherwise lays every paragraph out LTR too.
 * Persian or Arabic text that mixes in Latin words ("کلیدهای API و ورود با OAuth") then
 * comes out in left-to-right word order, which a Persian reader reads
 * scrambled. Content direction fixes the word order; Left (not Start, which
 * would follow an RTL paragraph to the right edge) keeps every label where it
 * sits today. For left-to-right text both are what it already had.
 * Mirrored settings screens swap Left for Right (SettingsRtl.mirroredTypography).
 */
private fun TextStyle.bidi(): TextStyle =
    copy(textDirection = TextDirection.Content, textAlign = TextAlign.Left)

private fun scaledTypography(factor: Float): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.scale(factor).bidi(),
        displayMedium = base.displayMedium.scale(factor).bidi(),
        displaySmall = base.displaySmall.scale(factor).bidi(),
        headlineLarge = base.headlineLarge.scale(factor).bidi(),
        headlineMedium = base.headlineMedium.scale(factor).bidi(),
        headlineSmall = base.headlineSmall.scale(factor).bidi(),
        titleLarge = base.titleLarge.scale(factor).bidi(),
        titleMedium = base.titleMedium.scale(factor).bidi(),
        titleSmall = base.titleSmall.scale(factor).bidi(),
        bodyLarge = base.bodyLarge.scale(factor).bidi(),
        bodyMedium = base.bodyMedium.scale(factor).bidi(),
        bodySmall = base.bodySmall.scale(factor).bidi(),
        labelLarge = base.labelLarge.scale(factor).bidi(),
        labelMedium = base.labelMedium.scale(factor).bidi(),
        labelSmall = base.labelSmall.scale(factor).bidi(),
    )
}
