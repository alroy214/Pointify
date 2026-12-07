package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.ThemeMode

@Composable
internal fun Shape.displayLabel(): String = stringResource(
    when (this) {
        Shape.Arrow -> R.string.shape_arrow
        Shape.ClassicArrow -> R.string.shape_classicarrow
        Shape.SlimArrow -> R.string.shape_slimarrow
        Shape.LinkHand -> R.string.shape_linkhand
        Shape.TextBeam -> R.string.shape_textbeam
        Shape.Dot -> R.string.shape_dot
        Shape.Diamond -> R.string.shape_diamond
        Shape.Ring -> R.string.shape_ring
        Shape.Cross -> R.string.shape_cross
        Shape.Triangle -> R.string.shape_triangle
        Shape.ModernDex -> R.string.shape_moderndex
    }
)

@Composable
internal fun ThemeMode.displayLabel(): String = stringResource(
    when (this) {
        ThemeMode.System -> R.string.theme_system
        ThemeMode.Light -> R.string.theme_light
        ThemeMode.Dark -> R.string.theme_dark
    }
)

internal enum class LibraryFilter { All, Favorites, MyDesigns, Suggested }

@Composable
internal fun LibraryFilter.displayLabel(): String = stringResource(
    when (this) {
        LibraryFilter.All -> R.string.ui_all
        LibraryFilter.Favorites -> R.string.ui_favorites
        LibraryFilter.MyDesigns -> R.string.ui_my_designs
        LibraryFilter.Suggested -> R.string.ui_suggested
    }
)

@Composable
internal fun PresetStyle.displayLabel(): String = stringResource(
    when (this) {
        PresetStyle.Windows -> R.string.preset_style_windows
        PresetStyle.Dex -> R.string.preset_style_dex
        PresetStyle.Ios -> R.string.preset_style_ios
        PresetStyle.Studio -> R.string.preset_style_studio
    }
)

@Composable
internal fun SavedPointer.displayName(): String {
    // Only built-in IDs are localized; user-chosen names are personal data.
    val label = presetLabelResources[id]
    return if (label != null) stringResource(label) else name
}

private val presetLabelResources = mapOf(
    "glacier" to R.string.preset_glacier,
    "paper" to R.string.preset_paper,
    "ink" to R.string.preset_ink,
    "orchid" to R.string.preset_orchid,
    "mint" to R.string.preset_mint,
    "solar" to R.string.preset_solar,
    "quartz" to R.string.preset_quartz,
    "target" to R.string.preset_target,
    "prism" to R.string.preset_prism,
    "cobalt" to R.string.preset_cobalt,
    "classic-white" to R.string.preset_classic_white,
    "classic-black" to R.string.preset_classic_black,
    "classic-hand" to R.string.preset_classic_hand,
    "classic-text" to R.string.preset_classic_text,
    "dex-modern-white" to R.string.preset_dex_modern_white,
    "dex-modern-black" to R.string.preset_dex_modern_black,
    "dex-modern-blue" to R.string.preset_dex_modern_blue,
    "slim-white" to R.string.preset_slim_white,
    "slim-dark" to R.string.preset_slim_dark,
    "slim-blue" to R.string.preset_slim_blue,
    "soft-circle" to R.string.preset_soft_circle,
    "bright-ring" to R.string.preset_bright_ring,
    "dark-circle" to R.string.preset_dark_circle
)
