package com.alroy.pointify.core

/** Shared constraints for the editor, portable format, renderer and persistence. */
internal object PointerLimits {
    const val DEFAULT_SIZE_DP = 28f
    const val DEFAULT_STROKE_DP = 1.5f
    const val MAX_OPACITY = 1f
    const val PERCENT = 100
    const val ALPHA_SHIFT = 24
    const val OPAQUE_ALPHA = 255
    const val RGB_MASK = 0xffffff
    const val OPAQUE_ARGB = 0xff000000L
    const val HEX_RADIX = 16
    const val MAX_NUMBER_TEXT_LENGTH = 64
    const val DEFAULT_HOTSPOT_X = .16f
    const val DEFAULT_HOTSPOT_Y = .12f
    val TEXT_SCALE = .85f..1.3f
    val UI_SCALE = .85f..1.25f

    // Keep the v1 JSON decimal boundary distinct from binary Float 0.1f.
    const val MIN_OPACITY_WIRE = 0.1
    const val MAX_NAME_LENGTH = 40
    const val MAX_PERSONAL_COLORS = 24
    const val DEFAULT_DISPLAY_SCALE = 1f
    const val IO_BUFFER_BYTES = 8192
    const val MAX_SOURCE_IMAGE_DIMENSION = 4096
    const val NORMALIZED_IMAGE_DIMENSION = 512
    const val MIN_VISIBLE_ALPHA = 10
    const val PREVIEW_DENSITY = 3f
    const val MIN_BITMAP_PX = 8
    const val MAX_BITMAP_PX = 384
    const val DISPLAY_SCALE_STEPS = 34

    val SIZE = 16f..64f
    val STROKE = 0f..4f
    val OPACITY = MIN_OPACITY_WIRE.toFloat()..MAX_OPACITY
    val HOTSPOT = 0f..0.99f
    val HOTSPOT_PERCENT = 0f..99f
    val TRANSPARENCY_PERCENT = 0f..90f
    val DISPLAY_SCALE = 0.25f..2f
}
