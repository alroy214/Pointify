package com.alroy.pointify.designer

import kotlin.math.ln1p

/**
 * Research-only on-device task model. This is a learned sparse text classifier plus typed slot
 * extraction, not a general LLM. No networking, execution or persistent effects.
 */
internal object LocalBasicIntentModel {
    private val letters = Regex("""[\p{L}]+""")
    private val shapes =
        linkedMapOf(
            "Arrow" to "pointer|arrow|diagonal pointer|pointing arrow|flecha|חץ",
            "ClassicArrow" to
                (
                    "classic arrow|traditional windows pointer|" +
                        "old fashioned arrow|retro mouse arrow|" +
                        "flecha clásica|חץ קלאסי|vintage windows pointer"
                    ),
            "SlimArrow" to
                (
                    (
                        "slim arrow|thin elongated pointer|narrow arrow|" +
                            "skinny arrow|slender arrow|"
                        ) +
                        "flecha delgada|flecha fina|flecha estrecha|חץ דק|חץ צר"
                    ),
            "LinkHand" to
                (
                    "hand|index finger|extended finger pointer|hover links|pointing glove|" +
                        "link hand|mano enlace|יד קישור"
                    ),
            "TextBeam" to
                (
                    (
                        "i beam|text selection|text editing|typing caret|" +
                            "insert text|writing caret|"
                        ) +
                        "barra de texto|cuadro de texto|סמן טקסט"
                    ),
            "Dot" to
                (
                    "dot|small disc|solid circle|filled circle|bullet|" +
                        "solid spot|punto|punto sólido|נקודה"
                    ),
            "Diamond" to
                "diamond|small diamond|rhombus|lozenge|rotated square|kite|rombo|מעוין|יהלום",
            "Ring" to
                (
                    "ring|hollow circle|donut|circular outline|open circle|annulus|" +
                        "círculo hueco|anillo|טבעת|עיגול חלול"
                    ),
            "Cross" to
                (
                    "crosshair|cross|cross hair|reticle|target sight|" +
                        "plus sign|cruceta|cruz|כוונת"
                    ),
            "Triangle" to (
                "triangle|triangular|three sided|wedge|" +
                    "triangular pointer|triángulo|משולש"
                ),
            "ModernDex" to
                (
                    "modern dex|samsung dex|desktop experience dex|samsung desktop arrow|" +
                        "flecha samsung dex|חץ סמסונג"
                    )
        )
    private val colors =
        linkedMapOf(
            "808080" to "gray grey gris אפור",
            "FF0000" to "red crimson scarlet rojo roja rojo אדום אדומה",
            "00FF00" to "green lime verde ירוק ירוקה",
            "0000FF" to "blue azure azul כחול כחולה",
            "FFFFFF" to "white snow blanco blanca לבן לבנה",
            "000000" to "black ebony negro negra שחור שחורה",
            "FFFF00" to "yellow amarillo amarilla צהוב צהובה",
            "FFBF00" to "amber ámbar ענבר",
            "FFD700" to "gold golden dorado זהב",
            "FF00FF" to "magenta fuchsia fucsia",
            "00FFFF" to "cyan aqua cian",
            "40E0D0" to "turquoise turquesa טורקיז",
            "000080" to "navy marino",
            "FFA500" to "orange tangerine naranja כתום",
            "8B5CF6" to "purple violet lavender morado violeta סגול",
            "70E5AF" to "mint menta",
            "FF69B4" to "pink rose rosa ורוד"
        )

    private val shapeModels = train(shapes, "|")
    private val colorModels = train(colors, " ")
    private val shapeVocabulary = shapeModels.flatMap { it.counts.keys }.toSet()
    private val colorVocabulary = colorModels.flatMap { it.counts.keys }.toSet()

    private data class Head(val label: String, val counts: Map<String, Int>, val total: Int)

    private fun words(text: String): List<String> = letters
        .findAll(text)
        .map { it.value }
        .filter { it.length > 1 || it == "i" }
        .toList()

    private fun features(tokens: List<String>): List<String> =
        tokens.filter { it.length > 1 } + tokens.zipWithNext { a, b -> "$a $b" }

    private fun train(examples: Map<String, String>, separator: String): List<Head> =
        examples.map { (label, training) ->
            val docs = training.split(separator)
            val counts = mutableMapOf<String, Int>()
            for (doc in docs) {
                features(words(doc)).toSet().forEach { key ->
                    counts[key] = counts.getOrDefault(key, 0) + 1
                }
            }
            Head(label, counts, docs.size)
        }

    private fun infer(models: List<Head>, tokens: List<String>, vocabulary: Set<String>): String? {
        val shown = features(tokens).filter(vocabulary::contains).distinct()
        return ranked(models, shown).firstOrNull()?.takeIf { it.second > MIN_SCORE }?.first
    }

    private fun ranked(models: List<Head>, shown: List<String>): List<Pair<String, Double>> = models
        .map { model ->
            model.label to
                shown.sumOf { token ->
                    val scale = if (token.contains(' ')) BIGRAM_WEIGHT else 1.0
                    ln1p(
                        COUNT_WEIGHT * scale * model.counts.getOrDefault(token, 0) /
                            (1 + model.total)
                    )
                }
        }.sortedByDescending { it.second }

    fun guidedShape(value: String): String? {
        val tokens = words(value)
        val options = shapeOptions(tokens)
        val exact = options.filterValues { docs -> docs.split('|').any { it == value } }
        val shown = features(tokens).filter(shapeVocabulary::contains).distinct()
        val choices = ranked(shapeModels, shown).filter { (label, _) -> label in options }
        val best = choices.firstOrNull()
        return when {
            best == null || best.second <= MIN_SCORE -> null
            exact.size == 1 -> best.first.takeIf(exact::containsKey)
            choices.size > 1 && best.second - choices[1].second < MIN_MARGIN -> null
            else -> best.first
        }
    }

    private fun shapeOptions(tokens: List<String>): Map<String, String> = if (tokens.isEmpty()) {
        emptyMap()
    } else {
        shapes.filterValues { text -> tokens.all(words(text).toSet()::contains) }
    }

    fun guidedColor(value: String): String? {
        val matches = colors.filterValues { docs -> value in docs.split(' ') }
        if (matches.size != 1) return null
        return infer(colorModels, listOf(value), colorVocabulary)?.takeIf(matches::containsKey)
    }

    internal data class Intent(
        val shape: String,
        val fillRgb: String,
        val outlineRgb: String,
        val sizeDp: Int,
        val strokeDp: Double,
        val opacity: Double
    ) {
        // Values come only from the model vocabulary, bounded numeric slots, or strict hex.
        fun wire(): String =
            """{"shape":"$shape","fillRgb":"$fillRgb","outlineRgb":"$outlineRgb","sizeDp":$sizeDp,"strokeDp":$strokeDp,"opacity":$opacity}"""
    }

    private const val BIGRAM_WEIGHT = 3.0
    private const val COUNT_WEIGHT = 10.0
    private const val MIN_SCORE = .5
    private const val MIN_MARGIN = .75
}
