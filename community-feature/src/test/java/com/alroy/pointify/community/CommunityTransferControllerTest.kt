package com.alroy.pointify.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityTransferControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val source = LocalPublicationSource("reviewed","Arrow")
    private val pointer = CommunityPointer("Arrow",-1,-16777216,28.0,1.5,1.0,0.16,0.12)
    private var creates = 0
    private var resolves = 0
    private var failCreate = false
    private var image: ByteArray? = null
    private var failRead = false
    private var items = listOf(OwnPublication("uid_1",1,"Existing",PublicationStatus.HIDDEN))
    private var nextReadGate: CompletableDeferred<Unit>? = null
    private val studio = object : CommunityStudioBridge {
        override suspend fun listSources() = listOf(source)
        override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload {
            resolves++
            return CommunityDesignPayload(pointer,image)
        }
        override suspend fun openValidatedPreview(design: DownloadedDesign) = Unit
    }
    private val remote = object : CommunityTransferRepository, OwnPublicationsRepository {
        override suspend fun loadOwnPublications(): List<OwnPublication> {
            if (failRead) error("offline")
            val snapshot = items
            val gate = nextReadGate
            nextReadGate = null
            gate?.await()
            return snapshot
        }
        override suspend fun createDraft(slot: Int,request: PublicationRequest,payload: CommunityDesignPayload): String {
            creates++
            if (failCreate) error("unknown result")
            return "uid_" + slot
        }
        override suspend fun uploadDraftIcon(id: String,image: ByteArray) = Unit
        override suspend fun publishDraft(id: String) {
            items = items + OwnPublication(id,id.substringAfterLast('_').toInt(),"Arrow",PublicationStatus.PUBLISHED)
        }
        override suspend fun hideOwnDesign(id: String) = Unit
        override suspend fun downloadPublished(id: String) =
            DownloadedDesign(id,"Arrow","uid",CommunityDesignPayload(pointer,null))
    }
    private val social = object : CommunitySocialRepository {
        override suspend fun loadSocial(designId: String) = DesignSocialState(designId,"creator","viewer",0,false)
        override suspend fun setStar(designId: String,starred: Boolean) = loadSocial(designId)
        override suspend fun saveComment(designId: String,text: String) = loadSocial(designId)
        override suspend fun deleteOwnComment(designId: String) = loadSocial(designId)
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String,ignored: Boolean) = Unit
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    private fun gallery(): CommunityViewModel =
        CommunityViewModel(InMemoryGalleryRepository(emptyList()),social).also {
            it.openPublish()
            it.publication(PublicationDraft(source,"Arrow"))
            it.publication(it.state.value.publication.copy(confirmedPublic=true))
        }

    @Test fun firstPublicationRefreshesPreviouslyEmptyOwnList() = runTest(dispatcher) {
        items = emptyList()
        val gallery = gallery()
        val own = OwnPublicationsController(remote)
        val controller = CommunityTransferController(gallery,studio,remote,remote,own::publicationsChanged)
        own.ensureLoaded(); runCurrent()
        assertTrue(own.state.value.loaded)
        assertTrue(own.state.value.items.isEmpty())
        controller.preparePublication(requireNotNull(publicationRequest(gallery.state.value.publication)))
        runCurrent()
        controller.confirmPublication(1); runCurrent()
        assertEquals(listOf(OwnPublication("uid_1",1,"Arrow",PublicationStatus.PUBLISHED)),own.state.value.items)
        assertEquals(CommunityScreen.GALLERY,gallery.state.value.screen)
        controller.close(); own.close(); gallery.close()
    }

    @Test fun publicationDuringOwnReadQueuesFreshRead() = runTest(dispatcher) {
        items = emptyList()
        val gallery = gallery()
        val own = OwnPublicationsController(remote)
        val controller = CommunityTransferController(gallery,studio,remote,remote,own::publicationsChanged)
        val gate = CompletableDeferred<Unit>()
        nextReadGate = gate
        own.ensureLoaded(); runCurrent()
        assertTrue(own.state.value.busy)
        controller.preparePublication(requireNotNull(publicationRequest(gallery.state.value.publication)))
        runCurrent()
        controller.confirmPublication(1); runCurrent()
        gate.complete(Unit); runCurrent()
        assertEquals("uid_1",own.state.value.items.single().id)
        assertEquals(PublicationStatus.PUBLISHED,own.state.value.items.single().status)
        assertFalse(own.state.value.busy)
        controller.close(); own.close(); gallery.close()
    }

    @Test fun occupiedSlotAndChangedDraftCannotPublish() = runTest(dispatcher) {
        val gallery = gallery()
        val controller = CommunityTransferController(gallery,studio,remote,remote)
        controller.preparePublication(requireNotNull(publicationRequest(gallery.state.value.publication)))
        runCurrent()
        assertEquals((2..10).toList(),controller.state.value.freeSlots)
        controller.confirmPublication(1); runCurrent()
        gallery.publication(gallery.state.value.publication.copy(title="Changed"))
        controller.confirmPublication(2); runCurrent()
        assertEquals(0,creates)
        assertEquals(0,resolves)
        controller.close(); gallery.close()
    }

    @Test fun localImageRejectionShowsSpecificErrorWithoutAmbiguousWrite() = runTest(dispatcher) {
        image = byteArrayOf(1)
        val gallery = gallery()
        val controller = CommunityTransferController(gallery,studio,remote,remote)
        controller.preparePublication(requireNotNull(publicationRequest(gallery.state.value.publication)))
        runCurrent()
        controller.confirmPublication(2); runCurrent()
        assertEquals(1,resolves)
        assertEquals(0,creates)
        assertEquals(CommunityFailure.IMAGE_NOT_ALLOWED,controller.state.value.failure)
        assertNull(controller.state.value.reviewRequired)
        controller.close(); gallery.close()
    }

    @Test fun ambiguousWriteRequiresFreshReadAndConsent() = runTest(dispatcher) {
        val gallery = gallery()
        val controller = CommunityTransferController(gallery,studio,remote,remote)
        val request = requireNotNull(publicationRequest(gallery.state.value.publication))
        controller.preparePublication(request); runCurrent()
        failCreate = true
        controller.confirmPublication(2); runCurrent()
        assertEquals(1,creates)
        assertNotNull(controller.state.value.reviewRequired)
        assertFalse(gallery.state.value.publication.confirmedPublic)
        controller.acknowledgeReview()
        assertNotNull(controller.state.value.reviewRequired)
        failRead = true
        controller.refreshPublications(); runCurrent()
        controller.acknowledgeReview()
        assertNotNull(controller.state.value.reviewRequired)
        failRead = false
        controller.refreshPublications(); runCurrent()
        controller.acknowledgeReview()
        assertNull(controller.state.value.reviewRequired)
        controller.preparePublication(request); runCurrent()
        controller.confirmPublication(2); runCurrent()
        assertEquals(1,creates)
        controller.close(); gallery.close()
    }

    @Test fun disposedControllerRejectsSourceAndPublishCallbacks() = runTest(dispatcher) {
        val gallery = gallery()
        val controller = CommunityTransferController(gallery,studio,remote,remote)
        val request = requireNotNull(publicationRequest(gallery.state.value.publication))
        controller.preparePublication(request); runCurrent()
        controller.close()
        controller.confirmPublication(2); controller.chooseSource()
        controller.refreshPublications(); controller.preparePublication(request)
        runCurrent()
        assertEquals(CommunityTransferUi(),controller.state.value)
        assertEquals(0,creates)
        controller.close(); gallery.close()
    }
}
