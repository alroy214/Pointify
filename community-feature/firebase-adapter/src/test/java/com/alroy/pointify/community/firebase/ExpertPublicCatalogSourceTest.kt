package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogCollection
import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.CommunityCategory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ExpertPublicCatalogSourceTest {
    private val query = CatalogQuery(CommunityCategory.CREATIVE, collection = CatalogCollection.EXPERT)

    @Test fun shortEmptyFilteredPageMayContinue() {
        val page = parse(emptyList(), "opaque.next_2")
        assertEquals(emptyList<Any>(), page.designs)
        assertEquals("opaque.next_2", page.next)
    }

    @Test fun validRasterHasCanonicalTitleAndOpaquePaging() {
        val page = parse(listOf(item()), "next.123")
        assertEquals("Expert GIF", page.designs.single().title)
        assertEquals("image/gif", page.designs.single().expertMime)
        assertEquals("", page.designs.single().description)
    }

    @Test fun rejectsMismatchedOrBinaryRowsAndRepeatedPaging() {
        for (row in listOf(
            item().put("hasImage", true), item().put("category", "minimal"),
            item().put("id", "wrong_10"), item().put("imageBytes", "illegal"),
            item().put("mime", "image/jpeg"), item().put("slot", "0"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { parse(listOf(row)) }
        }
        assertThrows(IllegalArgumentException::class.java) { parse(listOf(item(), item())) }
        assertThrows(IllegalArgumentException::class.java) { parse(emptyList(), "old", "old") }
        assertThrows(IllegalArgumentException::class.java) { parse(emptyList(), "https://other.invalid/") }
    }

    @Test fun requiresExactHttpsEndpoint() {
        HttpsExpertPublicCatalogSource("https://pointify.example/v1/community/expert/catalog")
        for (endpoint in listOf(
            "http://pointify.example/v1/community/expert/catalog",
            "https://user@pointify.example/v1/community/expert/catalog",
            "https://pointify.example/elsewhere",
            "https://pointify.example/v1/community/expert/catalog?redirect=other",
        )) {
            assertThrows(IllegalArgumentException::class.java) { HttpsExpertPublicCatalogSource(endpoint) }
        }
    }

    private fun parse(rows: List<JSONObject>, next: String? = null, previous: String? = null) =
        HttpsExpertPublicCatalogSource.parsePage(
            JSONObject().put("items", JSONArray(rows)).put("nextCursor", next ?: JSONObject.NULL),
            query,
            previous,
        )

    private fun item() = JSONObject(
        """{"id":"uid_10","ownerUid":"uid","slot":"10","title":"untrusted title",
        "description":"not displayed","category":"creative","version":1,
        "pointer":{"shape":"Arrow","fill":-1,"outline":-16777216,"size":32,"stroke":1,"opacity":1,"x":0.1,"y":0.1},
        "hasImage":false,"status":"published","rating":0,"mime":"image/gif"}""".trimIndent(),
    )
}
