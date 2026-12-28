package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertCanonicalQuickShareTest {
    private val source = "a".repeat(64)
    private val digest = "b".repeat(64)
    private val alias = "c".repeat(32)
    private val profile = "d".repeat(64)
    private val stem = "cursor-" + "e".repeat(64)
    private val item = "f".repeat(32)
    private val active = "0".repeat(64)
    private val creator = "@lunar_otter_1234"

    private fun wire() = JSONObject().put("schema", 1).put("publicationId", source).put("sha256", digest)
        .put("alias", alias).put("name", creator).put("stem", stem).put("profileSha256", profile)
        .put("creatorItemId", item)

    private fun proof() = decodeCanonicalExpertShareProof(wire(), source, digest)

    private fun asset(name: String, hash: String) = JSONObject()
        .put("id", if (name.endsWith(".png")) 1 else 2).put("name", name).put("sha256", hash).put("size", 64)

    private fun index() = JSONObject().put("schema", 1).put("release", 1)
        .put("assets", JSONArray().put(asset(stem + ".png", digest)).put(asset(stem + ".pointify", profile)))

    private fun page(): String {
        val base = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
        val png = base + stem + ".png"
        val portable = base + stem + ".pointify"
        return "# Test pointer\n\nType: Expert\n\n[`lunar_otter_1234`](../creators/lunar_otter_1234/)\n\n" +
            "<a href=\"" + png + "\"><img src=\"" + png + "\" alt=\"Test cursor\" width=\"260\"></a>\n\n" +
            "[**Download image**](" + png + ") · [**Download cursor profile**](" + portable + ")\n"
    }

    @Test
    fun exactVersionedProofDoesNotAcceptMixedOrArbitraryLink() {
        val exact = proof()
        assertEquals(creator, exact.creator.name)
        assertEquals(item, exact.creatorItemId)
        assertEquals(
            "https://github.com/alroy214/Pointify/blob/main/docs/community-cursor-library/cursors/" + stem + ".md",
            exact.pageUrl
        )
        val invalid = listOf(
            wire().put("schema", 2), wire().put("publicationId", digest), wire().put("sha256", source),
            wire().put("stem", "https://example.invalid"), wire().put("creatorItemId", source),
            wire().put("profileSha256", "invalid"), wire().put("name", "@unknown"),
            wire().put("url", "https://example.invalid")
        )
        invalid.forEach { candidate ->
            assertTrue(runCatching { decodeCanonicalExpertShareProof(candidate, source, digest) }.isFailure)
        }
    }

    @Test
    fun publicIndexRequiresBothExactAssetsAndNoDuplicateSelectedNames() {
        val exact = proof()
        assertTrue(verifiedPublicSharePair(index(), exact))
        val missing = index().put("assets", JSONArray().put(asset(stem + ".png", digest)))
        assertFalse(verifiedPublicSharePair(missing, exact))
        val otherStem = "cursor-" + "1".repeat(64)
        val digestOnly = JSONArray().put(asset(otherStem + ".png", digest))
            .put(asset(otherStem + ".pointify", profile))
        assertFalse(verifiedPublicSharePair(index().put("assets", digestOnly), exact))
        val duplicate = index()
        duplicate.getJSONArray("assets").put(asset(stem + ".png", digest))
        assertFalse(verifiedPublicSharePair(duplicate, exact))
        val wrongProfile = index()
        wrongProfile.getJSONArray("assets").getJSONObject(1).put("sha256", digest)
        assertFalse(verifiedPublicSharePair(wrongProfile, exact))
    }

    @Test
    fun generatedMarkerPageMustNameExactCreatorAndExactPair() {
        val exact = proof()
        assertTrue(verifiedPublicSharePage(page(), exact))
        assertFalse(verifiedPublicSharePage(page().replace("lunar_otter_1234", "pixel_mouse_6253"), exact))
        assertFalse(verifiedPublicSharePage(page().replace("Type: Expert", "Type: Regular"), exact))
        assertFalse(verifiedPublicSharePage(page().replace(stem, "cursor-" + "1".repeat(64)), exact))
        assertFalse(verifiedPublicSharePage(page() + "[Other](../creators/other/)\n", exact))
    }

    @Test
    fun absentPublicPairNeverWakesCreatorServiceAndIndexIsReusedAcrossTiles() = runBlocking {
        val requests = mutableListOf<String>()
        val missing = index().put("assets", JSONArray())
        val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
            requests += url
            missing.toString()
        }
        assertNull(reader.read(active, proof().creator, false))
        assertNull(reader.read("9".repeat(64), proof().creator, false))
        assertEquals(1, requests.size)
        assertTrue(requests.single().endsWith("asset-index.json"))
    }

    @Test
    fun unchangedProofUsesSingleFlightCacheAndClickRefreshesEveryWitness() = runBlocking {
        val requests = mutableListOf<String>()
        var now = 100L
        var generationItem = item
        val reader = CanonicalExpertShareReader({ now }) { url, _, _ ->
            requests += url
            when {
                url.endsWith("asset-index.json") -> index().toString()
                url.endsWith(".md") -> page()
                else -> wire().put("creatorItemId", generationItem).toString()
            }
        }
        val exact = proof()
        assertEquals(exact, reader.read(active, exact.creator, false))
        assertEquals(exact, reader.read(active, exact.creator, false))
        assertEquals(exact, reader.cached(active, exact.creator))
        assertEquals(3, requests.size)
        assertNull(reader.cached("9".repeat(64), exact.creator))
        generationItem = "1".repeat(32)
        val changed = reader.read(active, exact.creator, true)
        assertEquals(generationItem, changed?.creatorItemId)
        assertFalse(exact == changed)
        assertEquals(6, requests.size)
        now += 31_000L
        assertNull(reader.cached(active, exact.creator))
    }

    @Test
    fun missingOrChangedActiveRecordNeverProducesShareProof() = runBlocking {
        val record = ExpertGuestRecipe(source, "image/png", digest, 0.5, 0.5)
        var projection: String? = null
        var calls = 0
        val lookup: suspend () -> CanonicalExpertShareProof = {
            calls++
            proof()
        }
        assertNull(exactActiveCanonicalExpertShare(record, { projection }, lookup))
        assertEquals(0, calls)
        projection = active
        assertEquals(proof(), exactActiveCanonicalExpertShare(record, { projection }, lookup))
        assertEquals(1, calls)
        assertNull(exactActiveCanonicalExpertShare(record, { projection }) {
            projection = null
            proof()
        })
        projection = active
        assertNull(exactActiveCanonicalExpertShare(record, { projection }) {
            projection = "9".repeat(64)
            proof()
        })
        projection = active
        assertNull(exactActiveCanonicalExpertShare(record, { projection }) {
            val other = ExpertSourceCreator(source, profile, alias, creator)
            proof().copy(creator = other)
        })
    }
}
