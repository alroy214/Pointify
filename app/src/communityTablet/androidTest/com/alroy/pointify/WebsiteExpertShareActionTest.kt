package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WebsiteExpertShareActionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun missingWitnessDoesNotHideShareAndTapReportsUnavailable() {
        val fixture = ShareFixture()
        setCard(fixture)
        compose.onNodeWithTag("expert-image-share").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("expert-image-share").performClick()
        compose.runOnIdle {
            assertEquals(1, fixture.unavailable)
            assertEquals(0, fixture.reads.get())
            assertEquals(emptyList<String>(), fixture.links)
        }
    }

    @Test
    fun witnessAvailableAfterCompositionUsesOnlyOneExactReadAndSamePublicLink() {
        val fixture = ShareFixture()
        setCard(fixture)
        compose.onNodeWithTag("expert-image-share").assertIsDisplayed()
        compose.runOnIdle { fixture.current = fixture.witness }
        compose.onNodeWithTag("expert-image-share").performClick()
        compose.runOnIdle {
            assertEquals(1, fixture.reads.get())
            assertEquals(listOf(websiteExpertShareUrl(fixture.witness)), fixture.links)
            assertEquals(0, fixture.unavailable)
        }
    }

    @Test
    fun changedProjectionDuringReadNeverSharesAndRemainsExplicitlyUnavailable() {
        val fixture = ShareFixture()
        val blocked = CompletableDeferred<Unit>()
        fixture.readGate = blocked
        fixture.current = fixture.witness
        setCard(fixture)
        compose.onNodeWithTag("expert-image-share").performClick()
        compose.waitUntil(5_000) { fixture.reads.get() == 1 }
        compose.runOnIdle {
            fixture.current = fixture.witness.copy(revision = 2)
            blocked.complete(Unit)
        }
        compose.waitUntil(5_000) { fixture.unavailableCount.get() == 1 }
        compose.runOnIdle {
            assertEquals(1, fixture.reads.get())
            assertEquals(emptyList<String>(), fixture.links)
        }
    }

    private fun setCard(fixture: ShareFixture) {
        val thumbnails = ExpertGuestThumbnails(fixture)
        val bitmap = Result.success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        compose.setContent {
            MaterialTheme {
                val share = rememberWebsiteExpertShare(
                    thumbnails,
                    fixture.record,
                    visible = true,
                    dispatch = { _, url -> fixture.links.add(url) },
                    unavailable = { fixture.unavailableCount.incrementAndGet() }
                )
                ExpertGuestImageTile("Fixture image", bitmap, open = {}, share = share)
            }
        }
    }

    private class ShareFixture : ExpertGuestSource {
        private val bytes = ByteArrayOutputStream().use { stream ->
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            bitmap.recycle()
            stream.toByteArray()
        }
        private val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val record = syntheticWebsiteRecipe(digest)
        val witness = WebsiteExpertShareWitness(
            "a".repeat(64),
            1,
            record.id,
            record.mime,
            digest,
            0.5,
            0.5,
            null
        )
        var current: WebsiteExpertShareWitness? = null
        var readGate: CompletableDeferred<Unit>? = null
        val reads = AtomicInteger()
        val unavailableCount = AtomicInteger()
        val unavailable get() = unavailableCount.get()
        val links = mutableListOf<String>()

        override val canShare = false
        override suspend fun recent(): List<ExpertGuestRecipe> = error("No catalog refresh")
        override suspend fun guest(record: ExpertGuestRecipe): ByteArray = error("No media reload")
        override fun publicMediaLink(record: ExpertGuestRecipe): String = error("No hosted URL")

        override fun websiteShareWitness(record: ExpertGuestRecipe): WebsiteExpertShareWitness? =
            current.takeIf { record == this.record }

        override suspend fun websiteShareLink(
            record: ExpertGuestRecipe,
            witness: WebsiteExpertShareWitness
        ): String? = exactWebsiteExpertShare(
            witness,
            { websiteShareWitness(record) },
            {
                reads.incrementAndGet()
                readGate?.await()
                bytes
            },
            {
                decodeGuestThumbnail(it).recycle()
                true
            }
        )
    }
}

// Same test-only constructor pattern as ExpertGuestImageTileTest.
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
private fun syntheticWebsiteRecipe(digest: String): ExpertGuestRecipe =
    ExpertGuestRecipe("b".repeat(64), "image/png", digest, 0.5, 0.5)
