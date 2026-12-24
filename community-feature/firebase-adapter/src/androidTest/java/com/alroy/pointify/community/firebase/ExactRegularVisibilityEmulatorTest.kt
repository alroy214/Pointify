package com.alroy.pointify.community.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.PublicationStatus
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Dedicated local demo project; no real account, deployed Rules or cloud backend. */
@RunWith(AndroidJUnit4::class)
class ExactRegularVisibilityEmulatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val apps = mutableListOf<FirebaseApp>()

    private fun session(name: String): FirebaseApp {
        val app = requireNotNull(FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setProjectId("demo-pointify-community")
            .setApplicationId("1:1234567890:android:1234567890abcdef")
            .setApiKey("fake-demo-key").build(), "pointify-demo-exact-visibility-" + name))
        apps.add(app)
        FirebaseAuth.getInstance(app).useEmulator("10.0.2.2", 9099)
        FirebaseFirestore.getInstance(app).apply {
            firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
            useEmulator("10.0.2.2", 8080)
        }
        return app
    }

    private suspend fun read(repository: FirestoreCommunityRepository, id: String): OwnPublication =
        repository.loadOwnPublications().single { it.id == id }

    private suspend fun rejectUnchanged(
        repository: FirestoreCommunityRepository, observed: OwnPublication,
        incarnation: String, generation: Long, revision: String, restore: Boolean,
    ) {
        val rejected = try {
            repository.changeExactLocalVisibility(observed.id, incarnation, generation, revision, restore)
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        assertTrue("Invalid exact transition accepted", rejected)
        assertEquals(observed, read(repository, observed.id))
    }

    private suspend fun assertServerRevision(
        source: DocumentReference, revision: String, stage: String,
    ): DocumentSnapshot {
        val current = source.get(Source.SERVER).await()
        val stamp = requireNotNull(current.getTimestamp("updatedAt")) { "$stage: missing timestamp" }
        val actual = java.time.Instant.ofEpochSecond(stamp.seconds, stamp.nanoseconds.toLong()).toString()
        check(actual == revision) { "$stage: direct server revision differs from owner list" }
        return current
    }

    // Failure-only readonly diagnostics: no mutation retry or sensitive values.
    private suspend fun observeAfterRejection(
        before: DocumentSnapshot, read: suspend () -> DocumentSnapshot,
    ): String = try {
        withTimeoutOrNull(5_000) {
            val current = read()
            val revision = current.getTimestamp("updatedAt")
            val revisionState = when {
                revision == null -> "missing"
                revision == before.getTimestamp("updatedAt") -> "same"
                else -> "different"
            }
            val sameIncarnation =
                current.getTimestamp("createdAt") == before.getTimestamp("createdAt")
            "revision=$revisionState," +
                "statusSame=${current.getString("status") == before.getString("status")}," +
                "ownerSame=${current.getString("ownerUid") == before.getString("ownerUid")}," +
                "incarnationSame=$sameIncarnation,cache=${current.metadata.isFromCache}," +
                "pending=${current.metadata.hasPendingWrites()}"
        } ?: "timeout"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        "unavailable"
    }

    private suspend fun positiveTransition(
        stage: String,
        source: DocumentReference,
        before: DocumentSnapshot,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val direct = observeAfterRejection(before) { source.get(Source.SERVER).await() }
            val transaction = observeAfterRejection(before) {
                source.firestore.runTransaction { it.get(source) }.await()
            }
            val beforeState = "cache=${before.metadata.isFromCache}," +
                "pending=${before.metadata.hasPendingWrites()}"
            throw AssertionError(
                "$stage: exact transaction rejected; before=[$beforeState]; " +
                    "direct=[$direct]; readOnlyTransaction=[$transaction]",
                failure,
            )
        }
    }

    private suspend fun guestMustNotRead(guest: FirebaseFirestore, id: String) {
        try {
            guest.collection("designs").document(id).get(Source.SERVER).await()
            fail("Hidden source was publicly readable")
        } catch (error: FirebaseFirestoreException) {
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, error.code)
        }
    }

    // Deterministic acknowledgement-lost contract. The actual SDK fixture below is unchanged.
    private suspend fun assertExactAcknowledgementModel() {
        val published = OwnerVisibilitySnapshot(
            "published", 7L, "same-incarnation", "t1", false, null,
        )
        val hidden = OwnerVisibilitySnapshot(
            "hidden", 7L, "same-incarnation", "t2", true,
            OwnerVisibilityProof("published", 7L, "same-incarnation", "t2"),
        )
        val hiddenObservation = ExactVisibilityObservation(hidden, true, true, true)
        syntheticLostAcknowledgement(
            published, hiddenObservation, staged = true, restore = false, accepted = true,
        )
        syntheticLostAcknowledgement(
            published, hiddenObservation, staged = false, restore = false, accepted = false,
        )
        val invalid = listOf(
            hiddenObservation.copy(sameOwner = false),
            hiddenObservation.copy(unchangedSource = false),
            hiddenObservation.copy(newerRevision = false),
            hiddenObservation.copy(snapshot = hidden.copy(generationMs = 8L)),
            hiddenObservation.copy(snapshot = hidden.copy(incarnation = "foreign-incarnation")),
            hiddenObservation.copy(snapshot = hidden.copy(proof = null)),
            hiddenObservation.copy(snapshot = hidden.copy(status = "published")),
        )
        invalid.forEach {
            syntheticLostAcknowledgement(
                published, it, staged = true, restore = false, accepted = false,
            )
        }
        val restored = ExactVisibilityObservation(
            published.copy(updatedAt = "t3"), true, true, true,
        )
        syntheticLostAcknowledgement(
            hidden, restored, staged = true, restore = true, accepted = true,
        )
        syntheticLostAcknowledgement(
            hidden.copy(proof = null), restored, staged = true, restore = true, accepted = false,
        )
        syntheticLostAcknowledgement(
            hidden, restored.copy(snapshot = restored.snapshot.copy(proofPresent = true)),
            staged = true, restore = true, accepted = false,
        )
        val acknowledged = resolveExactVisibilityAcknowledgement<OwnerVisibilitySnapshot, Unit>(
            write = { Unit }, staged = { error("Unexpected staged read") },
            confirm = { error("Unexpected readback") },
        )
        assertTrue(acknowledged is ExactVisibilityAcknowledgement.Acknowledged)
    }

    private suspend fun syntheticLostAcknowledgement(
        before: OwnerVisibilitySnapshot,
        observed: ExactVisibilityObservation,
        staged: Boolean,
        restore: Boolean,
        accepted: Boolean,
    ) {
        val failure = IllegalStateException("Synthetic acknowledgement lost")
        var writeCalls = 0
        var readCalls = 0
        var witness: OwnerVisibilitySnapshot? = null
        var server: ExactVisibilityObservation? = null
        val resolution = try {
            resolveExactVisibilityAcknowledgement<OwnerVisibilitySnapshot, Unit>(
                write = {
                    writeCalls++
                    if (staged) witness = before
                    // Simulate a server transition followed by rejected acknowledgement.
                    server = observed
                    throw failure
                },
                staged = { witness },
                confirm = { prior ->
                    readCalls++
                    if (confirmsExactVisibilityTarget(prior, checkNotNull(server), restore)) {
                        ExactVisibilityAcknowledgement.ConfirmedCurrent(Unit)
                    } else null
                },
            )
        } catch (error: IllegalStateException) {
            assertTrue(error === failure)
            null
        }
        assertEquals(1, writeCalls)
        assertEquals(if (staged) 1 else 0, readCalls)
        if (accepted) assertTrue(resolution is ExactVisibilityAcknowledgement.ConfirmedCurrent)
        else assertEquals(null, resolution)
    }

    @Test
    fun exactRevisionHideRestoreAndLateCancelOnlyTouchOneSyntheticSource() = runBlocking {
        assertExactAcknowledgementModel()
        withTimeout(60000) {
            try {
                val app = session("owner")
                val auth = FirebaseAuth.getInstance(app)
                val owner = requireNotNull(auth.signInWithEmailAndPassword(
                    "visibility-owner@pointify-demo.invalid", "DemoOnly-Regular-123!",
                ).await().user)
                assertTrue(owner.isEmailVerified)
                val generation = requireNotNull(owner.metadata?.creationTimestamp)
                assertTrue(generation > 0)
                val db = FirebaseFirestore.getInstance(app)
                val guest = FirebaseFirestore.getInstance(session("guest"))
                val repository = FirestoreCommunityRepository.forDemoEmulator(app)
                val id = owner.uid + "_1"
                val source = db.collection("designs").document(id)
                val pointer = mapOf("shape" to "Arrow", "fill" to -1, "outline" to -16777216,
                    "size" to 28.0, "stroke" to 1.5, "opacity" to 1.0, "x" to 0.16, "y" to 0.12)
                val stamp = Timestamp(1, 0)
                source.set(mapOf("ownerUid" to owner.uid, "slot" to "1", "version" to 1,
                    "hasImage" to false, "status" to "published", "pointer" to pointer,
                    "createdAt" to stamp, "updatedAt" to stamp, "publishedAt" to stamp)).await()
                val initial = read(repository, id)
                val incarnation = requireNotNull(initial.incarnation)
                val revision = requireNotNull(initial.sourceRevision)
                assertEquals(PublicationStatus.PUBLISHED, initial.status)
                assertEquals(CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, 0.16, 0.12), initial.thumbnail)
                rejectUnchanged(repository, initial, incarnation, generation, "1970-01-01T00:00:00Z", false)
                rejectUnchanged(repository, initial, incarnation, generation + 1, revision, false)
                rejectUnchanged(repository, initial, "2:0", generation, revision, false)
                rejectUnchanged(repository, initial, incarnation, generation, revision, true)
                assertTrue(guest.collection("designs").document(id).get(Source.SERVER).await().exists())

                val beforeHide = assertServerRevision(source, revision, "hide-before")
                positiveTransition("hide-positive", source, beforeHide) {
                    repository.changeExactLocalVisibility(id, incarnation, generation, revision, restore = false)
                }
                val hidden = read(repository, id)
                val hiddenRevision = requireNotNull(hidden.sourceRevision)
                assertEquals(PublicationStatus.HIDDEN, hidden.status)
                assertTrue(hidden.canRestore)
                assertNotEquals(revision, hiddenRevision)
                assertEquals(incarnation, hidden.incarnation)
                guestMustNotRead(guest, id)
                rejectUnchanged(repository, hidden, incarnation, generation, revision, true)
                rejectUnchanged(repository, hidden, incarnation, generation, hiddenRevision, false)
                assertTrue(repository.hideNewPublication(id, incarnation, generation))
                assertEquals(hidden, read(repository, id))

                val beforeRestore = assertServerRevision(source, hiddenRevision, "restore-before")
                positiveTransition("restore-positive", source, beforeRestore) {
                    repository.changeExactLocalVisibility(id, incarnation, generation, hiddenRevision, restore = true)
                }
                val restored = read(repository, id)
                assertEquals(PublicationStatus.PUBLISHED, restored.status)
                assertEquals(incarnation, restored.incarnation)
                assertNotEquals(hiddenRevision, restored.sourceRevision)
                assertEquals(initial.thumbnail, restored.thumbnail)
                val publicRow = guest.collection("designs").document(id).get(Source.SERVER).await()
                assertEquals(stamp, publicRow.getTimestamp("publishedAt"))
                assertEquals(stamp, publicRow.getTimestamp("createdAt"))
                assertTrue(repository.loadOwnPublications().size == 1)
            } finally {
                apps.forEach { app ->
                    FirebaseAuth.getInstance(app).signOut()
                    FirebaseFirestore.getInstance(app).terminate().await()
                    app.delete()
                }
            }
        }
        Unit
    }
}
