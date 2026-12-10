package com.alroy.pointify.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PublicationCoordinatorTest {
    private val pointer = CommunityPointer("Arrow",-1,-16777216,28.0,1.5,1.0,0.16,0.12)
    private val draft = PublicationDraft(LocalPublicationSource("local","Arrow"),"Arrow",confirmedPublic=true)
    private val calls = mutableListOf<String>()
    private var failAt: String? = null
    private var image: ByteArray? = null
    private var metadata: PublicationRequest? = null
    private fun step(name: String) { calls.add(name); if (failAt == name) error("failed") }
    private val studio = object : CommunityStudioBridge {
        override suspend fun listSources() = listOf(requireNotNull(draft.source))
        override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload {
            step("resolve"); return CommunityDesignPayload(pointer,image)
        }
        override suspend fun openValidatedPreview(design: DownloadedDesign) { step("preview") }
    }
    private val remote = object : CommunityTransferRepository {
        override suspend fun createDraft(slot: Int,request: PublicationRequest,payload: CommunityDesignPayload): String {
            metadata = request
            assertFalse(payload.hasCustomImage)
            step("create"); return "uid_1"
        }
        override suspend fun uploadDraftIcon(id: String,image: ByteArray) { step("upload") }
        override suspend fun publishDraft(id: String) { step("publish") }
        override suspend fun hideOwnDesign(id: String) = Unit
        override suspend fun downloadPublished(id: String): DownloadedDesign {
            step("download"); return DownloadedDesign(id,"Arrow","uid",CommunityDesignPayload(pointer,null))
        }
    }
    private val coordinator = PublicationCoordinator(studio,remote)

    @Test fun successfulPublicationOrdersOperations() = runTest {
        assertEquals(PublicationOutcome.Published("uid_1"),coordinator.publish(1,draft))
        assertEquals(listOf("resolve","create","publish"),calls)
    }
    @Test fun customImageNeverCreatesDraftUploadsOrPublishes() = runTest {
        image = byteArrayOf(1)
        assertEquals(PublicationOutcome.ImageNotAllowed,coordinator.publish(1,draft))
        assertEquals(listOf("resolve"),calls)
    }
    @Test fun arbitraryLocalTitlesAndDescriptionsDoNotReachTheRepository() = runTest {
        coordinator.publish(1,draft.copy(title = "Private title", description = "Do not share"))
        assertEquals("Pointer",metadata?.title)
        assertEquals("",metadata?.description)
    }
    @Test fun ambiguousPublishStillRequiresReviewOfKnownDraft() = runTest {
        failAt = "publish"
        assertEquals(PublicationOutcome.NeedsReview(1,"uid_1",TransferStage.PUBLISH),coordinator.publish(1,draft))
        assertEquals(listOf("resolve","create","publish"),calls)
    }
    @Test fun ambiguousCreateFailureRequiresReviewOfSlot() = runTest {
        failAt = "create"
        assertEquals(PublicationOutcome.NeedsReview(1,null,TransferStage.CREATE_DRAFT),coordinator.publish(1,draft))
        assertEquals(listOf("resolve","create"),calls)
    }
    @Test fun missingConsentStopsBeforeResolving() = runTest {
        try { coordinator.publish(1,draft.copy(confirmedPublic=false)); fail("Consent required") }
        catch (_: IllegalArgumentException) {}
        assertTrue(calls.isEmpty())
    }
    @Test fun cancelledDraftCreationCannotContinueToUploadOrPublish() = runTest {
        val pending = CompletableDeferred<String>()
        val delayedRemote = object : CommunityTransferRepository by remote {
            override suspend fun createDraft(slot: Int, request: PublicationRequest,
                payload: CommunityDesignPayload): String {
                step("create")
                return withContext(NonCancellable) { pending.await() }
            }
        }
        val job = launch { PublicationCoordinator(studio, delayedRemote).publish(1, draft) }
        runCurrent()
        job.cancel()
        pending.complete("uid_1")
        runCurrent()
        assertEquals(listOf("resolve", "create"), calls)
    }

    @Test fun cancelledDownloadCannotOpenLocalPreview() = runTest {
        val pending = CompletableDeferred<DownloadedDesign>()
        val delayedRemote = object : CommunityTransferRepository by remote {
            override suspend fun downloadPublished(id: String): DownloadedDesign {
                step("download")
                return withContext(NonCancellable) { pending.await() }
            }
        }
        val job = launch { PublicationCoordinator(studio, delayedRemote).preview("uid_1") }
        runCurrent()
        job.cancel()
        pending.complete(DownloadedDesign("uid_1","Arrow","uid",CommunityDesignPayload(pointer,null)))
        runCurrent()
        assertEquals(listOf("download"), calls)
    }

    @Test fun downloadedDesignOnlyOpensPreview() = runTest {
        coordinator.preview("uid_1")
        assertEquals(listOf("download","preview"),calls)
    }
}
