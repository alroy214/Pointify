package com.alroy.pointify.community.firebase

import java.security.MessageDigest
import java.util.Base64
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
