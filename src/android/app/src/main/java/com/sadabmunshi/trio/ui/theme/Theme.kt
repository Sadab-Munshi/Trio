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

// Trio's fixed Material 3 brand palette. The Android accent follows the
// shared widget palette: a restrained Trio blue in light and dark appearances.
// Keep the neutral grouped surfaces so chat cards and settings retain their
// established light/dark contrast; only the semantic M3 roles use the blue
// family. Dynamic color is intentionally not applied here.
private val TrioLightPrimary = Color(0xFF528AD2)
private val TrioLightOnPrimary = Color(0xFFFFFFFF)
private val TrioLightPrimaryContainer = Color(0xFFD9E8FA)
private val TrioLightOnPrimaryContainer = Color(0xFF173B61)
private val TrioLightSecondary = Color(0xFF4F6680)
private val TrioLightOnSecondary = Color(0xFFFFFFFF)
private val TrioLightSecondaryContainer = Color(0xFFDEE7F1)
private val TrioLightOnSecondaryContainer = Color(0xFF1E2D3E)
private val TrioLightTertiary = Color(0xFF625D88)
private val TrioLightOnTertiary = Color(0xFFFFFFFF)
private val TrioLightTertiaryContainer = Color(0xFFE4E0FA)
private val TrioLightOnTertiaryContainer = Color(0xFF272344)
private val TrioLightOnBackground = Color(0xFF1D2430)
private val TrioLightOnSurface = Color(0xFF1D2430)
private val TrioLightOnSurfaceVariant = Color(0xFF49515D)

private val TrioDarkPrimary = Color(0xFF6A94CE)
private val TrioDarkOnPrimary = Color(0xFF0C2036)
private val TrioDarkPrimaryContainer = Color(0xFF304F74)
private val TrioDarkOnPrimaryContainer = Color(0xFFD9E8FA)
private val TrioDarkSecondary = Color(0xFFBBC9D9)
private val TrioDarkOnSecondary = Color(0xFF293548)
private val TrioDarkSecondaryContainer = Color(0xFF3A4C62)
private val TrioDarkOnSecondaryContainer = Color(0xFFE0E8F2)
private val TrioDarkTertiary = Color(0xFFC9C4E8)
private val TrioDarkOnTertiary = Color(0xFF302B4C)
private val TrioDarkTertiaryContainer = Color(0xFF494364)
private val TrioDarkOnTertiaryContainer = Color(0xFFE6E1FF)
private val TrioDarkOnBackground = Color(0xFFE3E5EA)
private val TrioDarkOnSurface = Color(0xFFE3E5EA)
private val TrioDarkOnSurfaceVariant = Color(0xFFC5C8CF)

// Neutral grouped-card surfaces (iOS-style system-grouped background).
// Light: page = #F2F2F7 gray, card = white
// Dark:  page = #000, card = #1C1C1E
private val NeutralGroupedBg = Color(0xFFF2F2F7)
private val NeutralGroupedCard = Color(0xFFFFFFFF)
private val NeutralGroupedCardElevated = Color(0xFFF7F7FA)
private val NeutralOutline = Color(0xFFD1D1D6)
private val NeutralOutlineVariant = Color(0xFFC4CAD3)

private val NeutralDarkGroupedBg = Color(0xFF000000)
private val NeutralDarkGroupedCard = Color(0xFF1C1C1E)
private val NeutralDarkGroupedCardElevated = Color(0xFF2C2C2E)
private val NeutralDarkOutline = Color(0xFF8B929E)
private val NeutralDarkOutlineVariant = Color(0xFF454A53)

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
    background = NeutralGroupedBg,
    onBackground = TrioLightOnBackground,
    surface = NeutralGroupedBg,
    onSurface = TrioLightOnSurface,
    surfaceVariant = NeutralGroupedCard,
    onSurfaceVariant = TrioLightOnSurfaceVariant,
    surfaceContainerLowest = NeutralGroupedBg,
    surfaceContainerLow = NeutralGroupedCard,
    surfaceContainer = NeutralGroupedCard,
    surfaceContainerHigh = NeutralGroupedCardElevated,
    surfaceContainerHighest = NeutralGroupedCardElevated,
    outline = NeutralOutline,
    outlineVariant = NeutralOutlineVariant,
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
    background = NeutralDarkGroupedBg,
    onBackground = TrioDarkOnBackground,
    surface = NeutralDarkGroupedBg,
    onSurface = TrioDarkOnSurface,
    surfaceVariant = NeutralDarkGroupedCard,
    onSurfaceVariant = TrioDarkOnSurfaceVariant,
    surfaceContainerLowest = NeutralDarkGroupedBg,
    surfaceContainerLow = NeutralDarkGroupedCard,
    surfaceContainer = NeutralDarkGroupedCard,
    surfaceContainerHigh = NeutralDarkGroupedCardElevated,
    surfaceContainerHighest = NeutralDarkGroupedCardElevated,
    outline = NeutralDarkOutline,
    outlineVariant = NeutralDarkOutlineVariant,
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
