package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertVisibilityCommandTest {
    private val reviewed = ExpertRecipeJob(
        "a".repeat(64), "published", "b".repeat(64), individualVisibilityEnabled = true
    )
    private val publicId = requireNotNull(reviewed.publicId)

    @Test
    fun hideAndRepublishKeepTheSameReviewedPublication() {
        val hide = ExpertVisibilityCommand.from(reviewed, hidden = true)
        assertEquals("jobs/${reviewed.id}/hide", hide.path)
        val hidden = hide.confirm("hidden", publicId)
        assertEquals(reviewed.copy(status = "hidden"), hidden)
        val republish = ExpertVisibilityCommand.from(hidden, hidden = false)
        assertEquals("jobs/${reviewed.id}/republish", republish.path)
        assertEquals(reviewed, republish.confirm("published", publicId))
    }

    @Test
    fun invalidOrUnreviewedJobsCannotProduceAnOwnerRequest() {
        rejects { ExpertVisibilityCommand.from(reviewed.copy(status = "ready_for_review"), true) }
        rejects { ExpertVisibilityCommand.from(reviewed.copy(publicId = null), true) }
        rejects { ExpertVisibilityCommand.from(reviewed.copy(id = "../catalog"), true) }
        rejects { ExpertVisibilityCommand.from(reviewed, false) }
        rejects { ExpertVisibilityCommand.from(reviewed.copy(individualVisibilityEnabled = false), true) }
    }

    @Test
    fun responseMustConfirmTheSamePublicationAndRequestedState() {
        val hide = ExpertVisibilityCommand.from(reviewed, hidden = true)
        rejects { hide.confirm("hidden", "c".repeat(64)) }
        rejects { hide.confirm("published", publicId) }
    }

    private fun rejects(block: () -> Unit) {
        assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    }
}
