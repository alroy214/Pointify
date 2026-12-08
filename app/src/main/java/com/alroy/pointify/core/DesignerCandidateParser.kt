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

    fun parse(raw: String): PointerDesign? = try {
        toDesign(readFields(raw))
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun readFields(raw: String): Map<String, String> {
        require(raw.length <= MAX_OUTPUT)
        val json = raw.trim(' ', '\t', '\r', '\n')
        require(json.startsWith('{') && json.endsWith('}'))
        val fields = mutableMapOf<String, String>()
        for (part in json.substring(1, json.length - 1).split(',')) {
            val match = requireNotNull(field.matchEntire(part))
            val (key, value) = match.destructured
            require(key in keys && key !in fields)
            fields[key] = value
        }
        require(fields.keys == keys)
        return fields
    }

    private fun toDesign(fields: Map<String, String>): PointerDesign {
        val shape = requireNotNull(Shape.entries.firstOrNull { it.name == word(fields, "shape") })
        return PointerDesign(
            shape = shape,
            fill = color(fields, "fillRgb"),
            outline = color(fields, "outlineRgb"),
            sizeDp = bounded(
                fields,
                "sizeDp",
                PointerLimits.SIZE.start.toDouble(),
                PointerLimits.SIZE.endInclusive.toDouble()
            ),
            strokeDp = bounded(
                fields,
                "strokeDp",
                PointerLimits.STROKE.start.toDouble(),
                PointerLimits.STROKE.endInclusive.toDouble()
            ),
            opacity = bounded(
                fields,
                "opacity",
                PointerLimits.MIN_OPACITY_WIRE,
                PointerLimits.MAX_OPACITY.toDouble()
            ),
            hotspotX = shape.tipX,
            hotspotY = shape.tipY
        )
    }

    private fun word(fields: Map<String, String>, key: String): String =
        requireNotNull(quotedWord.matchEntire(fields.getValue(key))).groupValues[1]

    private fun color(fields: Map<String, String>, key: String): Int {
        val token = word(fields, key)
        require(rgb.matches(token))
        return (PointerLimits.OPAQUE_ARGB or token.toLong(PointerLimits.HEX_RADIX)).toInt()
    }

    private fun bounded(
        fields: Map<String, String>,
        key: String,
        min: Double,
        max: Double
    ): Float {
        val token = fields.getValue(key)
        require(number.matches(token))
        val value = requireNotNull(token.toDoubleOrNull())
        require(value.isFinite() && value in min..max)
        return value.toFloat()
    }
}
