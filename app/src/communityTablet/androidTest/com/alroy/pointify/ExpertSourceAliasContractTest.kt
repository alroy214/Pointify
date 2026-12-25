package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertSourceAliasContractTest {
    private val source = "a".repeat(64)
    private val digest = "b".repeat(64)
    private val alias = "c".repeat(32)
    private val creator = "@pixelotter"

    private fun wire() = JSONObject()
        .put("publicationId", source)
        .put("sha256", digest)
        .put("alias", alias)
        .put("name", creator)

    @Test
    fun exactProofUsesExistingInternalRoute() {
        val verified = decodeExpertCreatorSourceAlias(wire(), source, digest, creator)
        assertEquals(alias, verified)
        assertEquals(alias, PublicCreatorLink.alias(PublicCreatorLink.url(verified)))
    }

    @Test
    fun ambiguousOrStaleProofCannotOpenCreator() {
        val invalid = listOf(
            wire().put("publicationId", "d".repeat(64)),
            wire().put("sha256", "d".repeat(64)),
            wire().put("alias", "not-a-public-alias"),
            wire().put("name", "@different"),
            wire().put("ownerUid", "synthetic"),
            wire().apply { remove("alias") }
        )
        invalid.forEach { response ->
            assertTrue(
                runCatching {
                    decodeExpertCreatorSourceAlias(response, source, digest, creator)
                }.isFailure
            )
        }
    }
}
