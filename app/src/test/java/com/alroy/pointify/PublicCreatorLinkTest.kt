package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicCreatorLinkTest {
    private val alias = "0123456789abcdef0123456789abcdef"
    private val host = "alroy214.github.io"

    @Test
    fun acceptsTheExactCanonicalPreviewLink() {
        val canonical = "https://alroy214.github.io/pointify-creator/?creator=$alias"
        assertEquals(canonical, PublicCreatorLink.url(alias))
        assertEquals(alias, PublicCreatorLink.alias(canonical))
    }

    @Test
    fun legacyPreviewLinksStillResolveTheSameAlias() {
        val legacy = "https://pointify-expert-preview.vercel.app/community/creator/$alias"
        assertEquals(alias, PublicCreatorLink.alias(legacy))
        assertNull(PublicCreatorLink.alias("$legacy?creator=$alias"))
    }

    @Test
    fun githubFilesFallbackUsesOnlyTheKnownRepositoryAndApprovedPath() {
        val root = "https://github.com/alroy214/Pointify/tree/main/docs/community-creator-previews/"
        assertEquals(root + alias, PublicCreatorLink.githubFilesUrl(alias))
        assertThrows(IllegalArgumentException::class.java) {
            PublicCreatorLink.githubFilesUrl("$alias/../../")
        }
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
            valid.replace("/pointify-creator/", "/pointify-creator/sub/"),
            valid.replace("/pointify-creator/", "/pointify-creator"),
            valid.replace("?creator=", "/"),
            valid.replace("?creator=", "?%63reator="),
            valid.replace(alias, "%30" + alias.drop(1)),
            valid + "&creator=$alias",
            valid.replace(alias, alias.uppercase()),
            valid + "/",
            valid + "&next=https://example.com",
            valid + "#profile"
        ).forEach { assertNull(PublicCreatorLink.alias(it)) }
    }
}
