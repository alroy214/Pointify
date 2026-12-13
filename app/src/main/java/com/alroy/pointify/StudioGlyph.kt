package com.alroy.pointify

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp

internal enum class StudioGlyph(@DrawableRes val drawable: Int) {
    Reset(R.drawable.ic_action_reset),
    Apply(R.drawable.ic_action_apply),
    Preview(R.drawable.ic_action_preview),
    ShieldAlert(R.drawable.ic_action_shield_alert),
    Heart(R.drawable.ic_action_heart),
    Library(R.drawable.ic_action_library),
    Sparkles(R.drawable.ic_action_sparkles),
    Palette(R.drawable.ic_action_palette),
    Display(R.drawable.ic_action_display),
    Target(R.drawable.ic_action_target),
    Info(R.drawable.ic_action_info),
    Share(R.drawable.ic_action_share),
    Community(R.drawable.ic_action_nav_community),
    Remove(R.drawable.ic_action_remove),
    Image(R.drawable.ic_action_image),
    Import(R.drawable.ic_action_import),
    Export(R.drawable.ic_action_export)
}

@Composable
internal fun ActionGlyph(glyph: StudioGlyph) {
    StudioVectorIcon(glyph.drawable, StudioDimensions.ActionIcon)
}

/** Decorative icon: the enclosing Material control provides its label. */
@Composable
internal fun StudioVectorIcon(@DrawableRes drawable: Int, size: Dp) {
    Icon(
        painter = painterResource(drawable),
        contentDescription = null,
        modifier = Modifier.size(size)
    )
}
