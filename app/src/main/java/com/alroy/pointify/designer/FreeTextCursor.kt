package com.alroy.pointify.designer

import com.alroy.pointify.core.DesignerCandidateParser
import java.text.Normalizer
import java.util.Locale

/** Convert one local description to one editable cursor proposal, never an action. */
internal object FreeTextCursor {
    private const val ANCHORS_PER_SHAPE = 3
    private const val NEGATION_CONTEXT = 28
    private const val MIN_COSINE = .35f
    private const val MIN_MARGIN = .06f
    private val number = Regex("""#[0-9a-f]{6}|\d+(?:\.\d+)?""")
    private val clauseBreak = Regex("""[;,:.!?]""")
    private val shapeWords = FreeTextLexicon.shapes.flatMap { (shape, words) ->
        words.split('|').map { it to shape }
    }.toMap()
    private val shapeTerms = Regex(
        """(?<![\p{L}\p{N}])(?:${shapeWords.keys.sortedByDescending(
            String::length
        ).joinToString("|", transform = Regex::escape)})(?![\p{L}\p{N}])"""
    )
    private val negation = Regex(
        """(?:\b(?:not|no|without|rather than|instead of|sin|ni)|לא(?: לבחור)?|בלי|ללא)\s+"""
    )
    private val negatedTail = Regex(
        negation.pattern + """(?:[\p{L}\p{N}]+\W+){0,3}$"""
    )
    private val triangle = Regex(
        """\b(?:three|3)[- ]sided\s+(?:shape|polygon|figure)\b|""" +
            """\b(?:shape|polygon|figure)\s+with\s+(?:three|3)\s+sides\b|""" +
            """\b(?:forma|pol[ií]gono|figura)\s+(?:con|de)\s+(?:tres|3)\s+lados\b|""" +
            """(?:צורה|מצולע)\s+(?:עם|בעל|בעלת|של)\s+(?:שלוש|שלושה|3)\s+צלעות"""
    )
    private val outOfScope = Regex(
        """\b(?:publish|post|upload|send|email|reset|delete|erase|install|uninstall|""" +
            """read|download|import|execute|share|unplug|change|adjust|""" +
            """brightness|screen|devices?)\b|""" +
            """\b(?:file|gif|png|bitmap|image|photo|photograph|""" +
            """animation|animate|animated|permission|resolution|hdmi|""" +
            """dragon|shark|cat|dog|rocket|turtle|logo|realistic|sparks|wings)\b|""" +
            """\b(?:env[ií]\w*|public\w*|compart\w*|subir|instal\w*|borr\w*|""" +
            """elimin\w*|correo|brillo|pantalla|foto|archivo|perro)\b|""" +
            """(?:לפרסם|להעלות|לשלוח|דואר|לייבא|למחוק|לאפס|הרשאות|תמונה|צילום|בהירות|מסך|קוף)|""" +
            """(?<!\p{L})ו?(?:תשלח|שלח|תשתף|שתף|תפרסם|פרסם|תמחק|מחק|תתקין|התקן|תעלה|העלה|תייבא|ייבא|תאפס|אפס)(?!\p{L})"""
    )
    private val undecided = Regex(
        """\b(?:chosen|decid\w*|elegi\w*|eligi\w*|unselected)\b|(?:החלטתי|בחרתי)"""
    )
    private val slim =
        Regex(
            """\b(?:thin|slim|narrow|skinny|slender|estrecha|delgada|fina)\b|(?<!\p{L})(?:צר|דק)(?!\p{L})"""
        )
    private val hand =
        Regex("""\b(?:hand|finger|glove|mano|dedo)\b|(?<!\p{L})(?:יד|אצבע)(?!\p{L})""")
    private val crosses = Regex("""\b(?:lines|strokes|rayas|trazos|cruz)\b|(?:קווים|פסים|צלב)""")

    private val guidanceToken = Regex("""#[\p{L}\p{N}]+|[\p{L}\p{N}\p{M}]+""")

    /** Explicit parser cues only. An encodable or inferred word is not a confirmed match. */
    fun inspectWords(input: String): List<BasicPromptWord> {
        if (input.length > DesignerCandidateParser.MAX_PROMPT) return emptyList()
        val normalized = normalize(input)
        val sourceAligned = normalized.length == input.length
        val knownShapeCues = if (sourceAligned) shapeTerms.findAll(normalized).toList() else emptyList()
        return guidanceToken.findAll(input).map { token ->
            val term = normalize(token.value)
            val knownShape = if (sourceAligned) {
                knownShapeCues.any { cue ->
                    token.range.first in cue.range && token.range.last in cue.range
                }
            } else {
                shapeTerms.matches(term)
            }
            val knownColor = FreeTextSlots.hasKnownColorCue(term) ||
                (sourceAligned && FreeTextSlots.isWithinKnownColorCue(normalized, token.range))
            val status = when {
                unsupported(term) -> BasicPromptStatus.UNSUPPORTED
                knownShape || knownColor -> BasicPromptStatus.RECOGNIZED
                else -> BasicPromptStatus.UNVERIFIED
            }
            BasicPromptWord(token.value, status)
        }.toList()
    }

    fun candidate(input: String, embed: (String) -> FloatArray?): LocalBasicIntentModel.Intent? {
        val (shape, text) = identify(input, embed) ?: return null
        return FreeTextSlots.parse(text, shape)
    }

    fun expertCaption(input: String, embed: (String) -> FloatArray?): String? {
        val (shape, text) = identify(input, embed) ?: return null
        return FreeTextSlots.expertCaption(text, shape)
    }

    private fun identify(input: String, embed: (String) -> FloatArray?): Pair<String, String>? {
        val (shapes, prompt, whole) = clean(input) ?: return null
        val shape = choose(shapes, prompt, embed)
        val qualified = when {
            shape == "Arrow" && slim.containsMatchIn(prompt) -> "SlimArrow"
            shape == "Cross" && conflictsWithCross(prompt) -> null
            else -> shape
        }
        return qualified?.let { it to whole }
    }

    private fun conflictsWithCross(prompt: String): Boolean =
        hand.containsMatchIn(prompt) && !crosses.containsMatchIn(prompt)

    private fun invalidCharacter(char: Char): Boolean =
        char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt()

    private fun clean(input: String): Triple<Set<String>, String, String>? {
        if (input.isBlank() || input.length > DesignerCandidateParser.MAX_PROMPT ||
            input.any(::invalidCharacter)
        ) {
            return null
        }
        return normalize(input).takeUnless(::unsupported)?.let(::classifyText)
    }

    private fun normalize(input: String): String =
        Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('’', '\'')

    private fun unsupported(text: String): Boolean =
        outOfScope.containsMatchIn(text) || undecided.containsMatchIn(text)

    private fun classifyText(normalized: String): Triple<Set<String>, String, String> {
        val shapes = mutableSetOf<String>()
        val affirmative = normalized.toCharArray()
        shapeTerms.findAll(normalized).forEach { match ->
            if (isNegated(normalized, match.range.first)) {
                match.range.forEach { affirmative[it] = ' ' }
            } else {
                shapes.add(shapeWords.getValue(match.value))
            }
        }
        if (triangle.findAll(normalized).any { !isNegated(normalized, it.range.first) }) {
            shapes.add("Triangle")
        }
        return Triple(shapes, affirmative.concatToString(), normalized)
    }

    private fun isNegated(text: String, at: Int): Boolean = negatedTail.containsMatchIn(
        text.substring((at - NEGATION_CONTEXT).coerceAtLeast(0), at).split(clauseBreak).last()
    )

    private fun choose(
        shapes: Set<String>,
        prompt: String,
        embed: (String) -> FloatArray?
    ): String? {
        if (shapes.isNotEmpty()) return shapes.singleOrNull()
        return prompt.takeUnless(negation::containsMatchIn)
            ?.let { embed(number.replace(it, " ")) }
            ?.let(::bestShape)
    }

    private fun bestShape(output: FloatArray): String? {
        val count = FreeTextLexicon.anchors.size
        if (output.size <= count * ANCHORS_PER_SHAPE || output.any { !it.isFinite() }) return null
        val ranks = (0 until count).map { i ->
            val offset = i * ANCHORS_PER_SHAPE
            (0 until ANCHORS_PER_SHAPE).maxOf { output[offset + it] }
        }
        val best = ranks.indices.maxBy { ranks[it] }
        val competing = ranks.filterIndexed { i, _ -> i != best }.max()
            .coerceAtLeast((count * ANCHORS_PER_SHAPE until output.size).maxOf { output[it] })
        return FreeTextLexicon.anchors[best].takeIf {
            ranks[best] >= MIN_COSINE && ranks[best] - competing >= MIN_MARGIN
        }
    }
}
