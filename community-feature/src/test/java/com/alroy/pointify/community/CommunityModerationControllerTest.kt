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
}
