package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ExpertRecipeSubmissionTest {
    @Test fun sendsOnlyPinnedNumericFieldsAndCopiesTokens() {
        val tokens = longArrayOf(3, 10946).copyOf(12)
        val submission = ExpertRecipeSubmission(tokens, 0xffff_ffffL, animated = true)
        tokens.fill(0)
        assertEquals(
            mapOf(
                "version" to 2L, "model" to 1L,
                "tokenIds" to longArrayOf(3, 10946).copyOf(12).toList(),
                "seed" to 0xffff_ffffL, "format" to 1L, "motion" to 1L,
                "hotX" to 9L, "hotY" to 9L,
            ),
            submission.fields(),
        )
    }

    @Test fun rejectsMalformedTokensOrSeedBeforeNetwork() {
        for (tokens in listOf(LongArray(12), longArrayOf(3), longArrayOf(3, 0, 5).copyOf(12))) {
            assertThrows(IllegalArgumentException::class.java) {
                ExpertRecipeSubmission(tokens, 0, animated = false)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExpertRecipeSubmission(longArrayOf(3).copyOf(12), -1, animated = false)
        }
    }

    @Test fun encodesStaticPngWithoutAnimation() {
        val fields = ExpertRecipeSubmission(longArrayOf(3).copyOf(12), 0, animated = false).fields()
        assertEquals(0L, fields["format"])
        assertEquals(0L, fields["motion"])
    }
}
