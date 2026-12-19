package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicCreatorLinkTest {
    private val alias = "0123456789abcdef0123456789abcdef"
    private val host = "pointify-expert-preview.vercel.app"

    @Test
    fun acceptsTheExactCanonicalPreviewLink() {
        assertEquals(alias, PublicCreatorLink.alias(PublicCreatorLink.url(alias)))
    }

    @Test
    fun firestoreRequestTargetsOnlyTheExactPublicPreviewPaths() {
        val item = "1234567890abcdef0123456789abcdef"
        val index = "projects/pointify-community-preview/databases/(default)/" +
            "documents/publicCreatorProfiles/" + alias
        assertEquals(index, PublicCreatorLink.publicDocument(alias))
        assertEquals("$index/items/$item", PublicCreatorLink.publicItem(alias, item))
        assertEquals(
            "https://firestore.googleapis.com/v1/$index",
            PublicCreatorLink.firestoreUrl(index)
        )
        assertThrows(IllegalArgumentException::class.java) {
            PublicCreatorLink.publicItem(alias, "$item/other")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicCreatorLink.publicDocument("$alias/other")
        }
    }

    @Test
    fun rejectsOtherOriginsAndNonCanonicalForms() {
        val valid = PublicCreatorLink.url(alias)
        listOf(
            valid.replace("https://", "http://"),
            valid.replace(host, "example.com"),
            valid.replace(host, host + ":443"),
            valid.replace("/creator/", "/creator/%30"),
            valid.replace(alias, alias.uppercase()),
            valid + "/",
            valid + "?alias=" + alias,
            valid + "#profile"
        ).forEach { assertNull(PublicCreatorLink.alias(it)) }
    }
}
