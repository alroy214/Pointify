package com.alroy.pointify.community

import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

private val slotTitle = Regex("Pointer (?:[1-9]|10)")

/** The wire title is an internal slot label; public presentation is derived locally. */
@Composable
fun communityDesignTitle(design: GalleryDesign): String {
    val pointer = design.pointer
    if (pointer == null || !slotTitle.matches(design.title)) return design.title
    return stringResource(
        R.string.community_pointer_label,
        stringResource(pointerShapeResource(pointer.shape)),
        stringResource(pointerColorResource(pointer.fill))
    )
}

@Composable
fun communityCreatorDescription(design: GalleryDesign): String =
    publicCreatorDescription(design.creatorName).ifBlank {
        stringResource(R.string.community_creator_identity)
    }

private fun pointerShapeResource(shape: String): Int = when (shape) {
    "ClassicArrow" -> R.string.community_pointer_classic
    "SlimArrow" -> R.string.community_pointer_slim
    "ModernDex" -> R.string.community_pointer_dex
    "LinkHand" -> R.string.community_pointer_hand
    "TextBeam" -> R.string.community_pointer_text
    "Dot" -> R.string.community_pointer_dot
    "Diamond" -> R.string.community_pointer_diamond
    "Ring" -> R.string.community_pointer_ring
    "Cross" -> R.string.community_pointer_cross
    "Triangle" -> R.string.community_pointer_triangle
    else -> R.string.community_pointer_arrow
}

private fun pointerColorResource(color: Int): Int {
    val hsv = FloatArray(3)
    Color.colorToHSV(color, hsv)
    val (hue, saturation, brightness) = hsv
    return when {
        brightness < .2f -> R.string.community_pointer_black
        saturation < .15f && brightness > .85f -> R.string.community_pointer_white
        saturation < .2f -> R.string.community_pointer_gray
        hue < 15 || hue >= 345 -> R.string.community_pointer_red
        hue < 44 -> R.string.community_pointer_orange
        hue < 68 -> R.string.community_pointer_yellow
        hue < 173 -> R.string.community_pointer_green
        hue < 255 -> R.string.community_pointer_blue
        hue < 300 -> R.string.community_pointer_purple
        else -> R.string.community_pointer_pink
    }
}
