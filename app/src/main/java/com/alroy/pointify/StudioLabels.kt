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
    val label = when (id) {
        "glacier" -> R.string.preset_glacier
        "paper" -> R.string.preset_paper
        "ink" -> R.string.preset_ink
        "orchid" -> R.string.preset_orchid
        "mint" -> R.string.preset_mint
        "solar" -> R.string.preset_solar
        "quartz" -> R.string.preset_quartz
        "target" -> R.string.preset_target
        "prism" -> R.string.preset_prism
        "cobalt" -> R.string.preset_cobalt
        "classic-white" -> R.string.preset_classic_white
        "classic-black" -> R.string.preset_classic_black
        "classic-hand" -> R.string.preset_classic_hand
        "classic-text" -> R.string.preset_classic_text
        "dex-modern-white" -> R.string.preset_dex_modern_white
        "dex-modern-black" -> R.string.preset_dex_modern_black
        "dex-modern-blue" -> R.string.preset_dex_modern_blue
        "slim-white" -> R.string.preset_slim_white
        "slim-dark" -> R.string.preset_slim_dark
        "slim-blue" -> R.string.preset_slim_blue
        "soft-circle" -> R.string.preset_soft_circle
        "bright-ring" -> R.string.preset_bright_ring
        "dark-circle" -> R.string.preset_dark_circle
        else -> null
    }
    return if (label != null) stringResource(label) else name
}
