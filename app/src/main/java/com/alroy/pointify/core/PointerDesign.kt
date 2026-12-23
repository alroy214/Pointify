package com.alroy.pointify.core

private const val CLASSIC_TIP_X = .18f
private const val CLASSIC_TIP_Y = .10f
private const val SLIM_TIP_X = .20f
private const val SLIM_TIP_Y = .11f
private const val HAND_TIP_X = .47f
private const val HAND_TIP_Y = .10f
private const val DEX_VIEWPORT = 24f
private const val DEX_TIP_X = 4.5f / DEX_VIEWPORT
private const val DEX_TIP_Y = 3.5f / DEX_VIEWPORT

enum class Shape(val label: String, val tipX: Float = .5f, val tipY: Float = .5f) {
    Arrow("Studio arrow", PointerLimits.DEFAULT_HOTSPOT_X, PointerLimits.DEFAULT_HOTSPOT_Y),
    ClassicArrow("Classic arrow", CLASSIC_TIP_X, CLASSIC_TIP_Y),
    SlimArrow("Slim arrow", SLIM_TIP_X, SLIM_TIP_Y),
    LinkHand("Link hand", HAND_TIP_X, HAND_TIP_Y),
    TextBeam("Text beam"),
    Dot("Dot"),
    Diamond("Diamond"),
    Ring("Ring"),
    Cross("Cross"),
    Triangle("Triangle"),
    ModernDex("Modern DeX", DEX_TIP_X, DEX_TIP_Y)
}
enum class MicroPointerStyle { Arrow, Rounded, Dot, Diamond, Saved }

/** App-private reference to existing normalized still art, never a public profile field. */
data class LocalMicroPointerImage(
    val id: String,
    val hotspotX: Float,
    val hotspotY: Float,
    val opacity: Float
) {
    internal fun validated(): LocalMicroPointerImage? {
        val finite = hotspotX.isFinite() && hotspotY.isFinite() && opacity.isFinite()
        if (!finite || !id.matches(privateImageId)) return null
        return copy(
            hotspotX = hotspotX.coerceIn(0f, 1f),
            hotspotY = hotspotY.coerceIn(0f, 1f),
            opacity = opacity.coerceIn(0f, 1f)
        )
    }

    private companion object {
        val privateImageId = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    }
}

internal const val RETAINED_EXPERT_TOKEN_COUNT = 12

/** The original Expert recipe, tied to a specific generated local raster. */
data class RetainedExpertRecipe(
    val imageId: String,
    val rasterSha256: String,
    val seed: Long,
    val tokens: List<Long>,
    val originalRasterSha256: String = rasterSha256
) {
    init {
        require(imageId.matches(Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")))
        require(rasterSha256.matches(Regex("[a-f0-9]{64}")))
        require(originalRasterSha256.matches(Regex("[a-f0-9]{64}")))
        require(seed in 0..MAX_SEED && tokens.size == RETAINED_EXPERT_TOKEN_COUNT)
        val nonZero = tokens.count { it != 0L }
        require(nonZero > 0 && tokens.take(nonZero).all { it in FIRST_TOKEN..LAST_TOKEN })
    }

    private companion object {
        const val MAX_SEED = 0xffff_ffffL
        const val FIRST_TOKEN = 3L
        const val LAST_TOKEN = 10_946L
    }
}

data class PointerDesign(
    val shape: Shape = Shape.Arrow,
    val fill: Int = 0xff4169e1.toInt(),
    val outline: Int = 0xff14274c.toInt(),
    val sizeDp: Float = PointerLimits.DEFAULT_SIZE_DP,
    val strokeDp: Float = PointerLimits.DEFAULT_STROKE_DP,
    val opacity: Float = PointerLimits.MAX_OPACITY,
    val hotspotX: Float = PointerLimits.DEFAULT_HOTSPOT_X,
    val hotspotY: Float = PointerLimits.DEFAULT_HOTSPOT_Y,
    val imageId: String? = null,
    val defaultScale: Float = PointerLimits.DEFAULT_DISPLAY_SCALE,
    val externalScaleOverride: Float? = null,
    val microPointer: Boolean = false,
    val microPointerX: Float? = null,
    val microPointerY: Float? = null,
    val microPointerStyle: MicroPointerStyle = MicroPointerStyle.Arrow,
    val microPointerSavedShape: Shape? = null,
    val microPointerSize: Float = DEFAULT_MICRO_POINTER_SIZE,
    val localMicroPointerImage: LocalMicroPointerImage? = null,
    val expertRecipe: RetainedExpertRecipe? = null
) {
    val externalScale: Float get() = externalScaleOverride ?: defaultScale
    internal val baseSizeDp: Float get() = sizeDp * defaultScale
    internal val baseSizeRange: ClosedFloatingPointRange<Float>
        get() {
            val min = PointerLimits.SIZE.start * defaultScale
            val max = PointerLimits.SIZE.endInclusive * defaultScale
            return min..max
        }
    internal val externalMultiplier: Float get() = externalScale / defaultScale
    internal val externalMultiplierRange: ClosedFloatingPointRange<Float>
        get() {
            val min = PointerLimits.DISPLAY_SCALE.start / defaultScale
            val max = PointerLimits.DISPLAY_SCALE.endInclusive / defaultScale
            return min..max
        }

    internal fun withBaseSizeDp(size: Float): PointerDesign =
        copy(sizeDp = (size / defaultScale).coerceIn(PointerLimits.SIZE))

    internal fun withExternalMultiplier(multiplier: Float): PointerDesign = copy(
        externalScaleOverride = if (multiplier == 1f) {
            null
        } else {
            (multiplier * defaultScale).coerceIn(PointerLimits.DISPLAY_SCALE)
        }
    )

    fun validated() = copy(
        expertRecipe = expertRecipe?.takeIf { it.imageId == imageId },
        microPointerStyle = if (microPointerStyle == MicroPointerStyle.Saved &&
            microPointerSavedShape == null && localMicroPointerImage?.validated() == null
        ) {
            MicroPointerStyle.Arrow
        } else {
            microPointerStyle
        },
        microPointerSavedShape = microPointerSavedShape.takeIf {
            microPointerStyle == MicroPointerStyle.Saved
        },
        localMicroPointerImage = localMicroPointerImage
            ?.takeIf { microPointerStyle == MicroPointerStyle.Saved }?.validated(),
        microPointerSize = microPointerSize.finiteOr(DEFAULT_MICRO_POINTER_SIZE)
            .coerceIn(MICRO_POINTER_SIZE_RANGE),
        defaultScale = defaultScale.finiteOr(PointerLimits.DEFAULT_DISPLAY_SCALE)
            .coerceIn(PointerLimits.DISPLAY_SCALE),
        externalScaleOverride = externalScaleOverride?.takeIf { it.isFinite() }
            ?.coerceIn(PointerLimits.DISPLAY_SCALE),
        sizeDp = sizeDp.finiteOr(PointerLimits.DEFAULT_SIZE_DP).coerceIn(PointerLimits.SIZE),
        strokeDp = strokeDp.finiteOr(
            PointerLimits.DEFAULT_STROKE_DP
        ).coerceIn(PointerLimits.STROKE),
        opacity = opacity.finiteOr(PointerLimits.MAX_OPACITY).coerceIn(PointerLimits.OPACITY),
        hotspotX = hotspotX.finiteOr(
            PointerLimits.DEFAULT_HOTSPOT_X
        ).coerceIn(PointerLimits.HOTSPOT),
        hotspotY = hotspotY.finiteOr(
            PointerLimits.DEFAULT_HOTSPOT_Y
        ).coerceIn(PointerLimits.HOTSPOT)
    )
    fun withShape(value: Shape): PointerDesign = copy(
        shape = value,
        imageId = null,
        hotspotX = value.tipX,
        hotspotY = value.tipY,
        expertRecipe = null
    )

    internal val clickX: Float get() = if (microPointer) {
        MicroPointer.tip(
            1f,
            microPointerX
        )
    } else {
        hotspotX
    }
    internal val clickY: Float get() = if (microPointer) {
        MicroPointer.tip(
            1f,
            microPointerY
        )
    } else {
        hotspotY
    }

    internal fun withClickX(value: Float) =
        if (microPointer) copy(microPointerX = value) else copy(hotspotX = value)

    internal fun withClickY(value: Float) =
        if (microPointer) copy(microPointerY = value) else copy(hotspotY = value)

    fun resetHotspot(): PointerDesign = if (microPointer) {
        copy(microPointerX = null, microPointerY = null)
    } else {
        copy(
            hotspotX = if (imageId == null) shape.tipX else .5f,
            hotspotY = if (imageId == null) shape.tipY else .5f
        )
    }
}
internal const val DEFAULT_MICRO_POINTER_SIZE = .16f
internal val MICRO_POINTER_SIZE_RANGE = 0.08f..0.30f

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
