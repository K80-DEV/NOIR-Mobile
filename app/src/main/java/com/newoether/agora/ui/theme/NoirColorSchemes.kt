package com.newoether.agora.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

private data class NoirPalette(
    val dark: Boolean,
    val background: Long,
    val surface: Long,
    val border: Long,
    val text: Long,
    val dim: Long,
    val accent: Long,
    val accent2: Long,
    val user: Long,
    val assistant: Long,
    val tool: Long,
)

// The palette values come from NOIR 0.7h's theme CSS.
private val noirPalettes = mapOf(
    ColorSchemePreset.NOIR_NEON to NoirPalette(true, 0xFF05070D, 0xFF0B111C, 0xFF1C2B45, 0xFFDFE9F5, 0xFF5F7896, 0xFF00E5FF, 0xFFFF2D95, 0xFF11394A, 0xFF0C1524, 0xFF0A1322),
    ColorSchemePreset.NOIR_DEN to NoirPalette(true, 0xFF1A1A2E, 0xFF16213E, 0xFF0F3460, 0xFFE0E0E0, 0xFF888888, 0xFFE94560, 0xFFE94560, 0xFF2A2A55, 0xFF0F3460, 0xFF1D1D38),
    ColorSchemePreset.NOIR_EMBER to NoirPalette(true, 0xFF1C1310, 0xFF2A1C16, 0xFF4A2C1E, 0xFFF0E0D8, 0xFFA08878, 0xFFFF7849, 0xFFFF7849, 0xFF5A2E24, 0xFF3A221A, 0xFF2E1D16),
    ColorSchemePreset.NOIR_GOBLIN to NoirPalette(true, 0xFF101710, 0xFF1A241A, 0xFF2F4A2F, 0xFFDCE8DC, 0xFF8AA08A, 0xFF7AC74F, 0xFF7AC74F, 0xFF2C4A2C, 0xFF1F331F, 0xFF243024),
    ColorSchemePreset.NOIR_OLED to NoirPalette(true, 0xFF000000, 0xFF0A0A0A, 0xFF1E1E1E, 0xFFE6E6E6, 0xFF6E6E6E, 0xFF00E5FF, 0xFFFF2D95, 0xFF241019, 0xFF0A0A0A, 0xFF101010),
    ColorSchemePreset.NOIR_MIKU to NoirPalette(true, 0xFF070C16, 0xFF111A29, 0xFF2E6488, 0xFFEAF2FB, 0xFF8EA3BD, 0xFF43CFE8, 0xFFF4477C, 0xFF143248, 0xFF0F1725, 0xFF14263C),
    ColorSchemePreset.NOIR_CYBERPUNK to NoirPalette(true, 0xFF120A04, 0xFF1F1208, 0xFF4A2A10, 0xFFFFE8D1, 0xFFB08A68, 0xFFFF6A1A, 0xFFFF9E3D, 0xFF5A2C10, 0xFF2B1A0D, 0xFF241609),
    ColorSchemePreset.NOIR_DENDRA to NoirPalette(true, 0xFF0D0714, 0xFF170D24, 0xFF33204D, 0xFFECE4F7, 0xFF9C8AB8, 0xFFB967FF, 0xFFFF4FD8, 0xFF3A1F5C, 0xFF1C1230, 0xFF251638),
    ColorSchemePreset.NOIR_PAPER to NoirPalette(false, 0xFFF6F1E7, 0xFFFFFDF8, 0xFFD8CDB8, 0xFF2B2620, 0xFF7A6F60, 0xFFB5482E, 0xFFB5482E, 0xFFE8DCC4, 0xFFECE4D2, 0xFFE4DCC9),
    ColorSchemePreset.NOIR_MOON to NoirPalette(false, 0xFFEFEEF6, 0xFFFBFAFE, 0xFFCFCBE0, 0xFF2A2440, 0xFF6F688A, 0xFF6A4FD8, 0xFFA855C8, 0xFFDDD8EF, 0xFFE4E1F0, 0xFFDCD7EC),
)

internal val ColorSchemePreset.noirDarkMode: Boolean?
    get() = noirPalettes[this]?.dark

/** The OLED theme is always pure black. The others are with the AMOLED switch. */
internal fun ColorSchemePreset.isAmoled(enabled: Boolean) = enabled || this == ColorSchemePreset.NOIR_OLED

/** The theme keeps its backgrounds and text. The accents come from the [wallpaper]. */
internal fun ColorScheme.withWallpaperAccents(wallpaper: ColorScheme) = copy(
    primary = wallpaper.primary, onPrimary = wallpaper.onPrimary, inversePrimary = wallpaper.inversePrimary,
    primaryContainer = wallpaper.primaryContainer, onPrimaryContainer = wallpaper.onPrimaryContainer,
    secondary = wallpaper.secondary, onSecondary = wallpaper.onSecondary,
    tertiary = wallpaper.tertiary, onTertiary = wallpaper.onTertiary,
    surfaceTint = wallpaper.primary,
)

internal fun ColorSchemePreset.noirColorScheme(): ColorScheme? {
    val palette = noirPalettes[this] ?: return null
    val base = if (palette.dark) darkColorScheme() else lightColorScheme()
    val bg = Color(palette.background)
    val surface = Color(palette.surface)
    val text = Color(palette.text)
    val dim = Color(palette.dim)
    val accent = Color(palette.accent)
    val accent2 = Color(palette.accent2)
    val user = Color(palette.user)
    val assistant = Color(palette.assistant)
    val tool = Color(palette.tool)
    val border = Color(palette.border)
    // Keep the web theme colors, while ensuring button and secondary text are readable.
    val muted = if (listOf(bg, surface, assistant, tool).all { dim.contrastAgainst(it) >= 4.5f }) dim else text
    return base.copy(
        primary = accent, onPrimary = readableOn(accent),
        secondary = accent2, onSecondary = readableOn(accent2),
        tertiary = accent2, onTertiary = readableOn(accent2),
        primaryContainer = user, onPrimaryContainer = text,
        // Marks what is selected, so it has to stand out from every surface.
        secondaryContainer = accent.copy(alpha = 0.24f).compositeOver(surface), onSecondaryContainer = text,
        tertiaryContainer = tool, onTertiaryContainer = text,
        background = bg, onBackground = text,
        surface = surface, onSurface = text,
        surfaceVariant = tool, onSurfaceVariant = muted,
        outline = border, outlineVariant = border, surfaceTint = accent,
        surfaceDim = bg, surfaceBright = surface,
        surfaceContainerLowest = bg, surfaceContainerLow = surface,
        surfaceContainer = assistant, surfaceContainerHigh = tool,
        surfaceContainerHighest = tool,
    )
}

private fun readableOn(color: Color) =
    if (color.contrastAgainst(Color.Black) >= color.contrastAgainst(Color.White)) Color.Black else Color.White

private fun Color.contrastAgainst(other: Color): Float {
    val first = luminance()
    val second = other.luminance()
    return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
}
