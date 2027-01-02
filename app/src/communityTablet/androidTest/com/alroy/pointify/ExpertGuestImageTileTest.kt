package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ExpertGuestImageTileTest {
    @Test
    fun exactVerifiedArtworkCaptionsMatchGithubWithoutOrderOrInventedCredit() {
        val fire = "cb994b5d502c8f22fda6811898a2e2509ffefd9ed217ccbae39d21d749bed221"
        val unicorn = "f0250309c571b19bd663a568132988a7e74496fdab42f9b1bc797d12bc13f75e"
        val alien = "3925bc4c869c7ee88caa727c2c9e23798b51b2440e68e43d2094da94867bb41a"
        val shuffled = listOf(unicorn, fire, alien)
        val labels = shuffled.map { verifiedExpertPngTitle("image/png", it, true, null) }
        assertEquals(listOf("Unicorn", "Fire", "Neon Alien"), labels)
        assertEquals(
            "Verified title",
            verifiedExpertPngTitle("image/png", fire, true, "Verified title")
        )
        assertEquals(null, verifiedExpertPngTitle("image/png", "0".repeat(64), true, null))
        assertEquals(null, verifiedExpertPngTitle("image/png", fire, false, "Verified title"))
        assertEquals(null, verifiedExpertPngTitle("image/gif", fire, true, null))
    }

    @Test
    fun loadedSearchUsesVerifiedNamesDoesNotInventCreatorsOrExpandTheCatalog() {
        val fire = syntheticGuestRecipe("a".repeat(64), "b".repeat(64))
        val alien = syntheticGuestRecipe("c".repeat(64), "d".repeat(64))
        val unknown = syntheticGuestRecipe("e".repeat(64), "f".repeat(64))
        val unloaded = syntheticGuestRecipe("1".repeat(64), "2".repeat(64))
        val records = listOf(alien, unknown, fire)
        val index = mapOf(
            fire to ExpertSearchName("Fire", "@pixel_otter_0000"),
            alien to ExpertSearchName("Neon Alien", null),
            unknown to ExpertSearchName(null, null, incomplete = true),
            unloaded to ExpertSearchName("Fire", "@pixel_otter_0000")
        )
        val byTitle = ExpertLoadedSearch(" FIRE ", index)
        assertEquals(listOf(fire), byTitle.match(records))
        assertEquals(listOf(fire), ExpertLoadedSearch("pixel", index).match(records))
        assertEquals(listOf(alien), ExpertLoadedSearch("neon", index).match(records))
        assertEquals(
            emptyList<ExpertGuestRecipe>(),
            ExpertLoadedSearch("unknown", index).match(records)
        )
        assertEquals(records, ExpertLoadedSearch("", null).match(records))
        assertEquals(null, ExpertLoadedSearch("fire", null).match(records))
        assertTrue(byTitle.incomplete)
    }

    @Test
    fun quietExpertReadCannotOverwriteCompletedSameRevisionForceRefresh() = runBlocking {
        val first = syntheticGuestRecipe("a".repeat(64), "b".repeat(64))
        val stale = syntheticGuestRecipe("c".repeat(64), "d".repeat(64))
        val current = syntheticGuestRecipe("e".repeat(64), "f".repeat(64))
        val quietEntered = CompletableDeferred<Unit>()
        val quietResult = CompletableDeferred<List<ExpertGuestRecipe>>()
        var reads = 0
        val source = object : ExpertGuestSource {
            override val canShare = true
            override suspend fun recent(): List<ExpertGuestRecipe> = when (++reads) {
                1 -> listOf(first)
                2 -> {
                    quietEntered.complete(Unit)
                    quietResult.await()
                }
                3 -> listOf(current)
                else -> error("Unexpected read")
            }
            override suspend fun guest(record: ExpertGuestRecipe) = error("No asset reads expected")
            override fun publicMediaLink(record: ExpertGuestRecipe) =
                error("No link reads expected")
        }
        val feed = ExpertGuestFeed(source, this)
        feed.setVisibleMotion(CommunityMotion.IMAGES)
        feed.load(7)
        yield()
        assertEquals(listOf(first), feed.recent?.getOrNull())
        val quiet = launch { feed.reconcileVisible() }
        withTimeout(5_000L) { quietEntered.await() }
        feed.load(7, force = true)
        yield()
        assertEquals(listOf(current), feed.recent?.getOrNull())
        assertTrue(!feed.refreshing)
        quietResult.complete(listOf(stale))
        quiet.join()
        assertEquals(listOf(current), feed.recent?.getOrNull())
        assertEquals(3, reads)
        assertTrue(!feed.refreshing)
    }

    @Test
    fun exactExpertMediaCacheDoesNotRefetchOnReentryOrReuseChangedRecord() = runBlocking {
        val first = syntheticGuestRecipe("a".repeat(64), "b".repeat(64))
        val changed = syntheticGuestRecipe("a".repeat(64), "c".repeat(64))
        val reads = AtomicInteger()
        val png = fixturePng()
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext
        val source = fixtureGuestSource(reads, png)
        val thumbnails = ExpertGuestThumbnails(source)
        assertEquals(null, thumbnails.cachedThumbnail(first))
        assertEquals(null, thumbnails.cachedDetail(first))
        thumbnails.load(first)
        assertTrue(thumbnails.cachedThumbnail(first) != null)
        thumbnails.load(first)
        assertEquals(1, reads.get())
        val decode: suspend (ByteArray) -> android.graphics.drawable.Drawable = {
            BitmapDrawable(context.resources, decodeGuestThumbnail(it))
        }
        val firstDrawable = thumbnails.loadDetail(first, decode)
        val cachedDrawable = thumbnails.cachedDetail(first)
        assertTrue(cachedDrawable != null && cachedDrawable !== firstDrawable)
        thumbnails.loadDetail(first, decode)
        assertEquals(2, reads.get())
        assertEquals(null, thumbnails.cachedDetail(changed))
        assertEquals(null, thumbnails.cachedThumbnail(changed))
        thumbnails.loadDetail(changed, decode)
        assertEquals(3, reads.get())
        assertEquals(null, ExpertGuestThumbnails(source).cachedDetail(first))
    }

    @Test
    fun failedExpertDecodeDoesNotPoisonTheVerifiedDetailCache() = runBlocking {
        val item = syntheticGuestRecipe("a".repeat(64), "b".repeat(64))
        val reads = AtomicInteger()
        val thumbnails = ExpertGuestThumbnails(fixtureGuestSource(reads, fixturePng()))
        val rejected = guestRead {
            thumbnails.loadDetail(item) { throw IllegalArgumentException("invalid fixture") }
        }
        assertTrue(rejected.isFailure)
        assertEquals(null, thumbnails.cachedDetail(item))
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext
        thumbnails.loadDetail(item) { BitmapDrawable(context.resources, decodeGuestThumbnail(it)) }
        assertTrue(thumbnails.cachedDetail(item) != null)
        assertEquals(2, reads.get())
    }

    @Test
    fun openingSameExpertDetailTwiceKeepsArtworkAndDoesNotReadAgain() {
        val first = syntheticGuestRecipe("a".repeat(64), "b".repeat(64))
        val reads = AtomicInteger()
        // The production Expert detail decoder accepts exact 18 × 18 public PNGs.
        val source = fixtureGuestSource(reads, fixturePng(edge = 18))
        val thumbnails = ExpertGuestThumbnails(source)
        val open = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (open.value) {
                    ExpertSelectedDetail(
                        source,
                        first,
                        thumbnails,
                        rememberExpertImageFavorites(),
                        null,
                        null,
                        {},
                        { open.value = false }
                    )
                } else {
                    Text("Fixture gallery")
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("community-expert-v2-media", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            assertEquals(1, reads.get())
            open.value = false
        }
        compose.onNodeWithText("Fixture gallery").assertIsDisplayed()
        compose.runOnIdle { open.value = true }
        compose.onNodeWithTag(
            "community-expert-v2-media",
            useUnmergedTree = true
        ).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, reads.get()) }
    }

    private fun fixturePng(edge: Int = 16): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        output.toByteArray()
    }

    private fun fixtureGuestSource(reads: AtomicInteger, png: ByteArray): ExpertGuestSource =
        object : ExpertGuestSource {
            override val canShare = false
            override suspend fun recent(): List<ExpertGuestRecipe> = emptyList()
            override suspend fun guest(record: ExpertGuestRecipe): ByteArray {
                reads.incrementAndGet()
                return png
            }
            override fun publicMediaLink(record: ExpertGuestRecipe): String =
                error("No link expected")
        }

    // These synthetic IDs exercise loaded-search behavior without a network or production factory.
    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
    private fun syntheticGuestRecipe(id: String, digest: String): ExpertGuestRecipe =
        ExpertGuestRecipe(id, "image/png", digest, 0.5, 0.5)

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun imageOpensPreviewAndShareRemainsAnIndependentAction() {
        val thumbnail = mutableStateOf<Result<Bitmap>?>(null)
        var opened = 0
        var shared = 0
        var saved = 0
        compose.setContent {
            MaterialTheme {
                ExpertGuestImageTile(
                    "Image 1",
                    thumbnail.value,
                    { opened++ },
                    share = { shared++ },
                    favorite = ExpertImageFavoriteAction(
                        R.string.expert_image_favorite_add,
                        busy = false,
                        needsRemote = true
                    ) { saved++ }
                ) { Text("Fixture star") }
            }
        }
        compose.onNodeWithTag("expert-image-thumbnail-loading").assertIsDisplayed()
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("expert-image-share").assertIsNotEnabled()
        compose.runOnIdle {
            thumbnail.value = Result.success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        }
        compose.onNodeWithTag("expert-image-thumbnail", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Image 1").assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(0, shared)
        }
        compose.onNodeWithText("Image 1", useUnmergedTree = true).assertIsDisplayed()
        val save = compose.onNodeWithTag("community-card-heart-Image 1")
        val star = compose.onNodeWithText("Fixture star")
        val share = compose.onNodeWithTag("expert-image-share")
        fun centerX(node: androidx.compose.ui.test.SemanticsNodeInteraction): Float =
            node.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue(centerX(save) < centerX(star))
        assertTrue(centerX(star) < centerX(share))
        save.performClick()
        share.performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, shared)
            assertEquals(1, saved)
        }
    }

    @Test
    fun verifiedCardShowsRealCreatorOrHonestFallbackWithoutUnprovenAi() {
        val thumbnail = mutableStateOf<Result<Bitmap>?>(null)
        val credit = mutableStateOf<String?>("Verified creator")
        val unknown = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.getString(
                com.alroy.pointify.community.R.string.community_creator_unknown
            )
        compose.setContent {
            MaterialTheme {
                ExpertGuestImageTile(
                    "Fixture art",
                    thumbnail.value,
                    {},
                    share = null,
                    creator = credit.value
                )
            }
        }
        compose.onNodeWithText("Verified creator", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(unknown, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            thumbnail.value = Result.success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        }
        compose.onNodeWithText("Verified creator", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("expert-image-share").assertDoesNotExist()
        compose.runOnIdle { credit.value = null }
        compose.onNodeWithText(unknown, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { thumbnail.value = Result.failure(IllegalArgumentException()) }
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun homogeneousImageCardsKeepOneActualHeaderBadgeAndVerifiedCredit() {
        val verified = Result.success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        compose.setContent {
            MaterialTheme {
                Column {
                    ExpertGalleryHeader(showBadge = true, paged = true)
                    Row {
                        listOf("Fire", "Neon Alien", "Unicorn").forEach { label ->
                            Box(Modifier.weight(1f)) {
                                ExpertGuestImageTile(
                                    label = label,
                                    thumbnail = verified,
                                    open = {},
                                    share = null,
                                    creator = "Fixture verified creator",
                                    showAiBadge = false
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.onAllNodesWithTag(
            "community-trusted-ai",
            useUnmergedTree = true
        ).assertCountEquals(1)
        compose.onNodeWithTag("community-trusted-ai", useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithTag(
            "expert-image-thumbnail",
            useUnmergedTree = true
        ).assertCountEquals(3)
        listOf("Fire", "Neon Alien", "Unicorn").forEach { label ->
            compose.onNodeWithContentDescription(label).assertHasClickAction()
        }
        compose.onAllNodesWithText(
            "Fixture verified creator",
            useUnmergedTree = true
        ).assertCountEquals(3)
    }
}
