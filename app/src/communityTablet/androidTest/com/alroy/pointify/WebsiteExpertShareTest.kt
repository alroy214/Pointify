package com.alroy.pointify

import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebsiteExpertShareTest {
    private val bytes = ByteArray(33).also {
        byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10).copyInto(it)
    }
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private val witness = WebsiteExpertShareWitness(
        "a".repeat(64),
        7,
        "b".repeat(64),
        "image/png",
        digest,
        0.2,
        0.3,
        null
    )

    @Test
    fun exactPublicOpaqueRouteOnlyAfterReadAndDecode() = runBlocking {
        var reads = 0
        var decodes = 0
        val result = exactWebsiteExpertShare(
            witness,
            { witness },
            {
                reads++
                bytes
            },
            {
                decodes++
                true
            }
        )
        assertEquals("https://pointify.web.app/cursor/${witness.opaqueId}", result)
        assertEquals(1, reads)
        assertEquals(1, decodes)
    }

    @Test
    fun wrongIdentityOrStaleBeforeTapNeverReads() = runBlocking {
        listOf(
            null,
            witness.copy(opaqueId = "c".repeat(64)),
            witness.copy(publicationId = "d".repeat(64)),
            witness.copy(digest = "e".repeat(64)),
            witness.copy(hotspotX = 0.4),
            witness.copy(revision = 8),
            witness.copy(publicTitle = "Other")
        ).forEach { current ->
            assertNull(
                exactWebsiteExpertShare(
                    witness,
                    { current },
                    { error("Must not read") },
                    { error("Must not decode") }
                )
            )
        }
    }

    @Test
    fun hiddenOrChangedDuringReadNeverDispatches() = runBlocking {
        var current: WebsiteExpertShareWitness? = witness
        assertNull(
            exactWebsiteExpertShare(
                witness,
                { current },
                {
                    current = null
                    bytes
                },
                { error("Must not decode") }
            )
        )
        current = witness
        assertNull(
            exactWebsiteExpertShare(
                witness,
                { current },
                { bytes },
                {
                    current = witness.copy(revision = 8)
                    true
                }
            )
        )
    }

    @Test
    fun wrongBytesOrUndecodablePngNeverDispatches() = runBlocking {
        val changed = bytes.copyOf().also { it[32] = 1 }
        assertNull(
            exactWebsiteExpertShare(
                witness,
                { witness },
                { changed },
                { error("Must not decode") }
            )
        )
        assertNull(exactWebsiteExpertShare(witness, { witness }, { bytes }, { false }))
    }

    @Test
    fun invalidMimeIdentityOrPathNeverMakesUrl() {
        listOf(
            witness.copy(opaqueId = "https://evil.example/x"),
            witness.copy(opaqueId = "../x"),
            witness.copy(opaqueId = "A".repeat(64)),
            witness.copy(publicationId = "x"),
            witness.copy(mime = "image/gif"),
            witness.copy(revision = -1),
            witness.copy(hotspotY = Double.NaN),
            witness.copy(digest = "x")
        ).forEach {
            assertNull(websiteExpertShareUrl(it))
        }
    }
}
