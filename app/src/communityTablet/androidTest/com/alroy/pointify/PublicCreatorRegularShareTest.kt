package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PublicCreatorRegularShareTest {
    private val alias = "a".repeat(32)
    private val item = "b".repeat(32)
    private val digest = "c".repeat(64)
    private val profile = "d".repeat(64)
    private val stem = "cursor-" + "e".repeat(64)
    private val revision = "f".repeat(32)
    private val name = "@lunar_otter_1234"
    private val date = "2026-12-20T00:00:01.123456789Z"
    private val marker =
        PublicCreatorMarker(item, PublicCreatorKind.Regular, "Vector", digest, date)
    private val rawBase = "https://raw.githubusercontent.com/alroy214/Pointify/main/docs/" +
        "community-cursor-library/"
    private val releaseBase = "https://github.com/alroy214/Pointify/releases/download/" +
        "community-cursor-library/"
    private val metadataBase = "https://api.github.com/repos/alroy214/Pointify/releases/assets/"
    private val proofUrl =
        "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/creator/" +
            alias + "/regular/share-v1/" + item + "/" + digest + "/" + date

    private fun wire() = JSONObject().put("schema", 1).put("alias", alias).put("name", name)
        .put("creatorItemId", item).put("publishedAt", date).put("sha256", digest)
        .put("profileSha256", profile).put("stem", stem).put("revision", revision)

    private fun asset(id: Int, suffix: String, hash: String) =
        JSONObject().put("id", id).put("name", stem + suffix).put("sha256", hash).put("size", 64)

    private fun index() = JSONObject().put("schema", 1).put("release", 1).put(
        "assets",
        JSONArray().put(asset(1, ".png", digest)).put(asset(2, ".pointify", profile))
    )

    private fun metadata(id: Int, suffix: String, hash: String) = JSONObject()
        .put("id", id).put("name", stem + suffix).put("size", 64).put("state", "uploaded")
        .put("digest", "sha256:" + hash).put("browser_download_url", releaseBase + stem + suffix)

    private fun page(): String {
        val png = releaseBase + stem + ".png"
        val portable = releaseBase + stem + ".pointify"
        return "# Vector\n\nType: Regular\n\n" +
            "[`lunar_otter_1234`](../creators/lunar_otter_1234/)\n\n" +
            "<a href=\"" + png + "\"><img src=\"" + png +
            "\" alt=\"Vector\" width=\"260\"></a>\n\n" +
            "[**Download image**](" + png + ") · " +
            "[**Download cursor profile**](" + portable + ")\n"
    }

    private fun responseMap() = mapOf(
        rawBase + "asset-index.json" to index().toString(),
        proofUrl to wire().toString(),
        rawBase + "cursors/" + stem + ".md" to page(),
        metadataBase + "1" to metadata(1, ".png", digest).toString(),
        metadataBase + "2" to metadata(2, ".pointify", profile).toString()
    )

    @Test
    fun selectedWireDateIsRetainedWithoutNormalization() {
        val page = JSONObject().put("alias", alias).put("name", name).put("kind", "regular")
            .put("cursor", JSONObject.NULL).put("revision", revision).put("next", JSONObject.NULL)
            .put(
                "items",
                JSONArray().put(
                    JSONObject().put("id", item).put("kind", "regular").put("title", "Vector")
                        .put("imageSha256", digest).put("publishedAt", date)
                )
            )
        val selected = decodePublicCreatorPage(
            page,
            alias,
            PublicCreatorKind.Regular,
            null
        ).markers.single()
        assertEquals(marker, selected)
        assertEquals(date, selected.publishedAt)
    }

    @Test
    fun acceptsOnlyExactSelectedPublishedIncarnation() {
        val proof = decodeCanonicalRegularShareProof(wire(), alias, name, marker)
        assertEquals(marker, proof.marker)
        assertEquals(revision, proof.revision)
        val invalid = listOf(
            wire().put("alias", revision),
            wire().put("name", "@pixel_otter_0260"),
            wire().put("creatorItemId", alias),
            wire().put("sha256", profile),
            wire().put("publishedAt", "2026-12-20T00:00:01Z"),
            wire().put("stem", "https://example.invalid"),
            wire().put("revision", digest),
            wire().put("url", "https://example.invalid")
        )
        invalid.forEach {
            assertTrue(
                runCatching {
                    decodeCanonicalRegularShareProof(it, alias, name, marker)
                }.isFailure
            )
        }
    }

    @Test
    fun exactReleasePairAndPageRequiredEveryRead() = runBlocking {
        val responses = responseMap().toMutableMap()
        val visited = mutableListOf<String>()
        val reader = CanonicalRegularShareReader { url, _, _ ->
            visited += url
            responses.getValue(url)
        }
        val exact = reader.read(alias, name, marker)
        assertEquals(
            "https://github.com/alroy214/Pointify/blob/main/docs/" +
                "community-cursor-library/cursors/" +
                stem +
                ".md",
            exact?.pageUrl
        )
        assertEquals(responseMap().keys, visited.toSet())
        responses[rawBase + "cursors/" + stem + ".md"] =
            page().replace("Type: Regular", "Type: Expert")
        assertNull(reader.read(alias, name, marker))
        responses[rawBase + "cursors/" + stem + ".md"] = page()
        responses[metadataBase + "2"] = metadata(2, ".pointify", digest).toString()
        assertNull(reader.read(alias, name, marker))
        responses[metadataBase + "2"] = metadata(2, ".pointify", profile).toString()
        responses[proofUrl] = wire().put("revision", alias).toString()
        val changed = reader.read(alias, name, marker)
        assertTrue(changed != exact)
        assertEquals(alias, changed?.revision)
    }

    @Test
    fun malformedProofFieldTypesFailClosedWithoutAssetOrPageReads() = runBlocking {
        val responses = responseMap().toMutableMap()
        val visited = mutableListOf<String>()
        val reader = CanonicalRegularShareReader { url, _, _ ->
            visited += url
            responses.getValue(url)
        }
        for (field in listOf("stem", "profileSha256", "revision")) {
            for (value in listOf(42, JSONObject(), JSONObject.NULL, JSONArray())) {
                responses[proofUrl] = wire().put(field, value).toString()
                visited.clear()
                assertNull(reader.read(alias, name, marker))
                assertEquals(listOf(rawBase + "asset-index.json", proofUrl), visited)
            }
        }
    }

    @Test
    fun freshSelectionAndExactRevisionRequiredBeforeDispatch() {
        val expected = decodeCanonicalRegularShareProof(wire(), alias, name, marker)
        assertTrue(
            shouldDispatchCanonicalRegularShare(expected, expected, marker, true, true, expected)
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(expected, null, marker, true, true, expected)
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(
                expected,
                expected.copy(revision = alias),
                marker,
                true,
                true,
                expected
            )
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(
                expected,
                expected,
                marker.copy(id = alias),
                true,
                true,
                expected
            )
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(expected, expected, null, true, false, null)
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(expected, expected, marker, false, true, expected)
        )
        assertTrue(
            !shouldDispatchCanonicalRegularShare(expected, expected, marker, true, false, expected)
        )
    }

    @Test
    fun missingDateOrPublishedPngCandidateDoesNotContactProof() = runBlocking {
        val visited = mutableListOf<String>()
        val reader = CanonicalRegularShareReader { url, _, _ ->
            visited += url
            JSONObject().put("schema", 1).put("release", 1).put("assets", JSONArray()).toString()
        }
        assertNull(reader.read(alias, name, marker.copy(publishedAt = null)))
        assertTrue(visited.isEmpty())
        assertNull(reader.read(alias, name, marker))
        assertEquals(listOf(rawBase + "asset-index.json"), visited)
    }
}
