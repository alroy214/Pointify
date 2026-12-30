package com.alroy.pointify.community

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityModerationControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val design = GalleryDesign("design","creator","Creator","Arrow","",CommunityCategory.CLASSIC,0)
    private val catalog = InMemoryGalleryRepository(listOf(design))
    private val calls = mutableListOf<String>()
    private val social = object : CommunitySocialRepository {
        override suspend fun loadSocial(designId: String) =
            DesignSocialState(designId,"creator","viewer",0,false,
                listOf(CommunityComment("other","Other","Hello"), CommunityComment("viewer","Me","Hi")))
        override suspend fun setStar(designId: String,starred: Boolean) = loadSocial(designId)
        override suspend fun saveComment(designId: String,text: String) = loadSocial(designId)
        override suspend fun deleteOwnComment(designId: String) = loadSocial(designId)
        override suspend fun loadCreator(creatorId: String) = CreatorProfile(creatorId,"Creator","")
        override suspend fun setCreatorIgnored(creatorId: String,ignored: Boolean) {
            calls.add("ignore:" + creatorId)
        }
    }
    private val reports = object : CommunityReportsRepository {
        override suspend fun reportDesign(designId: String,reason: ReportReason,details: String) {
            calls.add("design:" + designId)
        }
        override suspend fun reportComment(designId: String,authorId: String,reason: ReportReason,details: String) {
            calls.add("comment:" + authorId)
        }
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun reportRequiresCurrentTargetAndExplicitConfirmation() = runTest(dispatcher) {
        val gallery = CommunityViewModel(catalog,social)
        val controller = CommunityModerationController(gallery,social,catalog,reports,"viewer")
        gallery.refresh(); runCurrent(); gallery.select("design"); runCurrent()
        controller.chooseReport(ReportTarget("design","viewer"))
        assertNull(controller.state.value.report)
        controller.chooseReport(ReportTarget("design","missing"))
        assertNull(controller.state.value.report)
        controller.chooseReport(ReportTarget("design","other"))
        assertNotNull(controller.state.value.report)
        controller.submitReport(ReportReason.UNSAFE_DESIGN,"")
        controller.submitReport(ReportReason.ABUSE,"free text")
        assertTrue(calls.isEmpty())
        controller.submitReport(ReportReason.ABUSE,""); runCurrent()
        assertEquals(listOf("comment:other"),calls)
        assertTrue(controller.state.value.reportSent)
        controller.submitReport(ReportReason.ABUSE,""); runCurrent()
        assertEquals(1,calls.size)
        controller.close(); gallery.close()
    }

    @Test fun receiptRecoveryKeepsExactReasonAndNeverUsesDirectWriter() = runTest(dispatcher) {
        val receipts = ArrayDeque(
            listOf(ReportReceipt.UNKNOWN, ReportReceipt.RETRY, ReportReceipt.COMPLETED)
        )
        val attempted = mutableListOf<Triple<String, ReportReason, ReportAction>>()
        val receiptRepository = object : CommunityReportsRepository by reports {
            override val usesReportReceipt = true
            override suspend fun submitDesignReport(
                designId: String,
                reason: ReportReason,
                action: ReportAction
            ): ReportReceipt {
                attempted += Triple(designId, reason, action)
                return receipts.removeFirst()
            }
        }
        val gallery = CommunityViewModel(catalog, social)
        val controller = CommunityModerationController(
            gallery,
            social,
            catalog,
            receiptRepository,
            "viewer"
        )
        gallery.refresh(); runCurrent(); gallery.select(design.id); runCurrent()
        controller.chooseReport(ReportTarget(design.id))
        controller.submitReport(ReportReason.SPAM, "")
        controller.submitReport(ReportReason.ABUSE, "")
        runCurrent()
        assertEquals(ReportReceipt.UNKNOWN, controller.state.value.reportReceipt)
        assertFalse(controller.state.value.reportSent)
        controller.dismiss()
        controller.chooseReport(ReportTarget(design.id))
        assertNull(controller.state.value.report)
        assertEquals(ReportReceipt.UNKNOWN, controller.state.value.reportReceipt)
        controller.recoverReportReceipt(); runCurrent()
        assertEquals(ReportReceipt.RETRY, controller.state.value.reportReceipt)
        controller.recoverReportReceipt(); runCurrent()
        assertEquals(ReportReceipt.COMPLETED, controller.state.value.reportReceipt)
        assertEquals(
            listOf(ReportAction.SUBMIT, ReportAction.RECOVER, ReportAction.RECOVER),
            attempted.map { it.third }
        )
        assertTrue(attempted.all { it.first == design.id && it.second == ReportReason.SPAM })
        assertTrue(calls.isEmpty())
        controller.recoverReportReceipt(); runCurrent()
        assertEquals(3, attempted.size)
        controller.close(); gallery.close()
    }

    @Test fun staleSelectionAndClosedControllerCannotWrite() = runTest(dispatcher) {
        val gallery = CommunityViewModel(catalog,social)
        val controller = CommunityModerationController(gallery,social,catalog,reports,"viewer")
        gallery.refresh(); runCurrent(); gallery.select("design"); runCurrent()
        controller.openCreator("creator"); runCurrent()
        assertEquals("creator",controller.state.value.creator?.id)
        gallery.back()
        controller.setIgnored(true); runCurrent()
        assertTrue(calls.isEmpty())
        controller.close()
        gallery.select("design"); runCurrent()
        controller.chooseReport(ReportTarget("design"))
        controller.submitReport(ReportReason.SPAM,""); runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(CommunityModerationUi(),controller.state.value)
        gallery.close()
    }
    @Test fun creatorPagesUseImmutableIdAndLeaveDetailAndFiltersUnchanged() = runTest(dispatcher) {
        val pageToken = object : CatalogCursor {}
        val queries = mutableListOf<Pair<CatalogQuery, CatalogCursor?>>()
        val authorDesign = design.copy(id = "second", title = "Another pointer")
        val scoped = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                queries += query to cursor
                return when (query.creatorId) {
                    null -> CatalogPage(listOf(design), null)
                    design.creatorId -> if (cursor == null) CatalogPage(listOf(design), pageToken)
                        else CatalogPage(listOf(authorDesign), null).also { assertSame(pageToken, cursor) }
                    else -> error("unexpected creator")
                }
            }
        }
        val gallery = CommunityViewModel(scoped, social)
        val controller = CommunityModerationController(gallery, social, scoped, reports, "viewer")
        gallery.refresh(); runCurrent()
        gallery.search("arr")
        gallery.select(design.id); runCurrent()
        val before = gallery.state.value
        controller.openCreator("different-owner"); runCurrent()
        assertNull(controller.state.value.creator)
        controller.openCreator(design.creatorId); runCurrent()
        assertEquals(listOf(design), controller.state.value.creations)
        assertTrue(controller.state.value.canLoadCreations)
        controller.loadCreations(); runCurrent()
        assertEquals(listOf(design, authorDesign), controller.state.value.creations)
        assertFalse(controller.state.value.canLoadCreations)
        assertEquals(listOf(CatalogQuery() to null, CatalogQuery(creatorId = design.creatorId) to null,
            CatalogQuery(creatorId = design.creatorId) to pageToken), queries)
        controller.dismiss()
        assertEquals(before, gallery.state.value)
        controller.close(); gallery.close()
    }

    @Test fun portfolioRowOpensExactDetailAndReturnsWithoutChangingCallerSelection() = runTest(dispatcher) {
        val second = design.copy(id = "another", title = "Another pointer")
        val scopedCatalog = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
                CatalogPage(if (query.creatorId == design.creatorId) listOf(design, second) else listOf(design), null)
        }
        val acted = mutableListOf<String>()
        val scopedSocial = object : CommunitySocialRepository by social {
            override suspend fun loadSocial(designId: String) =
                DesignSocialState(designId, design.creatorId, "viewer", 0, false, reactionsAvailable = true)
            override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
                acted += designId
                return loadSocial(designId).copy(starred = starred, rating = 1)
            }
            override suspend fun setReaction(designId: String, emoji: String?): DesignSocialState {
                acted += designId
                return loadSocial(designId).copy(reaction = emoji)
            }
        }
        val gallery = CommunityViewModel(scopedCatalog, scopedSocial)
        val controller = CommunityModerationController(gallery, scopedSocial, scopedCatalog, reports, "viewer")
        gallery.refresh(); runCurrent(); gallery.select(design.id); runCurrent()
        val before = gallery.state.value
        controller.openCreator(design.creatorId); runCurrent()
        controller.selectCreation("not-in-portfolio"); runCurrent()
        assertNull(controller.state.value.selectedCreationId)
        controller.selectCreation(second.id); runCurrent()
        assertEquals(second.id, controller.state.value.selectedCreationId)
        assertEquals(second.id, controller.state.value.creationSocial?.designId)
        controller.starCreation(true); runCurrent()
        controller.reactCreation(communityReactions.first()); runCurrent()
        assertEquals(listOf(second.id, second.id), acted)
        controller.chooseReport(ReportTarget(design.id))
        assertNull(controller.state.value.report)
        controller.chooseReport(ReportTarget(second.id))
        controller.submitReport(ReportReason.SPAM, ""); runCurrent()
        assertEquals(listOf("design:" + second.id), calls)
        controller.dismiss()
        assertEquals(second.id, controller.state.value.selectedCreationId)
        controller.closeCreation()
        assertNull(controller.state.value.selectedCreationId)
        assertEquals(listOf(design.id, second.id), controller.state.value.creations.map { it.id })
        assertEquals(before, gallery.state.value)
        gallery.back()
        controller.selectCreation(second.id); runCurrent()
        assertNull(controller.state.value.selectedCreationId)
        controller.close(); gallery.close()
    }

    @Test fun verifiedViewerCanRestoreOnlyCurrentHiddenCreatorsWithoutSelectedMarker() = runTest(dispatcher) {
        val hidden = mutableSetOf("creator", "unavailable", "viewer")
        val restored = mutableListOf<String>()
        val scopedCatalog = object : CommunityCatalogRepository by catalog {
            override suspend fun loadIgnoredCreators() = hidden.toSet()
        }
        val scopedSocial = object : CommunitySocialRepository by social {
            override suspend fun loadCreator(creatorId: String): CreatorProfile? =
                if (creatorId == "creator") CreatorProfile(creatorId, "Creator", "") else null
            override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) {
                assertFalse(ignored)
                restored += creatorId
                hidden.remove(creatorId)
            }
        }
        val gallery = CommunityViewModel(scopedCatalog, scopedSocial)
        val controller = CommunityModerationController(gallery, scopedSocial, scopedCatalog, reports, "viewer")
        controller.restoreHiddenCreator("creator"); runCurrent()
        assertTrue(restored.isEmpty())
        controller.openHiddenCreators(); runCurrent()
        assertEquals(
            listOf(HiddenCommunityCreator("creator", "Creator"), HiddenCommunityCreator("unavailable", null)),
            controller.state.value.hiddenCreators,
        )
        controller.restoreHiddenCreator("viewer")
        controller.restoreHiddenCreator("unlisted")
        controller.restoreHiddenCreator("creator"); runCurrent()
        controller.restoreHiddenCreator("creator"); runCurrent()
        assertEquals(listOf("creator"), restored)
        assertEquals(listOf(HiddenCommunityCreator("unavailable", null)), controller.state.value.hiddenCreators)
        controller.restoreHiddenCreator("unavailable"); runCurrent()
        assertEquals(listOf("creator", "unavailable"), restored)
        assertEquals(emptyList<HiddenCommunityCreator>(), controller.state.value.hiddenCreators)
        controller.close(); gallery.close()
    }

    @Test fun signedOutOrClosedControllerCannotOpenOrRestoreHiddenCreators() = runTest(dispatcher) {
        val gallery = CommunityViewModel(catalog, social, canInteract = false)
        val controller = CommunityModerationController(gallery, social, catalog, reports, "viewer")
        controller.openHiddenCreators(); runCurrent()
        assertNull(controller.state.value.hiddenCreators)
        controller.restoreHiddenCreator("creator"); runCurrent()
        assertTrue(calls.isEmpty())
        controller.close()
        controller.openHiddenCreators(); runCurrent()
        assertEquals(CommunityModerationUi(), controller.state.value)
        gallery.close()
    }
}
