package com.alroy.pointify

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicCreatorClientTest {
    private val alias = "a".repeat(32)
    private val revision = "b".repeat(32)
    private val cursor = "c".repeat(32)
    private val otherCursor = "d".repeat(32)
    private val regular = PublicCreatorKind.Regular
    private val expert = PublicCreatorKind.Expert

    @Test
    fun readsChunkedOrFixedBodiesWithinTheSameStrictByteBound() {
        val chunked = creatorContentLength(mapOf("Transfer-Encoding" to listOf("chunked")), 4)
        val fixed = creatorContentLength(mapOf("Content-Length" to listOf("3")), 4)
        val bytes = byteArrayOf(1, 2, 3)
        val chunkedBody = readBoundedCreatorBody(ByteArrayInputStream(bytes), chunked, 4) { true }
        val fixedBody = readBoundedCreatorBody(ByteArrayInputStream(bytes), fixed, 4) { true }
        assertTrue(chunkedBody.contentEquals(bytes))
        assertTrue(fixedBody.contentEquals(bytes))
        val ambiguous = mapOf<String?, List<String>>(
            "Transfer-Encoding" to listOf("chunked"),
            "Content-Length" to listOf("3")
        )
        val duplicate = mapOf<String?, List<String>>("Content-Length" to listOf("3", "3"))
        val inConflict = runCatching { creatorContentLength(ambiguous, 4) }
        val repeated = runCatching { creatorContentLength(duplicate, 4) }
        val oversized =
            runCatching {
                readBoundedCreatorBody(ByteArrayInputStream(ByteArray(5)), null, 4) { true }
            }
        val truncated =
            runCatching { readBoundedCreatorBody(ByteArrayInputStream(bytes), 4, 4) { true } }
        assertTrue(inConflict.isFailure)
        assertTrue(repeated.isFailure)
        assertTrue(oversized.isFailure)
        assertTrue(truncated.isFailure)
    }

    @Test
    fun preservesBothRealKindsAndAppendsOnlyMatchingPositivePage() {
        val first = PublicCreatorPortfolio(
            parse(regular, ids = 1..10, next = cursor),
            parse(expert, ids = 11..11)
        )
        val later = parse(regular, cursor, ids = 12..12)
        val profile = first.append(regular, cursor, later)
        assertEquals("@lunar_otter_1234", profile.name)
        assertEquals(11, profile.regular.markers.size)
        assertEquals(first.regular.markers, profile.regular.markers.take(10))
        assertEquals(PublicCreatorKind.Expert, profile.expert.markers.single().kind)
        assertEquals(null, profile.regular.next)
    }

    @Test
    fun rejectsDifferentRevisionAliasScopeAndEarlyNext() {
        val normal = parse(regular, ids = 1..10, next = cursor)
        val foreignRevision = parse(expert, ids = 20..20, revision = "9".repeat(32))
        assertTrue(runCatching { PublicCreatorPortfolio(normal, foreignRevision) }.isFailure)
        val wrongAlias = wire(expert, cursor = null, ids = 20..20, next = null, revision = revision)
            .put("alias", "9".repeat(32))
        assertTrue(
            runCatching {
                decodePublicCreatorPage(wrongAlias, alias, expert, null)
            }.isFailure
        )
        assertTrue(runCatching { parse(expert, ids = 20..20, next = cursor) }.isFailure)
    }

    @Test
    fun rejectsDuplicateItemsStaleNextAndBytesFromDifferentPublication() {
        val first = PublicCreatorPortfolio(
            parse(regular, ids = 1..10, next = cursor),
            parse(expert, ids = 30..30)
        )
        val duplicate = parse(regular, cursor, ids = 10..10)
        assertTrue(runCatching { first.append(regular, cursor, duplicate) }.isFailure)
        val second = first.append(
            regular,
            cursor,
            parse(regular, cursor, ids = 11..20, next = otherCursor)
        )
        val cycle = parse(regular, otherCursor, ids = 21..30, next = cursor)
        assertTrue(runCatching { second.append(regular, otherCursor, cycle) }.isFailure)

        val original = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 3)
        val digest = MessageDigest.getInstance("SHA-256").digest(original)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertTrue(verifiedPublicCreatorPng(original, digest))
        assertFalse(verifiedPublicCreatorPng(original.copyOf().also { it[8] = 4 }, digest))
    }

    private fun parse(
        kind: PublicCreatorKind,
        cursor: String? = null,
        ids: IntRange,
        next: String? = null,
        revision: String = this.revision
    ): PublicCreatorPage =
        decodePublicCreatorPage(wire(kind, cursor, ids, next, revision), alias, kind, cursor)

    private fun wire(
        kind: PublicCreatorKind,
        cursor: String?,
        ids: IntRange,
        next: String?,
        revision: String
    ): JSONObject {
        val items = JSONArray()
        ids.forEach { number ->
            items.put(
                JSONObject().put("id", "%032x".format(number)).put("kind", kind.wire)
                    .put("title", "Published cursor").put("imageSha256", "1".repeat(64))
                    .put("publishedAt", JSONObject.NULL)
            )
        }
        return JSONObject().put(
            "alias",
            alias
        ).put("name", "@lunar_otter_1234").put("kind", kind.wire)
            .put("revision", revision).put("cursor", cursor ?: JSONObject.NULL).put(
                "next",
                next ?: JSONObject.NULL
            )
            .put("items", items)
    }
}
