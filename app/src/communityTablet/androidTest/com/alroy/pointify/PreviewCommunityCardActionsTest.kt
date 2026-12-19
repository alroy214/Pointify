package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityGallery
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.CommunitySocialRepository
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CreatorProfile
import com.alroy.pointify.community.DesignSocialState
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.InMemoryGalleryRepository
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.StudioStore
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val STORE_SETTLE_TIMEOUT_MS = 5_000L

@Suppress("MagicNumber")
private fun fixturePointer() = CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, 0.16, 0.12)

class PreviewCommunityCardActionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun ownGridCardCanSaveAndUnsaveLocallyAndCastAndUndoOnePublicStar() {
        withGrid(verified = true) { fixture ->
            val heart = compose.onNodeWithTag("community-card-heart-${fixture.design.id}")
            val star = compose.onNodeWithTag("community-card-star-${fixture.design.id}")
            heart.assertIsEnabled().assertIsOff().performTouchInput { click() }
            heart.assertIsOn()
            fixture.assertFavorite(present = true)
            heart.assertIsEnabled().performTouchInput { click() }
            heart.assertIsOff()
            fixture.assertFavorite(present = false)

            val save = CompletableDeferred<Unit>()
            compose.runOnIdle { fixture.social.nextSave = save }
            star.assertIsEnabled().performTouchInput { click() }
            star.assertIsNotEnabled().assertTextContains("0")
            compose.runOnIdle { save.complete(Unit) }
            star.assertTextContains("1")
            star.assertIsEnabled().performTouchInput { click() }
            star.assertTextContains("0")
            assertEquals(listOf(true, false), fixture.social.writes)
            assertEquals(0, fixture.opens.get())
        }
    }

    @Test
    fun longPressEmitsOneSaveIntentBeforeReleaseAndRegularTapEmitsRemove() =
        verifyHeldSaveAndNextTap(commitBeforeRelease = false)

    @Test
    fun heldSaveCommitBeforeReleaseStillAllowsNextRealTap() =
        verifyHeldSaveAndNextTap(commitBeforeRelease = true)

    private fun verifyHeldSaveAndNextTap(commitBeforeRelease: Boolean) {
        val requests = CopyOnWriteArrayList<Boolean>()
        val id = "favorite-touch-fixture"
        var favorite by mutableStateOf(false)
        var pending by mutableStateOf<Boolean?>(null)
        compose.setContent {
            MaterialTheme {
                FavoriteSaveButton(id, favorite, pending, enabled = true) { requested ->
                    requests += requested
                    pending = requested
                }
            }
        }
        val heart = compose.onNodeWithTag("community-card-heart-$id")
        heart.assertIsDisplayed().assertIsEnabled().assertIsOff().performTouchInput {
            down(center)
        }
        try {
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitUntil(STORE_SETTLE_TIMEOUT_MS) { requests.isNotEmpty() }
            assertEquals(listOf(true), requests.toList())
            heart.assertIsNotEnabled()
            if (commitBeforeRelease) {
                compose.runOnIdle {
                    favorite = checkNotNull(pending)
                    pending = null
                }
                heart.assertIsOn().assertIsEnabled()
            }
        } finally {
            heart.performTouchInput { up() }
        }
        compose.runOnIdle {
            assertEquals(listOf(true), requests.toList())
            if (!commitBeforeRelease) {
                favorite = checkNotNull(pending)
                pending = null
            }
        }
        heart.assertIsOn().assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(true, false), requests.toList())
            favorite = checkNotNull(pending)
            pending = null
        }
        heart.assertIsOff()
    }

    @Test
    fun repeatedFavoriteIntentSavesOneLocalCopyAndRemovalKeepsTheCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = CardFixture(StudioStore(context), LocalImages(context), verified = false)
        try {
            val downloads = AtomicInteger()
            runBlocking {
                repeat(2) {
                    val committed = fixture.host.favorites.setFavorite(fixture.design.id, true) {
                        downloads.incrementAndGet()
                        DownloadedDesign(
                            fixture.design.id,
                            fixture.design.title,
                            fixture.design.creatorId,
                            CommunityDesignPayload(checkNotNull(fixture.design.pointer), null)
                        )
                    }
                    assertTrue(committed)
                }
            }
            assertEquals(1, downloads.get())
            fixture.assertFavorite(present = true)
            runBlocking {
                val committed = fixture.host.favorites.setFavorite(fixture.design.id, false) {
                    error("Removing a favorite must not download")
                }
                assertEquals(false, committed)
            }
            fixture.assertFavorite(present = false)
            assertEquals(0, fixture.opens.get())
            assertTrue(fixture.social.writes.isEmpty())
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { fixture.gallery.close() }
            fixture.cleanUp()
        }
    }

    @Test
    fun longPressSavesOnceAndARegularTapStillRemovesTheFavorite() {
        val trace = CopyOnWriteArrayList<String>()
        withGrid(verified = false, trace = { trace.add(it) }) { fixture ->
            val heart = compose.onNodeWithTag("community-card-heart-${fixture.design.id}")
            trace.add("inject hold down")
            heart.assertIsDisplayed().assertIsEnabled().assertIsOff().performTouchInput {
                down(center)
            }
            try {
                compose.mainClock.advanceTimeBy(1_000)
                compose.waitUntil(STORE_SETTLE_TIMEOUT_MS) {
                    fixture.observedFavorite.get()?.second == true
                }
                assertEquals(1, fixture.observedFavorite.get()?.first)
            } finally {
                trace.add("inject hold up")
                heart.performTouchInput { up() }
            }
            trace.add("inject ordinary tap")
            heart.assertIsOn().assertIsEnabled().performTouchInput { click() }
            trace.add("ordinary tap dispatched")
            fixture.assertFavorite(present = false) { trace.joinToString(" -> ") }
            heart.assertIsOff()
            assertEquals(0, fixture.opens.get())
            assertTrue(fixture.social.writes.isEmpty())
        }
    }

    @Test
    fun publicGuestCanSaveTheVectorButCannotCastAStar() {
        withGrid(verified = false) { fixture ->
            compose.onNodeWithTag("community-card-star-${fixture.design.id}").assertIsNotEnabled()
            val heart = compose.onNodeWithTag("community-card-heart-${fixture.design.id}")
            heart.assertIsEnabled().performTouchInput { click() }
            heart.assertIsOn()
            fixture.assertFavorite(present = true)
            assertTrue(fixture.social.writes.isEmpty())
            assertEquals(0, fixture.opens.get())
        }
    }

    @Test
    fun gridActionsFollowReadingOrderAndShareIsIndependent() =
        withGrid(verified = false) { fixture ->
            verifyShareRow(fixture, rtl = false)
        }

    @Test
    fun gridActionsMirrorInRtl() = withGrid(verified = false, rtl = true) { fixture ->
        verifyShareRow(fixture, rtl = true)
    }

    private fun verifyShareRow(fixture: CardFixture, rtl: Boolean) {
        val heart = compose.onNodeWithTag("community-card-heart-${fixture.design.id}")
        val star = compose.onNodeWithTag("community-card-star-${fixture.design.id}")
        val share = compose.onNodeWithTag("community-card-share-${fixture.design.id}")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        star.assertTextContains(context.getString(R.string.community_card_star_label))
        share.assertTextContains(context.getString(R.string.community_card_share_label))
        val centers = listOf(heart, star, share).map {
            it.fetchSemanticsNode().boundsInRoot.center.x
        }
        assertTrue(
            if (rtl) {
                centers.zipWithNext().all { (a, b) -> a > b }
            } else {
                centers.zipWithNext().all { (a, b) -> a < b }
            }
        )
        share.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, fixture.shares.get())
            assertEquals(0, fixture.opens.get())
            assertTrue(fixture.social.writes.isEmpty())
        }
        heart.assertIsOff()
    }

    @Test
    fun exportContainsOnlyCurrentPublicVectorAndRejectsChangedOrCustomPayload() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pointer = fixturePointer()
        val card = GalleryDesign(
            "public-slot",
            "owner-id",
            "public-handle",
            "Public cursor",
            "",
            CommunityCategory.CLASSIC,
            0,
            pointer
        )
        val published =
            DownloadedDesign(
                card.id,
                card.title,
                card.creatorId,
                CommunityDesignPayload(pointer, null)
            )
        val profile = publicVectorShareProfile(card, published)
        val images = LocalImages(context)
        val bytes = ProfileFiles.encode(profile, images)
        val decoded = ProfileFiles.decode(bytes, images)
        assertEquals(published.title, decoded.name)
        assertEquals(pointer.toNativePointer(), decoded.design)
        assertNull(decoded.design.imageId)
        assertTrue(
            listOf(card.id, card.creatorId, card.creatorName).none {
                it in
                    bytes.decodeToString()
            }
        )
        assertThrows(IllegalArgumentException::class.java) {
            publicVectorShareProfile(card, published.copy(creatorId = "different-owner"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            publicVectorShareProfile(
                card,
                published.copy(payload = CommunityDesignPayload(pointer, byteArrayOf(0)))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            publicVectorShareProfile(
                card,
                published.copy(payload = CommunityDesignPayload(pointer.copy(shape = "Ring"), null))
            )
        }
    }

    private fun withGrid(
        verified: Boolean,
        rtl: Boolean = false,
        trace: ((String) -> Unit)? = null,
        verify: (CardFixture) -> Unit
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = CardFixture(StudioStore(context), LocalImages(context), verified)
        try {
            compose.setContent {
                MaterialTheme {
                    val ui by fixture.gallery.state.collectAsState()
                    LaunchedEffect(fixture) { fixture.gallery.ensureLoaded() }
                    LaunchedEffect(fixture) { fixture.observeFavorite() }
                    val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                    CompositionLocalProvider(
                        LocalLayoutDirection provides direction,
                        LocalFavoriteTrace provides trace
                    ) {
                        CommunityGallery(
                            state = ui.gallery,
                            onSearchChange = fixture.gallery::search,
                            onCategoryChange = fixture.gallery::category,
                            onDesignSelected = { fixture.opens.incrementAndGet() },
                            designActions = { design ->
                                ShowcaseActions(
                                    design,
                                    fixture.host,
                                    fixture.gallery,
                                    ui,
                                    inGallery = true
                                ) {
                                    CommunityShareButton(design.id, enabled = true) {
                                        fixture.shares.incrementAndGet()
                                    }
                                }
                            }
                        )
                    }
                }
            }
            verify(fixture)
        } finally {
            compose.runOnIdle { fixture.gallery.close() }
            fixture.cleanUp()
        }
    }

    private class CardFixture(val store: StudioStore, images: LocalImages, verified: Boolean) {
        val design = GalleryDesign(
            id = UUID.randomUUID().toString(),
            creatorId = "test-owner",
            creatorName = "",
            title = "Fixture cursor",
            description = "",
            category = CommunityCategory.CLASSIC,
            rating = 0,
            pointer = fixturePointer()
        )
        val opens = AtomicInteger()
        val shares = AtomicInteger()
        val social = SocialFixture(verified)
        val gallery =
            CommunityViewModel(
                InMemoryGalleryRepository(listOf(design)),
                social,
                canInteract = verified
            )
        val host =
            NativeHostState(store, images, expertShelf = null, recipePublicationOrigin = null)

        val observedFavorite = AtomicReference<Pair<Int, Boolean>?>(null)

        suspend fun observeFavorite() {
            val localId = communityLocalId(design.id)
            store.states.collect { state ->
                observedFavorite.set(
                    state.saved.count { it.id == localId } to (localId in state.favorites)
                )
            }
        }

        fun assertFavorite(present: Boolean, trace: (() -> String)? = null) = runBlocking {
            val localId = communityLocalId(design.id)
            val state = withTimeoutOrNull(STORE_SETTLE_TIMEOUT_MS) {
                store.states.first { state ->
                    state.saved.any { it.id == localId } &&
                        ((localId in state.favorites) == present)
                }
            }
            checkNotNull(state) {
                "Saved design did not settle with favorite=$present. Trace: ${trace?.invoke()}"
            }
            assertEquals(1, state.saved.count { it.id == localId })
        }

        fun cleanUp() = runBlocking {
            val id = communityLocalId(design.id)
            store.change { state ->
                state.copy(
                    saved = state.saved.filterNot { it.id == id },
                    favorites =
                    state.favorites - id
                )
            }
        }
    }

    private class SocialFixture(private val verified: Boolean) : CommunitySocialRepository {
        private var starred = false
        val writes = mutableListOf<Boolean>()
        var nextSave: CompletableDeferred<Unit>? = null

        override suspend fun loadSocial(designId: String) = DesignSocialState(
            designId,
            "test-owner",
            "test-owner".takeIf {
                verified
            },
            if (starred) 1 else 0,
            starred
        )

        override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
            val pending = nextSave
            nextSave = null
            pending?.await()
            this.starred = starred
            writes += starred
            return loadSocial(designId)
        }

        override suspend fun saveComment(designId: String, text: String) = error("Unused")
        override suspend fun deleteOwnComment(designId: String) = error("Unused")
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
    }
}
