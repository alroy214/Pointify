package com.alroy.pointify


import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityAccountStatus
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import java.io.File
import java.net.URI
import java.security.SecureRandom
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit manual opt-in only. Ordinary APK/PR instrumentation never changes Preview. */
@RunWith(AndroidJUnit4::class)
class ExpertRecipeLivePreviewTest {
    @Test
    fun newOwnerRecipePublishesExactReviewedGifToGuest() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("pointifyLivePreview") == "true")
        val context = instrumentation.targetContext
        check(context.packageName == "com.alroy.pointify.preview")
        val expectedOwner = checkNotNull(args.getString("pointifyLivePreviewUid"))
        val configuration = checkNotNull(loadPreviewCommunityConfig(context))
        check(configuration.expertRecipeQueueEnabled && configuration.expertPublicationOrigin == ORIGIN)
        val secretFile = File(context.filesDir, "expert-live-preview-account.json")
        val account = try {
            readAccount(secretFile)
        } finally {
            secretFile.delete()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: FirebaseCommunityHostSession
            scenario.onActivity { activity ->
                host = FirebaseCommunityHostSession(
                    activity = activity,
                    config = configuration.firebase,
                    webClientId = null,
                    expertPublicationOrigin = ORIGIN,
                    onSessionInvalidated = {},
                )
                host.account.emailSignIn(account.email, account.password)
            }
            try {
                val state = withTimeout(60_000) {
                    host.account.state.first {
                        !it.busy && (it.failed || it.status != CommunityAccountStatus.SIGNED_OUT)
                    }
                }
                check(state.status == CommunityAccountStatus.VERIFIED && host.ownsExpertSlot(expectedOwner)) {
                    "Expected the verified synthetic account in Firebase Preview"
                }
                exerciseNewRecipe(host, expectedOwner)
            } finally {
                scenario.onActivity {
                    host.account.signOut()
                    host.close()
                }
            }
        }
    }

    private fun readAccount(secretFile: File): Credentials = try {
        check(secretFile.length() in 1L..4_096L)
        val json = JSONObject(secretFile.readText())
        check(json.keys().asSequence().toSet() == setOf("email", "password"))
        Credentials(json.getString("email"), json.getString("password")).also {
            check(it.email.isNotBlank() && it.password.isNotEmpty())
        }
    } catch (_: Exception) {
        // Do not expose a parser exception that might include the secret text.
        error("Invalid scoped synthetic Preview account")
    }

    private suspend fun exerciseNewRecipe(host: FirebaseCommunityHostSession, owner: String) {
        val tokenIds = longArrayOf(13, 66, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val seed = SecureRandom().nextInt().toLong() and 0xffff_ffffL
        val submitted = host.submitExpertRecipe(ExpertRecipeSubmission(tokenIds, seed, animated = true))
        check(submitted.ownerUid == owner)
        val client = checkNotNull(host.recipePublicationClient(ORIGIN))
        val guest = ExpertRecipePublicationClient(URI(ORIGIN)) {
            error("Guest must not send account credentials")
        }
        val first = client.state(submitted.slot, owner)
        assertEquals("submitted", first.status)
        assertTrue(first.publicId == null)
        client.dispatch(submitted.slot, owner)
        val ready = withTimeout(110_000) {
            var record = client.state(submitted.slot, owner)
            while (record.status != "ready_for_review") {
                check(
                    record.id == first.id &&
                        record.status in setOf("submitted", "queued", "rendering", "waiting_for_retry")
                )
                delay(2_000)
                record = client.state(submitted.slot, owner)
            }
            record
        }
        check(first.id == ready.id) { "Owner job changed before review" }
        assertTrue(ready.publicId == null)
        val review = client.review(ready.id)
        assertEquals("image/gif", review.mime)
        val reviewedBytes = review.bytes()
        assertEquals("GIF89a", reviewedBytes.copyOfRange(0, 6).decodeToString())
        val guestBeforeConfirmation = guest.recent().map { it.id }.toSet()
        val publicId = client.confirm(review)
        assertTrue(publicId !in guestBeforeConfirmation)
        assertEquals(publicId, client.confirm(review))
        val ownerAfter = client.state(submitted.slot, owner)
        assertEquals("published", ownerAfter.status)
        assertEquals(publicId, ownerAfter.publicId)
        val publicRecord = guest.recent().single { it.id == publicId }
        assertEquals(review.mime, publicRecord.mime)
        assertEquals(review.digest, publicRecord.digest)
        assertArrayEquals(reviewedBytes, guest.guest(publicRecord))
        // Keep the private job ID on the runner, not in publicly visible Actions logs.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "expert-live-preview-proof.json").writeText(
            JSONObject().put("job", ready.id).put("asset", publicId).put("sha256", review.digest).toString()
        )
    }

    private class Credentials(val email: String, val password: String)

    private companion object {
        const val ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
    }
}
