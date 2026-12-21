package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerVisibilityTransitionTest {
    private val snapshot = OwnerVisibilitySnapshot("published", 42, "incarnation", "before", false, null)

    private fun hide(value: OwnerVisibilitySnapshot, at: String, generation: Long? = 42) =
        ownerVisibilityWrite(value, false, generation, at, "delete")

    private fun hidden(write: Map<String, Any>, at: String): OwnerVisibilitySnapshot {
        val proof = write["ownerManualHide"] as Map<*, *>
        return snapshot.copy(
            status = "hidden",
            updatedAt = at,
            proofPresent = true,
            proof = OwnerVisibilityProof(
                proof["prior"] as String,
                proof["generationMs"] as Long?,
                checkNotNull(proof["incarnation"]),
                checkNotNull(proof["hiddenAt"]),
            ),
        )
    }

    @Test
    fun publishedHideRestoreHideUsesFreshProofWithoutChangingPublicationDate() {
        val first = hide(snapshot, "first-hide")
        val hidden = hidden(first, "first-hide")
        val restored = ownerVisibilityWrite(hidden, true, null, "restored", "delete")
        assertEquals(
            mapOf("status" to "published", "ownerManualHide" to "delete", "updatedAt" to "restored"),
            restored,
        )
        val second = hide(snapshot.copy(updatedAt = "restored"), "second-hide")
        assertEquals("second-hide", (second["ownerManualHide"] as Map<*, *>)["hiddenAt"])
        assertEquals("published", ownerVisibilityRestorePrior(hidden(second, "second-hide")))
        assertNull(ownerVisibilityRestorePrior(hidden.copy(updatedAt = "second-hide")))
        assertTrue(listOf(first, restored, second).none { it.containsKey("publishedAt") })
    }

    @Test
    fun wrongGenerationIncarnationOrOldHideTimestampCannotRestore() {
        val current = hidden(hide(snapshot, "hidden-time"), "hidden-time")
        assertNull(ownerVisibilityRestorePrior(current.copy(generationMs = 43)))
        assertNull(ownerVisibilityRestorePrior(current.copy(incarnation = "recreated")))
        assertNull(ownerVisibilityRestorePrior(current.copy(updatedAt = "newer")))
        assertTrue(runCatching { hide(snapshot, "at", 43) }.isFailure)
        assertTrue(runCatching { hide(current, "again-without-restore") }.isFailure)
    }

    @Test
    fun legacyNullGenerationAndDraftPriorRemainSupported() {
        val draft = snapshot.copy(status = "draft", generationMs = null)
        val plan = hide(draft, "legacy", generation = null)
        val current = hidden(plan, "legacy").copy(generationMs = null)
        assertEquals("draft", ownerVisibilityRestorePrior(current))
        assertEquals("draft", ownerVisibilityWrite(current, true, null, "restore", "delete")["status"])
    }
}
