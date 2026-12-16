package com.alroy.pointify.designer

import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.Shape
import java.text.Normalizer
import java.util.Locale

/**
 * Local guided input, intentionally not a loose extraction mode. Unknown fields, unsupported
 * operations and malformed values reject the whole request, even if it contains valid clauses.
 */
internal object GuidedBasicSpec {
    private val phrase = Regex("""[\p{L}]+(?:[ -][\p{L}]+)*""")
    private val hex = Regex("""#[0-9a-f]{6}""")
    private const val AMOUNT = """(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)"""
    private val sizeWithUnit =
        Regex("""($AMOUNT)\s*(?:dp|px|pixels?|píxeles?|pixeles?|פיקסלים|פיקסל)?""")
    private val alphaWithUnit = Regex("""($AMOUNT)\s*(%|percent|por ciento|אחוזים|אחוז)?""")
    private val keys =
        mapOf(
            "shape" to "shape",
            "forma" to "shape",
            "צורה" to "shape",
            "fill" to "fill",
            "relleno" to "fill",
            "מילוי" to "fill",
            "outline" to "outline",
            "borde" to "outline",
            "contorno" to "outline",
            "מסגרת" to "outline",
            "size" to "size",
            "tamaño" to "size",
            "tamano" to "size",
            "גודל" to "size",
            "stroke" to "stroke",
            "grosor" to "stroke",
            "עובי" to "stroke",
            "opacity" to "opacity",
            "opacidad" to "opacity",
            "אטימות" to "opacity"
        )
    private val knownColors =
        mapOf(
            "navy blue" to "000080",
            "navy" to "000080",
            "azul marino" to "000080",
            "midnight blue" to "191970",
            "rust orange" to "B7410E",
            "dark gray" to "404040",
            "dark grey" to "404040",
            "ivory" to "FFFFF0",
            "marfil" to "FFFFF0",
            "שנהב" to "FFFFF0",
            "כתום חלודה" to "B7410E",
            "שחור" to "000000",
            "לבן" to "FFFFFF"
        )
    private val none =
        setOf(
            "none",
            "no outline",
            "unoutlined",
            "no border",
            "sin borde",
            "sin contorno",
            "ninguno",
            "ללא",
            "בלי מסגרת",
            "ללא מסגרת"
        )

    fun read(input: String): LocalBasicIntentModel.Intent? = try {
        convert(readFields(input))
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun readFields(input: String): Map<String, String> {
        require(input.isNotBlank() && input.length <= DesignerCandidateParser.MAX_PROMPT)
        require(input.none(::notPlainText))
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val pieces = normalized.split(';')
        require(pieces.size <= keys.values.toSet().size)
        val fields = mutableMapOf<String, String>()
        pieces.forEach { piece ->
            val parts = piece.split('=', limit = 2)
            require(parts.size == 2)
            val key = requireNotNull(keys[parts.first().trim()])
            val value = parts.last().trim()
            require(value.isNotEmpty() && fields.put(key, value) == null)
        }
        return fields
    }

    private fun notPlainText(char: Char): Boolean =
        char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt()

    private fun convert(fields: Map<String, String>): LocalBasicIntentModel.Intent {
        val shape = requireNotNull(fields["shape"]?.let(::namedShape))
        val fill = fields["fill"]?.let(::requiredColor) ?: DEFAULT_FILL
        val (outline, width) = readOutline(fields)
        val size = fields["size"]?.let(::readSize) ?: DEFAULT_SIZE
        val alpha = fields["opacity"]?.let(::readOpacity) ?: DEFAULT_OPACITY
        return LocalBasicIntentModel.Intent(shape, fill, outline, size, width, alpha)
    }

    private fun readOutline(fields: Map<String, String>): Pair<String, Double> {
        val value = fields["outline"]
        val withoutOutline = value in none
        val outline = value?.takeUnless { withoutOutline }?.let(::requiredColor) ?: DEFAULT_OUTLINE
        val width = fields["stroke"]?.let {
            distance(
                it,
                PointerLimits.STROKE.start.toDouble(),
                PointerLimits.STROKE.endInclusive.toDouble()
            )
        } ?: if (withoutOutline) 0.0 else PointerLimits.DEFAULT_STROKE_DP.toDouble()
        require(!withoutOutline || width == 0.0)
        return outline to width
    }

    private fun readSize(value: String): Int {
        val size =
            distance(
                value,
                PointerLimits.SIZE.start.toDouble(),
                PointerLimits.SIZE.endInclusive.toDouble()
            )
        require(size % 1.0 == 0.0)
        return size.toInt()
    }

    private fun namedShape(value: String): String? {
        if (!phrase.matches(value)) return null
        val builtin = Shape.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
        return builtin?.name ?: LocalBasicIntentModel.guidedShape(value)
    }

    private fun requiredColor(value: String): String = requireNotNull(
        when {
            hex.matches(value) -> value.drop(1).uppercase(Locale.ROOT)
            phrase.matches(value) -> knownColors[value] ?: LocalBasicIntentModel.guidedColor(value)
            else -> null
        }
    )

    private fun distance(value: String, min: Double, max: Double): Double {
        val match = requireNotNull(sizeWithUnit.matchEntire(value))
        return requireNotNull(match.groupValues[1].toDoubleOrNull()?.takeIf { it in min..max })
    }

    private fun readOpacity(value: String): Double {
        val match = requireNotNull(alphaWithUnit.matchEntire(value))
        val input = requireNotNull(match.groupValues[1].toDoubleOrNull())
        val alpha = if (match.groupValues[2].isEmpty()) input else input / PointerLimits.PERCENT
        require(alpha in PointerLimits.MIN_OPACITY_WIRE..PointerLimits.MAX_OPACITY.toDouble())
        return alpha
    }

    private const val DEFAULT_FILL = "8B5CF6"
    private const val DEFAULT_OUTLINE = "FFFFFF"
    private const val DEFAULT_SIZE = 32
    private const val DEFAULT_OPACITY = .9
}
