package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

private const val GLASS_TOP_TINT = .16f
private const val GLASS_BOTTOM_TINT = .06f
private const val GLASS_EDGE_ALPHA = .18f
private const val INDICATOR_HIGHLIGHT = .10f
private const val INDICATOR_EDGE_ALPHA = .16f
private const val GLASS_HIGHLIGHT_ALPHA = .45f

/**
 * Decorative glass-like tint and edge. No backdrop capture, blur or layout changes.
 * Keep the substrate opaque enough for legible labels in every dynamic theme.
 */
@Composable
internal fun Modifier.studioGlassSurface(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    return background(
        brush = Brush.verticalGradient(
            listOf(
                lerp(colors.surfaceContainerHigh, colors.primary, GLASS_TOP_TINT),
                colors.surfaceContainer,
                lerp(colors.surfaceContainerLow, colors.primary, GLASS_BOTTOM_TINT)
            )
        ),
        shape = shape
    ).border(
        1.dp,
        Brush.verticalGradient(
            listOf(
                colors.onSurface.copy(alpha = GLASS_EDGE_ALPHA),
                colors.onSurface.copy(alpha = GLASS_EDGE_ALPHA * GLASS_HIGHLIGHT_ALPHA)
            )
        ),
        shape
    )
}

@Composable
internal fun Modifier.studioGlassIndicator(shape: Shape, color: Color): Modifier {
    val colors = MaterialTheme.colorScheme
    return background(
        brush = Brush.verticalGradient(
            listOf(lerp(color, colors.surfaceContainerHighest, INDICATOR_HIGHLIGHT), color)
        ),
        shape = shape
    ).border(0.5.dp, colors.onSurface.copy(alpha = INDICATOR_EDGE_ALPHA), shape)
}
