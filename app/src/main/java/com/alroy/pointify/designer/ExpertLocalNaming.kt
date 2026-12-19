package com.alroy.pointify.designer

import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.validateProfileName

private const val SUGGESTED_WORD_LIMIT = 3
private val humanWord = Regex("""[\p{L}\p{N}][\p{L}\p{N}\p{M}]*(?:['’][\p{L}\p{N}\p{M}]+)*""")
private val whitespace = Regex("""[\s\p{Z}]+""")

internal fun expertPromptNameHint(original: String): String? = boundedExpertName(
    humanWord.findAll(original).take(SUGGESTED_WORD_LIMIT).joinToString(" ") {
        it.value
    }
)

internal class ExpertLocalName(private val entered: String?, private val suggested: String) {
    val forNew: String get() = entered ?: suggested

    fun forExisting(current: String): String = entered ?: current
}

internal fun expertLocalName(entered: String, hint: String?, fallback: String): ExpertLocalName =
    ExpertLocalName(
        entered = boundedExpertName(entered),
        suggested = boundedExpertName(hint.orEmpty()) ?: validateProfileName(fallback)
    )

private fun boundedExpertName(value: String): String? {
    val plain = value.replace(whitespace, " ").filterNot {
        it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
    }.trim()
    val capped = plain.take(PointerLimits.MAX_NAME_LENGTH).trimEnd()
    val intact = if (capped.lastOrNull()?.isHighSurrogate() ==
        true
    ) {
        capped.dropLast(1).trimEnd()
    } else {
        capped
    }
    return runCatching { validateProfileName(intact) }.getOrNull()
}
