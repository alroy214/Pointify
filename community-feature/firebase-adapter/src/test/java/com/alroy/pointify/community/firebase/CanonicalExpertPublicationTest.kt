package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.CommunityTransferRepository
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.PublicationRequest
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class CanonicalExpertPublicationTest {
    private val now = Instant.parse("2026-12-11T00:00:00Z")
    private val digest = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 3))
        .joinToString("") { "%02x".format(it) }

    @Test
    fun recipeSendsOnlyNumericGenerationParameters() {
        val body = ExpertPublishRecipe(subject = 2, animated = true, seed = 24).body(1)
        assertEquals(
            setOf("version", "slot", "format", "subject", "style", "palette", "motion", "seed", "confirmed"),
            body.keys().asSequence().toSet(),
        )
        assertFalse(body.has("payload"))
        assertThrows(IllegalArgumentException::class.java) { ExpertPublishRecipe(8, false, 0) }
    }

    @Test
    fun onlyExactReviewedReceiptCanBePublished() {
        val data = reply()
        val review = ExpertPublishReview.parse(data, "person", 1, false, now)
        val confirmation = review.confirmation("person", review.media, now)
        assertEquals(setOf("receipt", "reviewedSha256", "confirmed"), confirmation.keys().asSequence().toSet())
        assertEquals(digest, confirmation.getString("reviewedSha256"))
        assertThrows(IllegalArgumentException::class.java) { review.confirmation("other", review.media, now) }
        assertThrows(IllegalArgumentException::class.java) {
            review.confirmation("person", review.media, now.plusSeconds(901))
        }
        data.getJSONObject("media").put("payload", "AwIB")
        assertThrows(IllegalArgumentException::class.java) {
            ExpertPublishReview.parse(data, "person", 1, false, now)
        }
    }

    @Test
    fun preparingAnAiCursorDoesNotPublishIt() = runBlocking {
        val calls = mutableListOf<String>()
        val draft = object : CommunityTransferRepository {
            override suspend fun createDraft(slot: Int, request: PublicationRequest, payload: CommunityDesignPayload): String {
                assertEquals(1, slot)
                assertEquals("", request.description)
                assertFalse(payload.hasCustomImage)
                assertEquals(null, payload.expertMedia)
                calls += "private draft"
                return "person_1"
            }

            override suspend fun uploadDraftIcon(id: String, image: ByteArray) = error("No image uploads")
            override suspend fun publishDraft(id: String) = error("No direct publishing")
            override suspend fun hideOwnDesign(id: String) = error("No hide")
            override suspend fun downloadPublished(id: String): DownloadedDesign = error("No download")
        }
        val review = ExpertPublishReview.parse(reply(), "person", 1, false, now)
        val flow = CanonicalExpertPublishFlow(
            draft,
            requestReview = { _, _ -> review.also { calls += "generate" } },
            publishReview = { confirmed, _ -> confirmed.designId.also { calls += "explicit publish" } },
        )
        val prepared = flow.generateForReview(
            1,
            CommunityCategory.OTHER,
            CommunityPointer("Arrow", -1, -2, 32.0, 1.0, 1.0, 0.5, 0.5),
            ExpertPublishRecipe(1, false, 42),
        )
        assertEquals(listOf("private draft", "generate"), calls)
        assertEquals("person_1", flow.confirmPublication(prepared, prepared.media))
        assertEquals(listOf("private draft", "generate", "explicit publish"), calls)
    }

    private fun reply() = JSONObject()
        .put("receipt", "A".repeat(43))
        .put("designId", "person_1")
        .put("expiresAt", now.plusSeconds(900).toString())
        .put(
            "media",
            JSONObject().put("schema", 1).put("mime", "image/png").put("payload", "AQID")
                .put("canvasWidth", 18).put("canvasHeight", 18).put("hotspotX", 0.5)
                .put("hotspotY", 0.5).put("frameCount", 1).put("cycleMs", 0).put("sha256", digest),
        )
}
