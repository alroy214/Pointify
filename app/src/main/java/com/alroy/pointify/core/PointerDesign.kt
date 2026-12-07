package com.alroy.pointify.core

enum class Shape(val label: String, val tipX: Float = .5f, val tipY: Float = .5f) {
    Arrow("Studio arrow", PointerLimits.DEFAULT_HOTSPOT_X, PointerLimits.DEFAULT_HOTSPOT_Y),
    ClassicArrow("Classic arrow", .18f, .10f),
    SlimArrow("Slim arrow", .20f, .11f),
    LinkHand("Link hand", .47f, .10f),
    TextBeam("Text beam"),
    Dot("Dot"),
    Diamond("Diamond"),
    Ring("Ring"),
    Cross("Cross"),
    Triangle("Triangle"),
    ModernDex("Modern DeX", 4.5f / 24f, 3.5f / 24f)
}
data class PointerDesign(
    val shape: Shape = Shape.Arrow,
    val fill: Int = 0xff4169e1.toInt(),
    val outline: Int = 0xff14274c.toInt(),
    val sizeDp: Float = PointerLimits.DEFAULT_SIZE_DP,
    val strokeDp: Float = PointerLimits.DEFAULT_STROKE_DP,
    val opacity: Float = PointerLimits.MAX_OPACITY,
    val hotspotX: Float = .16f,
    val hotspotY: Float = .12f,
    val imageId: String? = null
) {
    fun validated() = copy(
        sizeDp = sizeDp.finiteOr(PointerLimits.DEFAULT_SIZE_DP).coerceIn(PointerLimits.SIZE),
        strokeDp = strokeDp.finiteOr(
            PointerLimits.DEFAULT_STROKE_DP
        ).coerceIn(PointerLimits.STROKE),
        opacity = opacity.finiteOr(PointerLimits.MAX_OPACITY).coerceIn(PointerLimits.OPACITY),
        hotspotX = hotspotX.finiteOr(PointerLimits.DEFAULT_HOTSPOT_X).coerceIn(PointerLimits.HOTSPOT),
        hotspotY = hotspotY.finiteOr(PointerLimits.DEFAULT_HOTSPOT_Y).coerceIn(PointerLimits.HOTSPOT)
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
    require(
        name.isNotEmpty() && name.length <= PointerLimits.MAX_NAME_LENGTH &&
            name.none {
                it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
            } &&
            name.any { !it.isWhitespace() && Character.getType(it) != Character.FORMAT.toInt() }
    ) {
        "Invalid design name"
    }
    var index = 0
    while (index < name.length) {
        val ch = name[index++]
        if (Character.isHighSurrogate(ch)) {
            require(index < name.length && Character.isLowSurrogate(name[index++])) {
                "Invalid design name"
            }
        } else {
            require(!Character.isLowSurrogate(ch)) { "Invalid design name" }
        }
    }
    return name
}
