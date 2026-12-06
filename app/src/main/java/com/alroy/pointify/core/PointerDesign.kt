package com.alroy.pointify.core

enum class Shape { Arrow, Dot, Diamond, Ring, Cross, Triangle }
data class PointerDesign(
    val shape: Shape = Shape.Arrow,
    val fill: Int = 0xff4169e1.toInt(),
    val outline: Int = 0xff14274c.toInt(),
    val sizeDp: Float = 28f,
    val strokeDp: Float = 1.5f,
    val opacity: Float = 1f,
    val hotspotX: Float = .16f,
    val hotspotY: Float = .12f,
    val imageId: String? = null
) {
    fun validated() = copy(
        sizeDp = sizeDp.finiteOr(28f).coerceIn(16f, 64f),
        strokeDp = strokeDp.finiteOr(1.5f).coerceIn(0f, 4f),
        opacity = opacity.finiteOr(1f).coerceIn(.1f, 1f),
        hotspotX = hotspotX.finiteOr(.16f).coerceIn(0f, .99f),
        hotspotY = hotspotY.finiteOr(.12f).coerceIn(0f, .99f)
    )
    fun withShape(value: Shape): PointerDesign = copy(shape = value, imageId = null,
        hotspotX = if (value == Shape.Arrow) .16f else .5f,
        hotspotY = if (value == Shape.Arrow) .12f else .5f)
}
private fun Float.finiteOr(default: Float) = if (isFinite()) this else default
