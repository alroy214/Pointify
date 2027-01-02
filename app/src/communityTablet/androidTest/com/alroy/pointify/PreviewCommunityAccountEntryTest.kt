package com.alroy.pointify

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityAccountDestination
import com.alroy.pointify.community.CommunityAccountDialog
import com.alroy.pointify.community.CommunityAccountGateway
import com.alroy.pointify.community.CommunityAccountStatus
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PreviewCommunityAccountEntryTest {
    @get:Rule
    val compose = createComposeRule()

    private var dispatchAndroidBack: (() -> Unit)? = null

    @Test
    fun offlineSampleCreditUsesExactLocalizedLabel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val labels = mapOf(
            "en" to "Sample cursors",
            "he" to "סמני דוגמא",
            "es" to "Cursores de ejemplo"
        )
        labels.forEach { (tag, expected) ->
            val localized = Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            }
            assertEquals(
                expected,
                context.createConfigurationContext(localized)
                    .getString(R.string.ui_community_fixture_credit)
            )
        }
        val credit = context.getString(R.string.ui_community_fixture_credit)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalNativeCommunityHost provides null) {
                    CommunityTabletPage(
                        onExit = {},
                        publication = null,
                        onPublicationHandled = {},
                        openMyShapes = false,
                        onMyShapesHandled = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("community-offline-demo").assertIsDisplayed()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(credit, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(credit, useUnmergedTree = true)[0].assertIsDisplayed()
    }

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
            verifyDedicatedDesigns()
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

    @Test
    fun rtlAccountTabOpensTheOnlyVerifiedProfileEvenWhenCatalogFails() {
        val account = CommunityAccountController(
            StubGateway(AtomicInteger(), AccountIdentity("fixture-owner", true))
        ) {}
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    MaterialTheme { OfflineAccountFixture(account) }
                }
            }
            verifyOfflineAccountJourney()
        } finally {
            compose.runOnIdle { account.close() }
        }
    }

    @Test
    fun accountAvatarFitsAtTheEndOfTheCompactPhoneBar() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                MaterialTheme {
                    Box(Modifier.width(360.dp)) {
                        StudioBottomBar(
                            progress = 5f,
                            activeSection = Screen.Account,
                            select = {},
                            expand = {},
                            accountAvatar = { StudioCommunityAccountAvatar() }
                        )
                    }
                }
            }
        }
        val account = compose.onNodeWithTag("nav-Account")
        val settings = compose.onNodeWithTag("nav-Settings")
        account.assertIsDisplayed().assertIsSelected().assertWidthIsAtLeast(48.dp)
        settings.assertIsDisplayed()
        val accountBounds = account.fetchSemanticsNode().boundsInRoot
        val indicator = compose.onNodeWithTag(
            "navigation-indicator"
        ).fetchSemanticsNode().boundsInRoot
        assertTrue(accountBounds.center.x > settings.fetchSemanticsNode().boundsInRoot.center.x)
        assertTrue(kotlin.math.abs(indicator.center.x - accountBounds.center.x) < 2f)
    }

    @Test
    fun rtlHomeScrollKeepsCapsuleCenteredOnTheSelectedLibraryTab() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme { HomeScrollFixture() }
            }
        }
        compose.onNodeWithTag("nav-Home").assertIsSelected()
        compose.onNodeWithTag(
            "fixture-home-scroll"
        ).performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, 160f)
        }
        val library = compose.onNodeWithTag("nav-Library").assertIsSelected()
            .fetchSemanticsNode().boundsInRoot
        val capsule = compose.onNodeWithTag("navigation-indicator")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(library.center.x - capsule.center.x) < 2f)
    }

    @Composable
    private fun HomeScrollFixture() {
        val scroll = rememberScrollState()
        val geometry = scrollFixtureGeometry
        StudioScaffold(
            page = Screen.Home,
            appearance = Appearance(bottomNavigation = true),
            scrollProgress = geometry.progress(scroll.value),
            visibleSection = homeNavigationSections[geometry.active(scroll.value)],
            transitioningSection = null,
            previewSeconds = 0,
            snackbar = remember { SnackbarHostState() },
            onBack = {},
            onSelect = {},
            onExpand = {},
            accountAvatar = { StudioCommunityAccountAvatar() }
        ) { insets, _, _ ->
            Box(
                Modifier.padding(insets).fillMaxWidth().height(240.dp)
                    .verticalScroll(scroll).testTag("fixture-home-scroll")
            ) {
                Box(Modifier.height(1_000.dp))
            }
        }
    }

    private fun verifyOfflineAccountJourney() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = context.getString(CommunityR.string.community_my_profile)
        val signOut = context.getString(CommunityR.string.community_sign_out)
        val expand = context.getString(
            R.string.a11y_expand_section,
            context.getString(R.string.community_host_title)
        )
        val account = compose.onNodeWithTag("nav-Account")
        val settings = compose.onNodeWithTag("nav-Settings")
        assertTrue(
            account.fetchSemanticsNode().boundsInRoot.center.x <
                settings.fetchSemanticsNode().boundsInRoot.center.x
        )
        compose.onNodeWithTag("home-community-showcase").assertIsDisplayed()
        compose.onNodeWithText(profile).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.community_home_open)).assertDoesNotExist()
        compose.onNodeWithContentDescription(expand).performClick()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
        compose.onNodeWithContentDescription(profile).assertDoesNotExist()
        account.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        account.assertIsSelected()
        compose.onNodeWithText(signOut).assertIsDisplayed()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
        account.performTouchInput { click() }
        compose.onNodeWithTag("community-account-settings").performClick()
        settings.assertIsSelected()
        account.performTouchInput { click() }
        compose.onNodeWithText(signOut).performClick()
        settings.assertIsSelected()
        compose.onNodeWithText(context.getString(CommunityR.string.community_email))
            .assertDoesNotExist()
    }

    @Test
    fun signedOutAccountTabOpensLoginOverDiscoveryAndOnlyNavigatesAfterSignIn() {
        val account = CommunityAccountController(StubGateway(AtomicInteger())) {}
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    MaterialTheme { OfflineAccountFixture(account) }
                }
            }
            verifyGuestAccountJourney()
        } finally {
            compose.runOnIdle { account.close() }
        }
    }

    private fun verifyGuestAccountJourney() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val expand = context.getString(
            R.string.a11y_expand_section,
            context.getString(R.string.community_host_title)
        )
        compose.onNodeWithContentDescription(expand).performClick()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
        val account = compose.onNodeWithTag("nav-Account")
        account.performTouchInput { click() }
        val email = compose.onNodeWithText(context.getString(CommunityR.string.community_email))
        email.performScrollTo().assertIsDisplayed()
        val dialogBounds = compose.onNodeWithTag(
            "community-account-dialog"
        ).fetchSemanticsNode().boundsInRoot
        val maxDialogWidth = with(compose.density) { 440.dp.toPx() }
        assertTrue(dialogBounds.width <= maxDialogWidth + 1f)
        compose.onNodeWithContentDescription(context.getString(CommunityR.string.community_close))
            .performClick()
        email.assertDoesNotExist()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
        account.performTouchInput { click() }
        email.performScrollTo().performTextInput("test@example.invalid")
        compose.onNodeWithText(context.getString(CommunityR.string.community_password))
            .performScrollTo().performTextInput("fixture-password")
        val signIn = context.getString(CommunityR.string.community_sign_in)
        compose.onNode(hasClickAction() and hasText(signIn)).performScrollTo().performClick()
        account.assertIsSelected()
        compose.onNodeWithText(context.getString(CommunityR.string.community_sign_out))
            .assertIsDisplayed()
        email.assertDoesNotExist()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
    }

    @Composable
    private fun OfflineAccountFixture(account: CommunityAccountController) {
        var screen by remember { mutableStateOf(Screen.Home) }
        val status by account.state.collectAsState()
        val entry = rememberStudioAccountEntry(status.status == CommunityAccountStatus.SIGNED_OUT)
        val select: (Screen) -> Unit = {
            if (it == Screen.Account) {
                entry.request()
            } else {
                entry.close()
                screen = it
            }
        }
        val accountContent: (@Composable () -> Unit)? = if (entry.showsAccount) {
            {
                CommunityAccountDestination(
                    account,
                    false,
                    null,
                    preview = { _, _ -> },
                    close = { entry.close() },
                    settingsLabel = stringResource(R.string.ui_settings),
                    onSettings = { select(Screen.Settings) },
                    expandableDesigns = true
                )
            }
        } else {
            null
        }
        StudioScaffold(
            page = if (entry.showsAccount) Screen.Account else screen,
            appearance = Appearance(bottomNavigation = true),
            scrollProgress = 0f,
            visibleSection = screen,
            transitioningSection = null,
            previewSeconds = 0,
            snackbar = remember { SnackbarHostState() },
            onBack = { select(Screen.Home) },
            onSelect = select,
            onExpand = select,
            accountAvatar = { StudioCommunityAccountAvatar() },
            accountContent = accountContent
        ) { insets, _, _ ->
            OfflineAccountOrigin(screen, account, select, Modifier.padding(insets))
        }
        if (entry.showsSignIn) {
            CommunityAccountDialog(
                account,
                googleAvailable = false,
                entry::close
            )
        }
    }

    @Composable
    private fun OfflineAccountOrigin(
        screen: Screen,
        account: CommunityAccountController,
        select: (Screen) -> Unit,
        modifier: Modifier
    ) {
        Column(modifier) {
            if (screen == Screen.Home) {
                CommunityHomeShowcase { select(Screen.Community) }
            } else if (screen == Screen.Community) {
                CommunityHostRoute(
                    account,
                    false,
                    null,
                    onOpenGallery = {},
                    onExit = {},
                    preview = { _, _ -> },
                    openFailed = true,
                    showAccountEntry = false
                )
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
        var dedicatedAccount by remember { mutableStateOf(false) }
        val leave: () -> Unit = { page = Screen.Home }
        BackHandler(enabled = page == Screen.Community && !dedicatedAccount, onBack = leave)
        StudioScaffold(
            page = if (dedicatedAccount) Screen.Account else page,
            appearance = Appearance(),
            scrollProgress = 0f,
            visibleSection = Screen.Home,
            transitioningSection = null,
            previewSeconds = 0,
            snackbar = remember { SnackbarHostState() },
            onBack = { if (dedicatedAccount) dedicatedAccount = false else leave() },
            onSelect = {},
            onExpand = { if (it == Screen.Account) dedicatedAccount = true },
            accountAvatar = { StudioCommunityAccountAvatar() },
            accountContent = if (dedicatedAccount) {
                {
                    CommunityAccountDestination(
                        account,
                        googleAvailable = false,
                        session = session,
                        preview = { _, _ -> Unit },
                        close = { dedicatedAccount = false },
                        settingsLabel = null,
                        onSettings = {},
                        expandableDesigns = true,
                        accountBackup = {
                            Text("Fixture backup", Modifier.testTag("fixture-account-backup"))
                        }
                    )
                }
            } else {
                null
            }
        ) { insets, _, _ ->
            if (page == Screen.Community) {
                CommunityHostRoute(
                    account = account,
                    googleAvailable = false,
                    session = session,
                    onOpenGallery = {},
                    onExit = leave,
                    preview = { _, _ -> Unit },
                    modifier = Modifier.padding(insets),
                    useStudioBack = true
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
        compose.onNodeWithText("Fixture pointer 9").assertIsDisplayed().performClick()
        val inlineBack = context.getString(CommunityR.string.community_back)
        compose.onNodeWithText(inlineBack).assertDoesNotExist()
        compose.onNodeWithTag("studio-back").performClick()
        assertEquals("Fixture", gallery.state.value.gallery.filter.search)
        compose.onNodeWithText("Fixture pointer 9").assertIsDisplayed()
    }

    private fun verifyDedicatedDesigns() {
        val account = compose.onNodeWithTag("nav-Account")
        account.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        account.assertIsSelected()
        verifyExpandedAccountGroups()
        val designs = compose.onNodeWithTag("community-account-designs")
        compose.onNodeWithText("My fixture publication").assertDoesNotExist()
        designs.performScrollTo().performClick()
        compose.onNodeWithText("My fixture publication").performScrollTo().assertIsDisplayed()
        designs.performScrollTo().performClick()
        compose.onNodeWithText("My fixture publication").assertDoesNotExist()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithTag("nav-Community").assertIsSelected()
    }

    private fun verifyExpandedAccountGroups() {
        val tags = listOf(
            "community-account-profile-card",
            "community-account-community-actions",
            "community-account-designs",
            "community-hidden-creators",
            "fixture-account-backup",
            "community-account-management-actions"
        )
        for (tag in tags) {
            compose.onAllNodesWithTag(tag, useUnmergedTree = true).assertCountEquals(1)
        }
        val hidden = compose.onNodeWithTag("community-hidden-creators")
        hidden.performScrollTo().performClick()
        compose.onAllNodesWithTag("community-hidden-creators-list", useUnmergedTree = true)
            .assertCountEquals(1)
        compose.onNodeWithTag("community-hidden-creators-list").assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val close = context.getString(CommunityR.string.community_close)
        compose.onNodeWithText(close).performClick()
        compose.onNodeWithTag("community-hidden-creators-list").assertDoesNotExist()
        compose.onAllNodesWithTag(
            "community-hidden-creators",
            useUnmergedTree = true
        ).assertCountEquals(1)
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
        val scrollFixtureGeometry = StageGeometry(listOf(0, 100, 200, 300, 400, 500), 1_000, 250)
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
        override suspend fun emailSignIn(email: String, password: String) {
            identity = AccountIdentity("fixture-owner", true)
        }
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
