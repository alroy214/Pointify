package com.alroy.pointify.designer

/** Immutable seed and conditioned tokens captured before an Expert render begins. */
internal class SpriteRecipeV2 private constructor(
    val seed: Long,
    private val conditioned: LongArray
) {
    fun tokens(): LongArray = conditioned.copyOf()

    fun modelPrompt(): LongArray = LongArray(CONDITIONED_TOKENS * 2).also {
        conditioned.copyInto(it)
        it[CONDITIONED_TOKENS] = UNCONDITIONED
    }

    fun noise(): FloatArray {
        var state = seed.toInt()
        return FloatArray(NOISE_SIZE) {
            var sum = 0
            repeat(NOISE_DRAWS) {
                state = state * PCG_MULTIPLIER + PCG_INCREMENT
                val word =
                    ((state ushr ((state ushr STATE_HIGH_SHIFT) + STATE_MIN_ROTATION)) xor state) *
                        HASH_MULTIPLIER
                sum += (word xor (word ushr HASH_XOR_SHIFT)) ushr HASH_SAMPLE_SHIFT
            }
            (sum - NOISE_MEAN) / NOISE_SCALE
        }
    }

    companion object {
        private const val CONDITIONED_TOKENS = 12
        private const val UNCONDITIONED = 2L
        private const val MAX_SEED = 0xffff_ffffL
        private const val NOISE_SIZE = 1024
        private const val FIRST_TOKEN = 3L
        private const val LAST_TOKEN = 10_946L
        private const val STATE_HIGH_SHIFT = 28
        private const val STATE_MIN_ROTATION = 4
        private const val HASH_XOR_SHIFT = 22
        private const val HASH_SAMPLE_SHIFT = 16
        private const val NOISE_DRAWS = 12
        private const val NOISE_MEAN = 393_210
        private const val NOISE_SCALE = 65_536f
        private const val PCG_MULTIPLIER = 747_796_405
        private const val PCG_INCREMENT = -1_403_630_843
        private const val HASH_MULTIPLIER = 277_803_737

        fun capture(seed: Long, prompt: LongArray): SpriteRecipeV2 {
            require(seed in 0..MAX_SEED && prompt.size == CONDITIONED_TOKENS * 2)
            require(prompt[CONDITIONED_TOKENS] == UNCONDITIONED)
            require((CONDITIONED_TOKENS + 1 until prompt.size).all { prompt[it] == 0L })
            val tokens = prompt.copyOfRange(0, CONDITIONED_TOKENS)
            val nonZeroCount = tokens.count { it != 0L }
            require(
                nonZeroCount > 0 && tokens.take(nonZeroCount).all {
                    it in FIRST_TOKEN..LAST_TOKEN
                }
            )
            return SpriteRecipeV2(seed, tokens)
        }
    }
}
