package com.alroy.pointify.community.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityEmulatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val apps = mutableListOf<FirebaseApp>()
    private val emulatorHost = (InstrumentationRegistry.getArguments()
        .getString("firebaseEmulatorHost") ?: "10.0.2.2").also {
        require(it in setOf("10.0.2.2", "127.0.0.1"))
    }

    private suspend fun account(name: String, verified: Boolean = true): FirestoreCommunityRepository {
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setProjectId("demo-pointify-community").setApplicationId("1:1234567890:android:1234567890abcdef")
            .setApiKey("fake-demo-key").build(), "pointify-demo-" + name)
        apps.add(app)
        val auth = FirebaseAuth.getInstance(app)
        auth.useEmulator(emulatorHost, 9099)
        val db = FirebaseFirestore.getInstance(app)
        db.firestoreSettings = FirebaseFirestoreSettings.Builder()
            .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
        db.useEmulator(emulatorHost, 8080)
        if (name != "guest") {
            val user = requireNotNull(auth.signInWithEmailAndPassword(name + "@pointify-demo.invalid",
                "DemoOnly-Pointify-123!").await().user)
            assertEquals(verified, user.isEmailVerified)
        }
        try {
            CommunityAuth(app, FirebaseEnvironment.PREVIEW)
            fail("Demo app must not enter the live Auth adapter")
        } catch (_: IllegalArgumentException) {}
        try {
            FirestoreCommunityRepository(app, FirebaseEnvironment.PRODUCTION)
            fail("Demo app must not enter the live repository")
        } catch (_: IllegalArgumentException) {}
        return FirestoreCommunityRepository.forDemoEmulator(app)
    }

    private suspend fun assertExactVisibilityRejected(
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
        assertTrue("Invalid exact visibility transition must be rejected", rejected)
        assertEquals(observed, repository.loadOwnPublications().single { it.id == observed.id })
    }

    private suspend fun assertExactVisibilityTransitions(
        repository: FirestoreCommunityRepository, guest: FirestoreCommunityRepository, id: String,
    ) {
        val published = repository.loadOwnPublications().single { it.id == id }
        val incarnation = requireNotNull(published.incarnation)
        val initialRevision = requireNotNull(published.sourceRevision)
        val generation = requireNotNull(FirebaseAuth.getInstance(apps.first()).currentUser?.metadata?.creationTimestamp)
        assertTrue(generation > 0)
        assertExactVisibilityRejected(repository, published, incarnation, generation, "1970-01-01T00:00:00Z", false)
        assertExactVisibilityRejected(repository, published, incarnation, generation + 1, initialRevision, false)
        assertExactVisibilityRejected(repository, published, "1:0", generation, initialRevision, false)
        assertExactVisibilityRejected(repository, published, incarnation, generation, initialRevision, true)
        assertTrue(guest.loadGallery().any { it.id == id })

        repository.changeExactLocalVisibility(id, incarnation, generation, initialRevision, restore = false)
        val hidden = repository.loadOwnPublications().single { it.id == id }
        val hiddenRevision = requireNotNull(hidden.sourceRevision)
        assertEquals(PublicationStatus.HIDDEN, hidden.status)
        assertEquals(incarnation, hidden.incarnation)
        assertTrue(hidden.canRestore)
        assertNotEquals(initialRevision, hiddenRevision)
        assertTrue(guest.loadGallery().none { it.id == id })
        assertExactVisibilityRejected(repository, hidden, incarnation, generation, initialRevision, true)
        assertExactVisibilityRejected(repository, hidden, incarnation, generation, hiddenRevision, false)

        // A delayed cancellation of the same already-hidden exact receipt is a no-op.
        assertTrue(repository.hideNewPublication(id, incarnation, generation))
        assertEquals(hidden, repository.loadOwnPublications().single { it.id == id })

        repository.changeExactLocalVisibility(id, incarnation, generation, hiddenRevision, restore = true)
        val restored = repository.loadOwnPublications().single { it.id == id }
        assertEquals(PublicationStatus.PUBLISHED, restored.status)
        assertEquals(incarnation, restored.incarnation)
        assertNotEquals(hiddenRevision, restored.sourceRevision)
        assertEquals(published.thumbnail, restored.thumbnail)
        assertTrue(guest.loadGallery().any { it.id == id })
    }

    @Test fun realSdkGuestCatalogAndVerifiedParticipation() = runBlocking {
        withTimeout(90000) {
            try {
                val alice = account("alice")
                val bob = account("bob")
                val stranger = account("stranger", verified = false)
                val guest = account("guest")
                val pointer = CommunityPointer("Arrow",-1,-16777216,28.0,1.5,1.0,0.16,0.12)
                val profile = ProfileDraft("cosmic_otter_0042", "cosmic_otter_0042", CommunityAvatar(23, pointer))
                alice.saveMyProfile(profile)
                assertEquals(profile, alice.loadMyProfile())
                val request = PublicationRequest("local","Demo arrow","",CommunityCategory.CLASSIC)
                val id = alice.createDraft(1,request,CommunityDesignPayload(pointer,null))
                assertTrue(bob.loadGallery().none { it.id == id })
                assertTrue(guest.loadGallery().none { it.id == id })
                val author = id.substringBeforeLast('_')
                val scoped = CatalogQuery(creatorId = author)
                assertTrue(bob.loadPage(scoped).designs.isEmpty())
                val ownDraft = alice.loadOwnPublications().single()
                assertEquals(PublicationStatus.DRAFT, ownDraft.status)
                assertEquals(pointer, ownDraft.thumbnail)
                assertTrue(bob.loadOwnPublications().isEmpty())
                alice.publishDraft(id)
                assertEquals("Pointer 1", bob.loadGallery().single { it.id == id }.title)
                assertEquals("", bob.loadGallery().single { it.id == id }.description)
                assertTrue(guest.isPublicCatalog())
                assertTrue(guest.loadGallery().any { it.id == id })
                val bobOther = bob.createDraft(1, request, CommunityDesignPayload(pointer, null))
                bob.publishDraft(bobOther)
                assertEquals(listOf(id), bob.loadPage(scoped).designs.map { it.id })
                assertTrue(stranger.loadGallery().any { it.id == id })
                assertEquals(pointer, guest.downloadPublished(id).payload.pointer)
                assertNull(stranger.loadSocial(id).viewerId)
                assertEquals(pointer,bob.downloadPublished(id).payload.pointer)
                assertEquals(1,bob.setStar(id,true).rating)
                assertEquals(1,bob.setStar(id,true).rating)
                assertEquals(0,bob.setStar(id,false).rating)
                val reacted = bob.setReaction(id, "🐙")
                assertEquals("🐙", reacted.reaction)
                assertTrue(reacted.comments.isEmpty())
                assertEquals(null, bob.setReaction(id, null).reaction)
                bob.reportDesign(id,ReportReason.OTHER,"")
                try {
                    stranger.setReaction(id, "🐙")
                    fail("Unverified accounts cannot react")
                } catch (e: FirebaseFirestoreException) {
                    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, e.code)
                }
                try {
                    alice.createDraft(2, request, CommunityDesignPayload(pointer, byteArrayOf(1, 2, 3)))
                    fail("Image-bearing draft accepted")
                } catch (_: IllegalArgumentException) {}
                try {
                    alice.uploadDraftIcon(id, byteArrayOf(1, 2, 3))
                    fail("Icon upload accepted")
                } catch (_: UnsupportedOperationException) {}
                assertNull(guest.downloadPublished(id).payload.imageCopy())
                assertEquals(setOf(PublicationStatus.PUBLISHED),alice.loadOwnPublications().map { it.status }.toSet())
                assertExactVisibilityTransitions(alice, guest, id)
                alice.hideOwnDesign(id)
                assertTrue(bob.loadGallery().none { it.id == id })
                assertTrue(bob.loadPage(scoped).designs.isEmpty())
                val hidden = alice.loadOwnPublications().single { it.id == id }
                assertEquals(PublicationStatus.HIDDEN, hidden.status)
                assertEquals(pointer, hidden.thumbnail)
                assertTrue(bob.loadOwnPublications().none { it.id == id })
                bob.closeSession()
                try { bob.loadGallery(); fail("Closed repository must reject reads") }
                catch (_: IllegalStateException) { }
            } finally {
                for (app in apps) {
                    FirebaseAuth.getInstance(app).signOut()
                    FirebaseFirestore.getInstance(app).terminate().await()
                    app.delete()
                }
            }
        }
        Unit
    }
}
