package com.alroy.pointify.designer

import java.text.Normalizer
import java.util.Locale

internal data class ExpertPromptWord(val display: String, val supported: Boolean)

internal data class ExpertPromptReport(
    val original: String,
    val words: List<ExpertPromptWord>,
    val modelPrompt: String?,
    val overLimit: Boolean = false
)

/** Checks and compiles exactly the same tokens that are sent to the image model. */
internal class ExpertPromptLexicon(
    private val vocabulary: Map<String, Int>,
    private val aliases: Map<String, String>
) {
    fun inspect(text: String): ExpertPromptReport {
        val tokens = word.findAll(text).toList()
        val output = mutableListOf<String>()
        val words = mutableListOf<ExpertPromptWord>()
        var at = 0
        while (at < tokens.size) {
            val group = longestAlias(text, tokens, at)
            val end = group?.end ?: at
            val source = text.substring(tokens[at].range.first, tokens[end].range.last + 1)
            val english = group?.english ?: normalize(source)
            val parts = english.split(' ')
            val valid = parts.all { (vocabulary[it] ?: 0) >= FIRST_WORD_ID }
            words += ExpertPromptWord(source, valid)
            if (valid) output += parts
            at = end + 1
        }
        val overLimit = output.size > MAX_TOKENS
        val ready = words.isNotEmpty() && !overLimit && words.all(ExpertPromptWord::supported)
        return ExpertPromptReport(
            text,
            words,
            output.joinToString(" ").takeIf { ready },
            overLimit
        )
    }

    private fun longestAlias(text: String, tokens: List<MatchResult>, first: Int): Alias? {
        val last = minOf(tokens.lastIndex, first + MAX_ALIAS_WORDS - 1)
        val start = tokens[first].range.first
        for (end in last downTo first) {
            val value = text.substring(start, tokens[end].range.last + 1)
            val key = value.trim().split(spaces).joinToString(" ", transform = ::normalize)
            aliases[key]?.let { return Alias(end, it) }
        }
        return null
    }

    private data class Alias(val end: Int, val english: String)

    companion object {
        private const val FIRST_WORD_ID = 3
        internal const val MAX_TOKENS = 12
        private const val MAX_ALIAS_WORDS = 4
        private val spaces = Regex("\\s+")
        private val accents = Regex("\\p{M}+")
        private val word = Regex("[\\p{L}\\p{N}\\p{M}]+(?:[-'’][\\p{L}\\p{N}\\p{M}]+)*|\\p{So}")

        private fun normalize(text: String): String = accents.replace(
            Normalizer.normalize(
                text.lowercase(Locale.ROOT).replace('’', '\''),
                Normalizer.Form.NFD
            ),
            ""
        )
    }
}
