package com.alroy.pointify

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityAccountGateway
import com.alroy.pointify.community.CommunityCatalogRepository
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.CommunityModerationController
import com.alroy.pointify.community.CommunityProfileController
import com.alroy.pointify.community.CommunityProfileRepository
import com.alroy.pointify.community.CommunityReportsRepository
import com.alroy.pointify.community.CommunitySocialRepository
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.CommunityTransferController
import com.alroy.pointify.community.CommunityTransferRepository
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CreatorProfile
import com.alroy.pointify.community.DesignSocialState
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.InMemoryGalleryRepository
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.OwnPublicationsController
import com.alroy.pointify.community.OwnPublicationsRepository
import com.alroy.pointify.community.ProfileDraft
import com.alroy.pointify.community.PublicationRequest
import com.alroy.pointify.community.PublicationStatus
import com.alroy.pointify.community.R as CommunityR
import com.alroy.pointify.community.ReportReason
import com.alroy.pointify.core.Appearance
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PreviewCommunityAccountEntryTest {
    @get:Rule
    val compose = createComposeRule()

    private var dispatchAndroidBack: (() -> Unit)? = null

    @Test
    fun guestsCanOpenAndDismissAccountBeforeGalleryLoads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registrations = AtomicInteger()
        val controller = CommunityAccountController(StubGateway(registrations)) {}
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityHostRoute(
                        account = controller,
                        googleAvailable = true,
                        session = null,
                        onOpenGallery = {},
                        onExit = {},
                        preview = { _, _ -> Unit },
                        openFailed = true
                    )
                }
            }
            val label = context.getString(CommunityR.string.community_sign_in)
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_create_account))
                .performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(context.getString(CommunityR.string.community_email))
                .performScrollTo().performTextInput("test@example.invalid")
            compose.onNodeWithText(context.getString(CommunityR.string.community_password))
                .performScrollTo().performTextInput("fixture-password")
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_show_password)
            ).performScrollTo().performClick()
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_hide_password)
            ).assertIsDisplayed()
            val open = context.getString(CommunityR.string.community_create_account)
            compose.onNodeWithText(open).performScrollTo().assertIsEnabled()
            val close = context.getString(CommunityR.string.community_close)
            compose.onNodeWithContentDescription(close).performClick()
            compose.onNodeWithText(label).assertIsDisplayed()
            compose.onNodeWithText(open).assertDoesNotExist()
            assertEquals(0, registrations.get())
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    @Test
    fun verifiedMemberHasOneProfileAndBackRestoresDiscovery() {
        val gateway = StubGateway(AtomicInteger(), AccountIdentity("fixture-owner", true))
        val account = CommunityAccountController(gateway) {}
        val data = ProfileTransferFixture()
        val profile = ProfileRepositoryFixture()
        val social = ProfileSocialFixture()
        val catalog: CommunityCatalogRepository = InMemoryGalleryRepository(
            (1..20).map { index ->
                GalleryDesign(
                    "fixture-$index",
                    "fixture-owner",
                    "",
                    "Fixture pointer $index",
                    "",
                    CommunityCategory.CLASSIC,
                    0
                )
            }
        )
        val gallery = CommunityViewModel(catalog, social)
        val session = CommunityHostControllers(
            gallery,
            CommunityTransferController(gallery, data, data, profile),
            OwnPublicationsController(profile),
            CommunityModerationController(gallery, social, catalog, social, "fixture-owner"),
            CommunityProfileController(profile, data)
        )
        try {
            compose.setContent {
                MaterialTheme { ProfileTestScaffold(account, session) }
            }
            verifyProfileAndBack(gallery)
            verifySignOutAndExit()
        } finally {
            compose.runOnIdle {
                account.close()
                gallery.close()
                session.transfer.close()
                session.ownPublications.close()
                session.moderation.close()
                session.profile?.close()
            }
        }
    }

    @Composable
    private fun ProfileTestScaffold(
        account: CommunityAccountController,
        session: CommunityHostControllers
    ) {
        val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        SideEffect { dispatchAndroidBack = dispatcher?.let { { it.onBackPressed() } } }
        var page by remember { mutableStateOf(Screen.Community) }
        val leave: () -> Unit = { page = Screen.Home }
        BackHandler(enabled = page == Screen.Community, onBack = leave)
        StudioScaffold(
            page = page,
            appearance = Appearance(),
            scrollProgress = 0f,
            visibleSection = Screen.Home,
            transitioningSection = null,
            previewSeconds = 0,
            snackbar = remember { SnackbarHostState() },
            onBack = leave,
            onSelect = {},
            onExpand = {}
        ) { insets, _, _ ->
            if (page == Screen.Community) {
                CommunityHostRoute(
                    account = account,
                    googleAvailable = false,
                    session = session,
                    onOpenGallery = {},
                    onExit = leave,
                    preview = { _, _ -> Unit },
                    modifier = Modifier.padding(insets)
                )
            } else {
                Text("Original Home", Modifier.padding(insets))
            }
        }
    }

    private fun verifyProfileAndBack(gallery: CommunityViewModel) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = context.getString(CommunityR.string.community_my_profile)
        val search = context.getString(CommunityR.string.community_search_loaded)
        val signOut = context.getString(CommunityR.string.community_sign_out)
        val myDesigns = context.getString(CommunityR.string.community_my_designs)
        compose.onNodeWithText(search).performTextReplacement("Fixture")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(RESTORED_GRID_INDEX)
        compose.onNodeWithText("Fixture pointer 9").assertIsDisplayed()
        compose.onNodeWithText(myDesigns).assertDoesNotExist()
        compose.onNodeWithContentDescription(profile).performClick()
        compose.onNodeWithText(myDesigns).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("My fixture publication").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(CommunityR.string.community_profile_edit)
        ).performScrollTo().performClick()
        compose.onNodeWithText(
            context.getString(CommunityR.string.community_save_profile)
        ).performScrollTo().assertIsEnabled()
        compose.onNodeWithText(signOut).performScrollTo().assertIsEnabled()

        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText(context.getString(CommunityR.string.community_profile_edit))
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(CommunityR.string.community_save_profile)
        ).assertDoesNotExist()
        compose.runOnIdle { requireNotNull(dispatchAndroidBack).invoke() }
        compose.onNodeWithContentDescription(profile).assertIsDisplayed()
        compose.onNodeWithText(myDesigns).assertDoesNotExist()
        assertEquals("Fixture", gallery.state.value.gallery.filter.search)
        compose.onNodeWithText("Fixture pointer 9").assertIsDisplayed()
    }

    private fun verifySignOutAndExit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = context.getString(CommunityR.string.community_my_profile)
        val signOut = context.getString(CommunityR.string.community_sign_out)
        val myDesigns = context.getString(CommunityR.string.community_my_designs)
        compose.onNodeWithContentDescription(profile).performClick()
        compose.onNodeWithText(signOut).performScrollTo().performClick()
        compose.onNodeWithText(
            context.getString(CommunityR.string.community_sign_in)
        ).assertIsDisplayed()
        compose.onNodeWithText(myDesigns).assertDoesNotExist()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Original Home").assertIsDisplayed()
    }

    private companion object {
        const val RESTORED_GRID_INDEX = 10
    }

    private class ProfileRepositoryFixture :
        CommunityProfileRepository,
        OwnPublicationsRepository {
        override suspend fun loadOwnPublications(): List<OwnPublication> = listOf(
            OwnPublication("fixture", 1, "My fixture publication", PublicationStatus.PUBLISHED)
        )
        override suspend fun loadMyProfile() =
            ProfileDraft("cosmic_otter_0042", "cosmic_otter_0042")
        override suspend fun saveMyProfile(profile: ProfileDraft) = profile
        override suspend fun hideOwnDesign(id: String) = Unit
    }

    private class ProfileTransferFixture :
        CommunityStudioBridge,
        CommunityTransferRepository {
        override suspend fun listSources() = emptyList<LocalPublicationSource>()
        override suspend fun resolveReviewedSource(sourceId: String) = error("Unused")
        override suspend fun openValidatedPreview(design: DownloadedDesign) = Unit
        override suspend fun createDraft(
            slot: Int,
            request: PublicationRequest,
            payload: CommunityDesignPayload
        ) = error("Unused")
        override suspend fun uploadDraftIcon(id: String, image: ByteArray) = Unit
        override suspend fun publishDraft(id: String) = Unit
        override suspend fun hideOwnDesign(id: String) = Unit
        override suspend fun downloadPublished(id: String) = error("Unused")
    }

    private class ProfileSocialFixture :
        CommunitySocialRepository,
        CommunityReportsRepository {
        override suspend fun loadSocial(designId: String) =
            DesignSocialState(designId, "fixture-owner", "fixture-owner", 0, false)
        override suspend fun setStar(designId: String, starred: Boolean) = error("Unused")
        override suspend fun saveComment(designId: String, text: String) = error("Unused")
        override suspend fun deleteOwnComment(designId: String) = error("Unused")
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
        override suspend fun reportDesign(designId: String, reason: ReportReason, details: String) =
            Unit
        override suspend fun reportComment(
            designId: String,
            authorId: String,
            reason: ReportReason,
            details: String
        ) = Unit
    }

    private class StubGateway(
        private val registrations: AtomicInteger,
        private var identity: AccountIdentity? = null
    ) : CommunityAccountGateway {
        override fun currentIdentity(): AccountIdentity? = identity
        override suspend fun emailSignIn(email: String, password: String) = Unit
        override suspend fun createAccount(email: String, password: String) {
            registrations.incrementAndGet()
        }
        override suspend fun googleSignIn() = Unit
        override suspend fun sendVerification() = Unit
        override suspend fun refreshVerification() = Unit
        override suspend fun resetPassword(email: String) = Unit
        override suspend fun signOut(): Boolean {
            identity = null
            return true
        }
    }
}
