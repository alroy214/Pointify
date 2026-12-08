package com.alroy.pointify.core

/** Strict, bounded model response. Returns an unsaved editor candidate, never a profile. */
internal object DesignerCandidateParser {
    const val MAX_PROMPT = 500
    private const val MAX_OUTPUT = 1024
    private val keys = setOf("shape", "fillRgb", "outlineRgb", "sizeDp", "strokeDp", "opacity")
    private val field = Regex("""[ \t\r\n]*"([A-Za-z]+)"[ \t\r\n]*:[ \t\r\n]*(.*?)[ \t\r\n]*""")
    private val quotedWord = Regex(""""([A-Za-z0-9]+)"""")
    private val rgb = Regex("[0-9A-Fa-f]{6}")
    private val number = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    fun parse(raw: String): PointerDesign? {
        if (raw.length > MAX_OUTPUT) return null
        val json = raw.trim(' ', '\t', '\r', '\n')
        if (!json.startsWith('{') || !json.endsWith('}')) return null
        val fields = mutableMapOf<String, String>()
        for (part in json.substring(1, json.length - 1).split(',')) {
            val match = field.matchEntire(part) ?: return null
            val (key, value) = match.destructured
            if (key !in keys || fields.put(key, value) != null) return null
        }
        if (fields.keys != keys) return null
        return toDesign(fields)
    }

    private fun toDesign(fields: Map<String, String>): PointerDesign? {
        fun word(key: String) = quotedWord.matchEntire(fields.getValue(key))?.groupValues?.get(1)
        fun color(key: String): Int? = word(key)?.takeIf(rgb::matches)
            ?.toLongOrNull(PointerLimits.HEX_RADIX)
            ?.let { (PointerLimits.OPAQUE_ARGB or it).toInt() }
        fun bounded(key: String, min: Double, max: Double): Float? {
            val token = fields.getValue(key)
            if (!number.matches(token)) return null
            return token.toDoubleOrNull()?.takeIf { it.isFinite() && it in min..max }?.toFloat()
        }
        val shape = Shape.entries.firstOrNull { it.name == word("shape") } ?: return null
        return PointerDesign(
            shape = shape,
            fill = color("fillRgb") ?: return null,
            outline = color("outlineRgb") ?: return null,
            sizeDp = bounded("sizeDp", PointerLimits.SIZE.start.toDouble(), PointerLimits.SIZE.endInclusive.toDouble())
                ?: return null,
            strokeDp = bounded("strokeDp", PointerLimits.STROKE.start.toDouble(), PointerLimits.STROKE.endInclusive.toDouble())
                ?: return null,
            opacity = bounded("opacity", PointerLimits.MIN_OPACITY_WIRE, PointerLimits.MAX_OPACITY.toDouble())
                ?: return null,
            hotspotX = shape.tipX,
            hotspotY = shape.tipY
        )
    }
}
