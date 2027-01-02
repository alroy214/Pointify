package com.alroy.pointify.community.firebase

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeExpertOwnerCatalogTest {
    private fun item(id: String = "1".repeat(64)) = JSONObject()
        .put("id", id)
        .put("mime", "image/png")
        .put("sha256", "2".repeat(64))
        .put("hotspotX", 0.1)
        .put("hotspotY", 0.2)

    private fun page(cursor: Any = JSONObject.NULL, vararg records: JSONObject) = JSONObject()
        .put("items", JSONArray(records.toList()))
        .put("nextCursor", cursor)

    @Test fun hiddenEmptyPageMayHaveContinuation() {
        val result = decodeOwnerRecipeCatalogPage(page("3".repeat(64)), "2".repeat(64))
        assertEquals(emptyList<ExpertGuestRecipe>(), result.items)
        assertEquals("3".repeat(64), result.next)
    }

    @Test fun opaqueIdAndDigestSurviveWithoutInventedAttribution() {
        val result = decodeOwnerRecipeCatalogPage(page(JSONObject.NULL, item()), null)
        assertEquals("1".repeat(64), result.items.single().id)
        assertEquals("2".repeat(64), result.items.single().digest)
        assertEquals(null, result.next)
    }

    @Test fun malformedDuplicateAndNonAdvancingResponseAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            decodeOwnerRecipeCatalogPage(page(JSONObject.NULL, item(), item()), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            decodeOwnerRecipeCatalogPage(page("3".repeat(64)), "3".repeat(64))
        }
        assertThrows(IllegalArgumentException::class.java) {
            decodeOwnerRecipeCatalogPage(page(JSONObject.NULL, item().put("ownerUid", "not-authoritative")), null)
        }
    }
}
