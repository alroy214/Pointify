package com.alroy.pointify.community.firebase

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseExpertGuestProjectionTest {
    private val opaque = "a".repeat(64)
    private val canonical = "b".repeat(64)
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/" +
            "x8AAwMCAO+jDlQAAAAASUVORK5CYII="
    )
    private val digest = MessageDigest.getInstance("SHA-256").digest(png)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private val documentPath = "projects/pointify-community-preview/databases/(default)/documents"

    @Test
    fun exactProjectionPreservesCanonicalFavoriteIdentityAndOriginalBytes() {
        val actual = decodeExpertGuestProjection(opaque, document().toString().encodeToByteArray())
        assertEquals(canonical, actual.recipe.id)
        assertEquals(digest, actual.recipe.digest)
        assertArrayEquals(png, actual.bytes)
    }

    @Test
    fun wrongPathMissingDigestAndExtraPrivateFieldsAllFailClosed() {
        val wrongPath = document().put("name", "$documentPath/expertV2PublicMedia/$canonical")
        val wrongDigest = document().apply {
            getJSONObject("fields").put("sha256", field("stringValue", "c".repeat(64)))
        }
        val private = document().apply {
            getJSONObject("fields").put("ownerKey", field("stringValue", "owner"))
        }
        for (invalid in listOf(wrongPath, wrongDigest, private)) {
            val encoded = invalid.toString().encodeToByteArray()
            assertTrue(runCatching { decodeExpertGuestProjection(opaque, encoded) }.isFailure)
        }
    }

    @Test
    fun imagePageRequiresExactShapeAndOnlyLinksAFullPageToOlderCreations() {
        val cursor = "c".repeat(32)
        val ids = (0 until 25).map { it.toString(16).padStart(64, '0') }
        val first = imagePage("latest", ids, field("stringValue", cursor))
        val decoded = decodeExpertGuestImagePage(null, first.toString().encodeToByteArray())
        assertEquals(ExpertGuestImagePage(ids, cursor), decoded)

        val last = imagePage(cursor, ids.take(1), field("nullValue", JSONObject.NULL))
        assertEquals(
            ExpertGuestImagePage(ids.take(1), null),
            decodeExpertGuestImagePage(cursor, last.toString().encodeToByteArray())
        )
        for (invalid in listOf(
            imagePage("latest", ids.take(24), field("stringValue", cursor)),
            imagePage("latest", ids + opaque, field("nullValue", JSONObject.NULL)),
            imagePage("latest", ids.drop(1) + ids.last(), field("nullValue", JSONObject.NULL)),
            imagePage("latest", ids, field("stringValue", "../unrelated")),
            first.put("name", "$documentPath/communityGalleryCandidates/latest")
        )) {
            val bytes = invalid.toString().encodeToByteArray()
            assertTrue(runCatching { decodeExpertGuestImagePage(null, bytes) }.isFailure)
        }
    }

    @Test
    fun creditRequiresExactVisibleMediaAndDoesNotRewriteOldImageRecords() {
        val recipe = decodeExpertGuestProjection(opaque, document().toString().encodeToByteArray()).recipe
        fun credit(): JSONObject = JSONObject()
            .put("name", "$documentPath/communityGalleryExpertCredits/$opaque")
            .put("fields", JSONObject()
                .put("schema", field("integerValue", "1"))
                .put("publicationId", field("stringValue", canonical))
                .put("sha256", field("stringValue", digest))
                .put("title", field("stringValue", "Fixture artwork"))
                .put("creator", field("stringValue", "@pixel_otter_0260")))
        assertEquals(
            ExpertGuestCredit("Fixture artwork", "@pixel_otter_0260"),
            decodeExpertGuestCredit(opaque, recipe, credit().toString().encodeToByteArray())
        )
        val wrong = listOf(
            credit().put("name", "$documentPath/communityGalleryExpertCredits/$canonical"),
            credit().apply { getJSONObject("fields").put("sha256", field("stringValue", "d".repeat(64))) },
            credit().apply { getJSONObject("fields").put("publicationId", field("stringValue", opaque)) },
            credit().apply { getJSONObject("fields").put("creator", field("stringValue", "@unverified_fake_0000")) },
            credit().apply { getJSONObject("fields").put("generation", field("integerValue", "1")) },
            credit().apply { getJSONObject("fields").remove("title") }
        )
        for (row in wrong) {
            assertTrue(runCatching { decodeExpertGuestCredit(opaque, recipe, row.toString().encodeToByteArray()) }.isFailure)
        }
        assertEquals(recipe, decodeExpertGuestProjection(opaque, document().toString().encodeToByteArray()).recipe)
    }

    @Test
    fun individuallyInaccessibleImageDoesNotHideNeighborsOrChangeOrder() = runBlocking {
        val missing = "1".repeat(64)
        val last = "2".repeat(64)
        val first = ExpertGuestRecipe(canonical, "image/png", digest, .25, .0)
        val second = ExpertGuestRecipe("3".repeat(64), "image/png", digest, .0, .0)
        val checked = mutableListOf<String>()
        val page = resolveExpertGuestPageAssets(listOf(opaque, missing, last)) { id ->
            checked += id
            when (id) {
                opaque -> first
                last -> second
                else -> null // exact guest GET 403 or 404
            }
        }
        assertEquals(listOf(first to opaque, second to last), page)
        assertEquals(setOf(opaque, missing, last), checked.toSet())
    }

    private fun imagePage(id: String, ids: List<String>, next: JSONObject): JSONObject =
        JSONObject()
            .put("name", "$documentPath/communityGalleryImagePages/$id")
            .put("fields", JSONObject()
                .put("schema", field("integerValue", "1"))
                .put("ids", field("arrayValue", field(
                    "values", JSONArray(ids.map { field("stringValue", it) })
                )))
                .put("next", next))

    private fun document(): JSONObject = JSONObject()
        .put("name", "$documentPath/communityGalleryExpertAssets/$opaque")
        .put("fields", JSONObject()
            .put("schema", field("integerValue", "1"))
            .put("publicationId", field("stringValue", canonical))
            .put("mime", field("stringValue", "image/png"))
            .put("sha256", field("stringValue", digest))
            .put("hotspotX", field("doubleValue", 0.25))
            .put("hotspotY", field("integerValue", "0"))
            .put("payload", field("bytesValue", Base64.getEncoder().encodeToString(png))))

    private fun field(type: String, value: Any) = JSONObject().put(type, value)
}
