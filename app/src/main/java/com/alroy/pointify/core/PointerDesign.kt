package com.alroy.pointify.core

enum class Shape(val label: String, val tipX: Float = .5f, val tipY: Float = .5f) {
    Arrow("Studio arrow", .16f, .12f),
    ClassicArrow("Classic arrow", .18f, .10f),
    SlimArrow("Slim arrow", .20f, .11f),
    LinkHand("Link hand", .47f, .10f),
    TextBeam("Text beam"),
    Dot("Dot"), Diamond("Diamond"), Ring("Ring"), Cross("Cross"), Triangle("Triangle"),
    ModernDex("Modern DeX", 4.5f/24f, 3.5f/24f)
}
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
    fun withShape(value: Shape): PointerDesign =
        copy(shape = value, imageId = null, hotspotX = value.tipX, hotspotY = value.tipY)

    fun resetHotspot(): PointerDesign = copy(
        hotspotX = if (imageId == null) shape.tipX else .5f,
        hotspotY = if (imageId == null) shape.tipY else .5f
    )
}
private fun Float.finiteOr(default: Float) = if (isFinite()) this else default


/** Use the same name contract for a locally saved design and an imported one. */
internal fun validateProfileName(raw: String): String {
    val name = raw.trim()
    require(name.isNotEmpty() && name.length <= 40 &&
        name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } &&
        name.any { !it.isWhitespace() && Character.getType(it) != Character.FORMAT.toInt() }) {
        "Invalid design name"
    }
    var index = 0
    while (index < name.length) {
        val ch = name[index++]
        if (Character.isHighSurrogate(ch)) {
            require(index < name.length && Character.isLowSurrogate(name[index++])) { "Invalid design name" }
        } else {
            require(!Character.isLowSurrogate(ch)) { "Invalid design name" }
        }
    }
    return name
}
