package com.alroy.pointify

import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.ExpertRecipeJob
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertStudioPublicationLinkTest {
    private val receipt = ExpertStudioReceipt(1, "a".repeat(64), "b".repeat(64), "c".repeat(64))

    @Test
    fun restoredExactOwnerRevisionRequiresCurrentJobAndPublicProof() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val localId = UUID.randomUUID().toString()
        try {
            saveExpertStudioLink(context, "synthetic", localId, "revision-1", receipt)
            assertNull(readExpertStudioLink(context, "other", localId, "revision-1"))
            assertNull(readExpertStudioLink(context, "synthetic", localId, "revision-2"))
            val restored =
                checkNotNull(readExpertStudioLink(context, "synthetic", localId, "revision-1"))
            assertEquals(receipt, restored)
            val job = ExpertRecipeJob(receipt.jobId, "published", receipt.publicId)
            assertFalse(
                restored.isPublic({
                    job.copy(id = "d".repeat(64))
                }, { _, _ -> error("wrong job") })
            )
            assertFalse(
                restored.isPublic({
                    job.copy(publicId = "d".repeat(64))
                }, { _, _ -> error("wrong public ID") })
            )
            assertFalse(restored.isPublic({ job }, { _, _ -> false }))
            val offline =
                runCatching { restored.isPublic({ job }, { _, _ -> throw IOException("offline") }) }
            assertTrue(offline.isFailure)
            assertTrue(
                restored.isPublic({ job }, { id, digest ->
                    assertEquals(receipt.publicId, id)
                    assertEquals(receipt.digest, digest)
                    true
                })
            )
        } finally {
            context.getSharedPreferences("owned_publication_links", 0)
                .edit().remove("synthetic:$localId:expert-receipt-v1").apply()
        }
    }

    @Test
    fun ambiguousExpertDispatchBlocksRepeatUntilExactReceiptIsRecovered() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val uid = "synthetic-expert-reservation"
        val other = UUID.randomUUID().toString()
        try {
            reserveExpertStudioPublication(context, uid, id, "revision-1", 100L)
            assertNull(readExpertStudioLink(context, uid, id, "revision-1"))
            assertTrue(
                runCatching {
                    reserveExpertStudioPublication(context, uid, id, "revision-1", 100L)
                }.isFailure
            )
            assertTrue(
                runCatching {
                    reserveExpertStudioPublication(context, uid, id, "edited", 100L)
                }.isFailure
            )
            reserveExpertStudioPublication(context, uid, other, "revision-1", 100L)
            saveExpertStudioLink(context, uid, id, "revision-1", receipt)
            assertEquals(receipt, readExpertStudioLink(context, uid, id, "revision-1"))
            assertTrue(
                runCatching {
                    reserveExpertStudioPublication(context, uid, id, "revision-1", 100L)
                }.isFailure
            )
        } finally {
            context.getSharedPreferences("owned_publication_links", 0).edit()
                .remove("$uid:$id:expert-receipt-v1")
                .remove("$uid:$other:expert-receipt-v1").commit()
        }
    }

    @Test
    fun hideAndRestoreRefreshGuestOnlyAfterConfirmedCurrentOwnerResult() = runBlocking {
        var refreshes = 0
        suspend fun transition(
            wasHidden: Boolean,
            current: () -> Boolean,
            write: suspend (Boolean) -> Boolean
        ): Boolean = confirmExpertVisibilityChange(wasHidden, current, write) { refreshes += 1 }

        val hidden = transition(false, { true }) { requested ->
            assertEquals(0, refreshes)
            assertTrue(requested)
            requested
        }
        assertTrue(hidden)
        assertEquals(1, refreshes)

        val restored = transition(true, { true }) { requested ->
            assertEquals(1, refreshes)
            assertFalse(requested)
            requested
        }
        assertFalse(restored)
        assertEquals(2, refreshes)

        val unchanged = runCatching { transition(false, { true }) { false } }
        val denied = runCatching { transition(false, { true }) { throw IOException("denied") } }
        var writeAttempted = false
        val staleBefore = runCatching {
            transition(false, { false }) {
                writeAttempted = true
                it
            }
        }
        var current = true
        val staleAfter = runCatching {
            transition(false, { current }) { requested ->
                current = false
                requested
            }
        }
        assertTrue(unchanged.isFailure)
        assertTrue(denied.isFailure)
        assertTrue(staleBefore.isFailure)
        assertFalse(writeAttempted)
        assertTrue(staleAfter.isFailure)
        assertEquals(2, refreshes)
    }

    @Test
    fun absentOrDisabledGateKeepsTheExistingStatusRead() = runBlocking {
        assertFalse(firestoreExpertVisibilityRequested(JSONObject()))
        val string = JSONObject("""{"enableFirestoreExpertVisibility":"true"}""")
        assertFalse(firestoreExpertVisibilityRequested(string))
        val disabled = JSONObject("""{"enableFirestoreExpertVisibility":false}""")
        val off = firestoreExpertVisibilityRequested(disabled)
        assertFalse(off)
        assertEquals(
            "existing",
            readExpertStudioUsingGate(off, { "existing" }, { error("unexpected direct read") })
        )
    }

    @Test
    fun selectedNativeVisibilityNeverFallsBackAfterMissingOrDeniedRead() = runBlocking {
        val enabled = firestoreExpertVisibilityRequested(
            JSONObject("""{"enableFirestoreExpertVisibility":true}""")
        )
        assertTrue(enabled)
        val missing = readExpertStudioUsingGate<String>(
            enabled,
            established = { error("unexpected fallback") },
            direct = { null }
        )
        assertNull(missing)
        val denied = runCatching {
            readExpertStudioUsingGate<String>(
                enabled,
                established = { error("unexpected fallback") },
                direct = { throw IOException("direct read denied") }
            )
        }
        assertTrue(denied.exceptionOrNull() is IOException)
    }
}
