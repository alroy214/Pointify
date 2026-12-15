package com.alroy.pointify.designer

import com.alroy.pointify.core.PointerLimits
import java.util.Locale

/** Extract only explicitly described fields. Ambiguous roles are not silently swapped. */
internal object FreeTextSlots {
    private val colors = FreeTextLexicon.colors.flatMap { (rgb, words) ->
        words.split('|').map { it to rgb }
    }.toMap()
    private val colorNames = Regex(
        """#[0-9a-f]{6}(?![0-9a-f])|(?<![\p{L}\p{N}])(?:${colors.keys.sortedByDescending(
            String::length
        ).joinToString("|", transform = Regex::escape)})(?![\p{L}\p{N}])"""
    )
    private val clauses = Regex("""[;,:.!?]""")
    private val dim =
        Regex(
            """(?<![\p{L}\p{N}.])(\d+(?:\.\d+)?|\.\d+)\s*(?:dp|px|pixels?|píxeles?|pixeles?|פיקסלים|פיקסל)(?!\p{L})"""
        )
    private val sizeTerm =
        Regex("""\b(?:size|diameter|whole|overall|diámetro|tamaño)\b|(?:קוטר|גודל)""")
    private val widthTerm = Regex("""\b(?:width|wide|thickness|thick|grosor)\b|עובי""")
    private val hole =
        Regex(
            """\b(?:clear|transparent|empty|open|hollow|see.through)\b|transparente|hueco|חור|חלול|שקוף"""
        )
    private val noOutline =
        Regex(
            """\b(?:unoutlined|without an? outline|no outline|""" +
                """without (?:an? )?(?:border|stroke)|sin (?:borde|contorno))\b|(?:ללא|בלי) (?:מסגרת|קו מתאר)"""
        )
    private const val RIM =
        """(?<!\p{L})(?:rim|edge|contour|perimeter|outline|stroke|border|contorno|borde|perímetro|marco|ו?(?:מסגרת|קו|שוליים))(?!\p{L})"""
    private const val FILL = """(?:fill|inside|interior|overall|relleno|rellena|מילוי|בפנים)"""
    private val colorRimRight = Regex("""^\s*(?:for the\s+)?$RIM(?!\s*#)""")
    private val colorRimLeft =
        Regex("""$RIM\s*(?:(?:de|en|of|color|with|is|in|the|for|בצבע)\s*)?$""")
    private val colorFillRight = Regex("""^\s*$FILL(?!\p{L})""")
    private val colorFillLeft = Regex("""(?:^|\W)$FILL\s*(?:de|en|of|color|with|is|in)?\s*$""")
    private val dimRimLeft = Regex("""$RIM[^,;:.]{0,18}$""")
    private val hebrewColor =
        Regex(
            """(?<!\p{L})ב(?=(?:אדום|אדומה|כחול|כחולה|ירוק|ירוקה|לבן|לבנה|שחור|שחורה|""" +
                """צהוב|צהובה|""" +
                """סגול|סגולה|אפור|ורוד|כתום|טורקיז)(?!\p{L}))"""
        )
    private val opacityTerm = Regex("""opacity|opacidad|אטימות""")
    private const val PERCENT = "%|percent|por ciento|אחוזים|אחוז"
    private val opacityValue = Regex(
        """(\d+)\s*(?:$PERCENT)\s*(?:de\s+)?(?:opacity|opacidad|אטימות)?|""" +
            """(?:opacity|opacidad|אטימות)\s*(?:de[l]?\s+|של\s+)?(\d+)\s*(?:$PERCENT)"""
    )

    private enum class Paint { FILL, OUTLINE }
    private enum class Dimension { SIZE, WIDTH }
    private const val DEFAULT_FILL = "8B5CF6"
    private const val DEFAULT_OUTLINE = "FFFFFF"
    private const val DEFAULT_SIZE = 32
    private const val DEFAULT_OPACITY = .9
    private const val PERCENT_SCALE = 100.0

    fun hasKnownColorCue(term: String): Boolean = colorNames.matches(hebrewColor.replace(term, ""))

    fun isWithinKnownColorCue(text: String, range: IntRange): Boolean =
        colorNames.findAll(text).any { range.first in it.range && range.last in it.range }

    fun parse(text: String, shape: String): LocalBasicIntentModel.Intent? = try {
        buildIntent(text, shape)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun buildIntent(text: String, shape: String): LocalBasicIntentModel.Intent {
        val paint = paintSlots(text, shape)
        val dimensions = dimensionSlots(text)
        val outlineRemoved = noOutline.containsMatchIn(text)
        require(!outlineRemoved || (Paint.OUTLINE !in paint && Dimension.WIDTH !in dimensions))
        val size = dimensions[Dimension.SIZE] ?: DEFAULT_SIZE.toDouble()
        val width =
            dimensions[Dimension.WIDTH]
                ?: if (outlineRemoved) 0.0 else PointerLimits.DEFAULT_STROKE_DP.toDouble()
        val opacity = parseOpacity(text)
        require(size % 1.0 == 0.0)
        require(size.toFloat() in PointerLimits.SIZE)
        require(width.toFloat() in PointerLimits.STROKE)
        require(opacity.toFloat() in PointerLimits.OPACITY)
        return LocalBasicIntentModel.Intent(
            shape,
            paint[Paint.FILL] ?: DEFAULT_FILL,
            paint[Paint.OUTLINE] ?: DEFAULT_OUTLINE,
            size.toInt(),
            width,
            opacity
        )
    }

    private val spriteShapes = mapOf(
        "Arrow" to "arrow",
        "ClassicArrow" to "classic arrow",
        "SlimArrow" to "thin arrow",
        "LinkHand" to "pointing hand",
        "TextBeam" to "vertical bar",
        "Dot" to "dot",
        "Diamond" to "diamond",
        "Ring" to "ring",
        "Cross" to "cross",
        "Triangle" to "triangle"
    )
    private val spriteColors = mapOf(
        "FF0000" to "red",
        "00FF00" to "green",
        "0000FF" to "blue",
        "FFFFFF" to "white",
        "000000" to "black",
        "FFFF00" to "yellow",
        "FFA500" to "orange",
        "8B5CF6" to "purple"
    )

    /** The raster side has its own palette and pixel size. Do not translate unsupported modifiers. */
    fun expertCaption(text: String, shape: String): String? = try {
        buildCaption(text, shape)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun buildCaption(text: String, shape: String): String {
        val subject = requireNotNull(spriteShapes[shape])
        require(!dim.containsMatchIn(text))
        require(!opacityValue.containsMatchIn(text))
        require(!noOutline.containsMatchIn(text))
        val paint = paintSlots(text, shape)
        val fill = paint[Paint.FILL]?.let { requireNotNull(spriteColors[it]) }
        val outline = paint[Paint.OUTLINE]?.let { requireNotNull(spriteColors[it]) }
        val body = listOfNotNull(fill, subject).joinToString(" ")
        return if (outline == null) body else "$body with $outline outline"
    }

    private fun paintSlots(text: String, shape: String): Map<Paint, String> {
        val normalized = hebrewColor.replace(text, "")
        val found = colorNames.findAll(normalized).toList()
        require(normalized.count { it == '#' } == found.count { it.value.startsWith('#') })
        val roles = mutableMapOf<Paint, String>()
        var preceding = 0
        for (match in found) {
            val left = normalized.substring(preceding, match.range.first).split(clauses).last()
            val right = normalized.substring(match.range.last + 1)
            val rim = colorRimLeft.containsMatchIn(left) || colorRimRight.containsMatchIn(right)
            val fill = colorFillLeft.containsMatchIn(left) || colorFillRight.containsMatchIn(right)
            require(!(rim && fill))
            val hollowRing = shape == "Ring" && hole.containsMatchIn(normalized)
            require(rim || fill || !hollowRing)
            val value = if (match.value.startsWith('#')) {
                match.value.drop(1).uppercase(Locale.ROOT)
            } else {
                colors.getValue(match.value)
            }
            require(roles.put(if (rim) Paint.OUTLINE else Paint.FILL, value) == null)
            preceding = match.range.last + 1
        }
        return roles
    }

    private fun dimensionSlots(text: String): Map<Dimension, Double> {
        val measures = dim.findAll(text).toList()
        val role = mutableMapOf<Dimension, Double>()
        for ((i, match) in measures.withIndex()) {
            val leftStart = (match.range.first - 40).coerceAtLeast(
                measures.getOrNull(i - 1)?.range?.last?.plus(1) ?: 0
            )
            val end = match.range.last + 1
            val rightEnd = (end + 18).coerceAtMost(
                measures.getOrNull(i + 1)?.range?.first ?: text.length
            )
            val left = text.substring(leftStart, match.range.first).split(clauses).last()
            val right = text.substring(end, rightEnd).trimStart()
            val slot = measuredRole(left, right, measures.size)
            val value =
                requireNotNull(match.groupValues[1].toDoubleOrNull()?.takeIf(Double::isFinite))
            require(role.put(slot, value) == null)
        }
        return role
    }

    private fun measuredRole(left: String, right: String, count: Int): Dimension {
        val explicitSize = sizeTerm.findAll(left).lastOrNull()?.range?.first ?: -1
        val explicitWidth = widthTerm.findAll(left).lastOrNull()?.range?.first ?: -1
        val rim = dimRimLeft.find(left)?.range?.first ?: -1
        if (widthTerm.find(right)?.range?.first == 0) return Dimension.WIDTH
        val outline = maxOf(explicitWidth, rim)
        return when {
            explicitSize > outline -> Dimension.SIZE
            outline >= 0 -> Dimension.WIDTH
            count == 1 -> Dimension.SIZE
            else -> throw IllegalArgumentException("ambiguous dimension")
        }
    }

    private fun parseOpacity(text: String): Double {
        val matches = opacityValue.findAll(text).toList()
        if (matches.isEmpty()) {
            require(!opacityTerm.containsMatchIn(text))
            return DEFAULT_OPACITY
        }
        val value = requireNotNull(matches.singleOrNull())
        return value.groupValues.drop(1).first(String::isNotEmpty).toInt() / PERCENT_SCALE
    }
}
