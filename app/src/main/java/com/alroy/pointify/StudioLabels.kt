package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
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

@Composable
internal fun libraryFilterLabel(filter: String): String = when (filter) {
    "All" -> stringResource(R.string.ui_all)
    "Favorites" -> stringResource(R.string.ui_favorites)
    "My designs" -> stringResource(R.string.ui_my_designs)
    "Suggested" -> stringResource(R.string.ui_suggested)
    "All styles" -> stringResource(R.string.ui_all_styles)
    else -> filter
}
