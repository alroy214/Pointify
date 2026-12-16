package com.alroy.pointify.community.firebase

import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class StillOnlyExpertPublicationTest {
    @Test
    fun oldAnimatedReviewCannotOpenAnAuthenticatedPublishSession() = runBlocking {
        val client = ExpertRecipePublicationClient(URI("https://example.invalid")) {
            error("No session or request may be opened for GIF publication")
        }
        val oldReview = ExpertRecipeReview(
            "a".repeat(64), "owner", "image/gif", "b".repeat(64), .5, .5, byteArrayOf(1),
        )
        val error = runCatching { client.confirm(oldReview) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }
}
