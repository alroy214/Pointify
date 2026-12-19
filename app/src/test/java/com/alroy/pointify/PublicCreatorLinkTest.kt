package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicCreatorLinkTest {
    private val alias = "0123456789abcdef0123456789abcdef"

    @Test
    fun acceptsTheExactCanonicalPreviewLink() {
        assertEquals(alias, PublicCreatorLink.alias(PublicCreatorLink.url(alias)))
    }

    @Test
    fun rejectsOtherOriginsAndNonCanonicalForms() {
        val valid = PublicCreatorLink.url(alias)
        listOf(
            valid.replace("https://", "http://"),
            valid.replace(PublicCreatorLink.HOST, "example.com"),
            valid.replace(PublicCreatorLink.HOST, PublicCreatorLink.HOST + ":443"),
            valid.replace("/creator/", "/creator/%30"),
            valid.replace(alias, alias.uppercase()),
            valid + "/",
            valid + "?alias=" + alias,
            valid + "#profile"
        ).forEach { assertNull(PublicCreatorLink.alias(it)) }
    }
}
