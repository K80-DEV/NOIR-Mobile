package com.newoether.agora.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.ui.theme.ColorSchemePreset
import com.newoether.agora.ui.theme.SchemeStyle

/**
 * Display-name lookups for the theme color pickers on the Appearance page, kept out of
 * SettingsAppearancePage so the page stays within the source size limit.
 */
@Composable
internal fun presetDisplayName(preset: ColorSchemePreset): String = when (preset) {
    ColorSchemePreset.MIDNIGHT -> stringResource(R.string.color_scheme_midnight)
    ColorSchemePreset.NORDIC -> stringResource(R.string.color_scheme_nordic)
    ColorSchemePreset.FOREST -> stringResource(R.string.color_scheme_forest)
    ColorSchemePreset.SUNSET -> stringResource(R.string.color_scheme_sunset)
    ColorSchemePreset.ROSE -> stringResource(R.string.color_scheme_rose)
    ColorSchemePreset.LAVENDER -> stringResource(R.string.color_scheme_lavender)
    ColorSchemePreset.SLATE -> stringResource(R.string.color_scheme_slate)
    ColorSchemePreset.OCEAN -> stringResource(R.string.color_scheme_ocean)
    ColorSchemePreset.NOIR_NEON -> stringResource(R.string.noir_theme_neon)
    ColorSchemePreset.NOIR_DEN -> stringResource(R.string.noir_theme_den)
    ColorSchemePreset.NOIR_EMBER -> stringResource(R.string.noir_theme_ember)
    ColorSchemePreset.NOIR_GOBLIN -> stringResource(R.string.noir_theme_goblin)
    ColorSchemePreset.NOIR_OLED -> stringResource(R.string.noir_theme_oled)
    ColorSchemePreset.NOIR_MIKU -> stringResource(R.string.noir_theme_miku)
    ColorSchemePreset.NOIR_CYBERPUNK -> stringResource(R.string.noir_theme_cyberpunk)
    ColorSchemePreset.NOIR_DENDRA -> stringResource(R.string.noir_theme_dendra)
    ColorSchemePreset.NOIR_PAPER -> stringResource(R.string.noir_theme_paper)
    ColorSchemePreset.NOIR_MOON -> stringResource(R.string.noir_theme_moon)
}

@Composable
internal fun styleDisplayName(style: SchemeStyle): String = when (style) {
    SchemeStyle.TONAL_SPOT -> stringResource(R.string.scheme_style_tonal_spot)
    SchemeStyle.EXPRESSIVE -> stringResource(R.string.scheme_style_expressive)
    SchemeStyle.VIBRANT -> stringResource(R.string.scheme_style_vibrant)
    SchemeStyle.NEUTRAL -> stringResource(R.string.scheme_style_neutral)
}
