package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.PublicationOutcome
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.saveProfile
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioBackgroundShareTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun rootUploadProgressSurvivesEditorReentryAndDoesNotLeakAcrossSessions() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("upload-fixture", "Test design", PointerDesign())
        val gate = CompletableDeferred<Unit>()
        val owner = "fixture-owner"
        var writes = 0
        tasks.start(this, owner, profile) { beforeWrite ->
            beforeWrite()
            writes++
            gate.await()
        }
        val first = activeStudioUploadState(tasks.phase(owner, profile), owner)
        assertEquals(R.string.library_community_publishing, first?.label)
        assertFalse(requireNotNull(first).allowNew)
        // Both reads represent different editor entries observing the same root-owned attempt.
        val reopened = activeStudioUploadState(tasks.phase(owner, profile), owner)
        assertEquals(first.label, reopened?.label)
        assertNull(activeStudioUploadState(tasks.phase("other", profile), "other"))
        assertNull(activeStudioUploadState(tasks.phase(owner, profile), null))
        assertEquals(1, writes)
        tasks.cancel()
        yield()
        assertNull(tasks.phase(owner, profile))
        assertEquals(1, writes)
        assertNull(activeStudioUploadState(StudioSharePhase.Verify, owner))
        gate.complete(Unit)
    }

    @Test
    fun cancelledSessionLateResponseCannotOverwriteNewSameKeyAttempt() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("late-fixture", "Test design", PointerDesign())
        val owner = "fixture-owner"
        val oldResponse = CompletableDeferred<Unit>()
        val newResponse = CompletableDeferred<Unit>()
        lateinit var oldJob: Job
        lateinit var newJob: Job
        var writes = 0
        tasks.start(this, owner, profile) { beforeWrite ->
            oldJob = checkNotNull(currentCoroutineContext()[Job])
            beforeWrite()
            writes++
            withContext(NonCancellable) { oldResponse.await() }
        }
        tasks.cancel()
        tasks.start(this, owner, profile) { beforeWrite ->
            newJob = checkNotNull(currentCoroutineContext()[Job])
            beforeWrite()
            writes++
            newResponse.await()
        }
        oldResponse.complete(Unit)
        oldJob.join()
        assertEquals(StudioSharePhase.Publishing, tasks.phase(owner, profile))
        assertEquals(2, writes)
        newResponse.complete(Unit)
        newJob.join()
        assertEquals(StudioSharePhase.Published, tasks.phase(owner, profile))
    }

    @Test
    fun editorCompositionReentryObservesSameRootUploadWithoutSecondSend() {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("navigation-fixture", "Test design", PointerDesign())
        val owner = "fixture-owner"
        val response = CompletableDeferred<Unit>()
        var visible by mutableStateOf(true)
        var writes = 0
        compose.setContent {
            val rootScope = rememberCoroutineScope()
            MaterialTheme {
                Column {
                    TextButton(onClick = {
                        tasks.start(rootScope, owner, profile) { beforeWrite ->
                            beforeWrite()
                            writes++
                            response.await()
                        }
                    }) { Text("Start fixture upload") }
                    if (visible) {
                        activeStudioUploadState(tasks.phase(owner, profile), owner)?.let { state ->
                            CommunityPublicationIcon(state.label)
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Start fixture upload").performClick()
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { visible = true }
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, writes)
            response.complete(Unit)
        }
        compose.waitUntil(5_000) { tasks.phase(owner, profile) == StudioSharePhase.Published }
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun publishedShareMenuAndStatusIconUseOneConfirmedAction() {
        val profile = SavedPointer("fixture", "Test design", PointerDesign())
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        var calls = 0
        val shared = StudioEditorCommunityState(
            R.string.library_community_published,
            action = { calls++ },
            actionLabel = R.string.studio_community_hide_action
        )
        compose.setContent {
            MaterialTheme {
                Column {
                    EditorCommunityShareMenu(
                        profile,
                        actions,
                        {},
                        profile.design,
                        null,
                        null,
                        shared.label,
                        shared
                    )
                    ConfirmedCommunityActionIcon(
                        shared.label,
                        requireNotNull(shared.actionLabel),
                        shared.action
                    )
                }
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("publish-saved-design").performClick()
        compose.onNodeWithTag("studio-community-dismiss").performClick()
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("publish-saved-design").performClick()
        compose.onNodeWithTag("studio-community-confirm").performClick()
        compose.runOnIdle { assertEquals(1, calls) }
        compose.onNodeWithTag("studio-community-status").performClick()
        compose.onNodeWithTag("studio-community-hint-action").performClick()
        compose.onNodeWithTag("studio-community-dismiss").performClick()
        compose.runOnIdle { assertEquals(1, calls) }
        compose.onNodeWithTag("studio-community-status").performClick()
        compose.onNodeWithTag("studio-community-hint-action").performClick()
        compose.onNodeWithTag("studio-community-confirm").performClick()
        compose.runOnIdle { assertEquals(2, calls) }
    }

    @Test
    fun updateAndHideStaySeparateInBothPublishedMenus() {
        val profile = SavedPointer("fixture-edited", "Test design", PointerDesign())
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        var updates = 0
        var hides = 0
        val shared = StudioEditorCommunityState(
            R.string.studio_community_published_local_edits,
            action = { updates++ },
            actionLabel = R.string.studio_community_update_action,
            secondaryAction = { hides++ },
            secondaryActionLabel = R.string.studio_community_hide_action
        )
        compose.setContent {
            MaterialTheme {
                Column {
                    EditorCommunityShareMenu(
                        profile,
                        actions,
                        {},
                        profile.design,
                        null,
                        null,
                        shared.label,
                        shared
                    )
                    ConfirmedCommunityActionIcon(
                        shared.label,
                        requireNotNull(shared.actionLabel),
                        shared.action,
                        shared.secondaryActionLabel,
                        shared.secondaryAction
                    )
                }
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("publish-saved-design").performClick()
        compose.onNodeWithTag("studio-community-confirm").performClick()
        compose.runOnIdle {
            assertEquals(1, updates)
            assertEquals(0, hides)
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("editor-secondary-community-action").performClick()
        compose.onNodeWithTag("studio-community-confirm").performClick()
        compose.runOnIdle { assertEquals(1, hides) }
        compose.onNodeWithTag("studio-community-status").performClick()
        compose.onNodeWithTag("studio-community-hint-secondary").performClick()
        compose.onNodeWithTag("studio-community-dismiss").performClick()
        compose.runOnIdle { assertEquals(1, hides) }
        compose.onNodeWithTag("studio-community-status").performClick()
        compose.onNodeWithTag("studio-community-hint-secondary").performClick()
        compose.onNodeWithTag("studio-community-confirm").performClick()
        compose.runOnIdle {
            assertEquals(1, updates)
            assertEquals(2, hides)
        }
    }

    @Test
    fun readStatusRetryUsesSharedActionInsteadOfMutationOrFallback() {
        val profile = SavedPointer("fixture-retry", "Test design", PointerDesign())
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var retries = 0
        var fallback = 0
        var shared by mutableStateOf(
            StudioEditorCommunityState(R.string.studio_community_checking)
        )
        val failed = StudioEditorCommunityState(
            R.string.studio_community_status_unavailable,
            action = {
                retries++
                shared = StudioEditorCommunityState(R.string.studio_community_checking)
            },
            actionLabel = R.string.studio_community_check_status
        )
        shared = failed
        compose.setContent {
            MaterialTheme {
                Column {
                    EditorCommunityShareMenu(
                        profile,
                        actions,
                        {},
                        profile.design,
                        null,
                        null,
                        shared.label,
                        shared
                    )
                    EditorCommunityStatusAction(
                        shared.label,
                        EditorCommunityIconContext(exactAction = shared),
                        readStatus = { fallback++ }
                    )
                }
            }
        }
        compose.onNodeWithTag("studio-community-status").performClick()
        compose.onNodeWithTag("studio-community-hint-action").performClick()
        compose.onNodeWithTag("studio-community-confirm").assertDoesNotExist()
        compose.onNodeWithTag("studio-community-checking").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(0, fallback)
            shared = failed
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithText(context.getString(R.string.studio_community_check_status))
            .assertIsDisplayed().performClick()
        compose.onNodeWithTag("studio-community-confirm").assertDoesNotExist()
        compose.onNodeWithTag("studio-community-checking").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, retries)
            assertEquals(0, fallback)
        }
    }

    @Test
    fun shareMenuLeavesLocalDesignAndEditorAvailableDuringUnknownRemoteWrite() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val id = UUID.randomUUID().toString()
        val draft = PointerDesign()
        val profile = CompletableDeferred<SavedPointer>()
        val tasks = StudioBackgroundShares()
        val response = CompletableDeferred<Unit>()
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        try {
            compose.setContent {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    Column {
                        EditorShareMenu(null, actions, shareImage = {}, shareToCommunity = {
                            scope.launch {
                                val local = store.changeAndRead {
                                    it.saveProfile(id, "Test design", draft, localAuthoring = true)
                                }.saved.single { it.id == id }
                                tasks.start(scope, "fixture", local) { beforeWrite ->
                                    beforeWrite()
                                    response.await()
                                }
                                profile.complete(local)
                            }
                        })
                        TextButton(onClick = {}) { Text("Editor still available") }
                    }
                }
            }
            compose.onNodeWithTag("editor-share-menu").performClick()
            compose.onNodeWithTag("publish-saved-design").performClick()
            compose.waitUntil(5_000) { profile.isCompleted }
            val saved = runBlocking { profile.await() }
            assertEquals(StudioSharePhase.Publishing, tasks.phase("fixture", saved))
            compose.onNodeWithText("Editor still available").assertIsDisplayed().performClick()
            assertEquals(saved, runBlocking { store.states.first().saved.single { it.id == id } })
            compose.runOnIdle {
                response.completeExceptionally(IllegalStateException("Unknown result"))
            }
            compose.waitUntil(5_000) { tasks.phase("fixture", saved) == StudioSharePhase.Verify }
            assertNull(tasks.retry("fixture", saved))
            assertEquals(saved, runBlocking { store.states.first().saved.single { it.id == id } })
        } finally {
            response.cancel()
            runBlocking {
                store.change { state ->
                    state.copy(
                        saved = state.saved.filterNot {
                            it.id ==
                                id
                        }
                    )
                }
            }
        }
    }

    @Test
    fun processingCanOnlyCancelTheExactAttemptBeforeItsServerWrite() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("first", "Test design", PointerDesign())
        val other = profile.copy(id = "other")
        val preWrite = CompletableDeferred<Unit>()
        var remoteWrites = 0
        tasks.start(this, "fixture", profile) { beforeWrite ->
            preWrite.await()
            beforeWrite()
            remoteWrites++
        }
        assertNull(tasks.cancelBeforeWrite("other account", profile))
        assertNull(tasks.cancelBeforeWrite("fixture", other))
        val cancelFirst = requireNotNull(tasks.cancelBeforeWrite("fixture", profile))
        cancelFirst()
        yield()
        assertNull(tasks.phase("fixture", profile))
        assertNull(tasks.retry("fixture", profile))
        assertEquals(0, remoteWrites)

        val gate = CompletableDeferred<Unit>()
        val remoteResult = CompletableDeferred<Unit>()
        tasks.start(this, "fixture", profile) { beforeWrite ->
            gate.await()
            beforeWrite()
            remoteWrites++
            remoteResult.await()
        }
        // Even a retained click handler cannot cancel a replacement attempt.
        cancelFirst()
        assertEquals(StudioSharePhase.Publishing, tasks.phase("fixture", profile))
        val cancelSecond = requireNotNull(tasks.cancelBeforeWrite("fixture", profile))
        gate.complete(Unit)
        yield()
        assertEquals(1, remoteWrites)
        assertNull(tasks.cancelBeforeWrite("fixture", profile))
        cancelSecond()
        remoteResult.complete(Unit)
        yield()
        assertEquals(StudioSharePhase.Published, tasks.phase("fixture", profile))
    }

    @Test
    fun lateCancelWaitsForTheSameReceiptAndDoesNotHideTwice() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("late", "Test design", PointerDesign())
        val receipt = CompletableDeferred<Unit>()
        var requests = 0
        var hidden = 0
        tasks.start(
            this,
            "fixture",
            profile,
            onRemoteCancel = {
                requests++
                true
            },
            finishRemoteCancel = {
                hidden++
                true
            }
        ) { beforeWrite ->
            beforeWrite()
            receipt.await()
        }
        assertNull(tasks.cancelBeforeWrite("other", profile))
        assertNull(tasks.cancelBeforeWrite("fixture", profile.copy(id = "prior")))
        val cancel = requireNotNull(tasks.cancelBeforeWrite("fixture", profile))
        cancel()
        cancel()
        assertEquals(1, requests)
        assertEquals(0, hidden)
        assertNull(tasks.cancelBeforeWrite("fixture", profile))
        assertEquals(StudioSharePhase.Publishing, tasks.phase("fixture", profile))
        receipt.complete(Unit)
        yield()
        assertEquals(StudioSharePhase.Hidden, tasks.phase("fixture", profile))
        assertEquals(1, hidden)
        cancel()
        assertEquals(1, hidden)
        assertNull(tasks.retry("fixture", profile))
    }

    @Test
    fun openedProcessingCancelCanSettleAfterAcknowledgementWithoutNewCancelAction() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("late-ack", "Test design", PointerDesign())
        val receipt = CompletableDeferred<Unit>()
        var hidden = 0
        tasks.start(
            this,
            "fixture",
            profile,
            onRemoteCancel = { true },
            finishRemoteCancel = {
                hidden++
                true
            }
        ) { beforeWrite ->
            beforeWrite()
            receipt.await()
        }
        val captured = requireNotNull(tasks.cancelBeforeWrite("fixture", profile))
        receipt.complete(Unit)
        yield()
        assertEquals(StudioSharePhase.Published, tasks.phase("fixture", profile))
        assertNull(tasks.cancelBeforeWrite("fixture", profile))
        captured()
        yield()
        assertEquals(StudioSharePhase.Hidden, tasks.phase("fixture", profile))
        assertEquals(1, hidden)
        captured()
        assertEquals(1, hidden)
    }

    @Test
    fun unknownRemoteAckRetainsVerificationWithoutAnotherWrite() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("unknown", "Test design", PointerDesign())
        val response = CompletableDeferred<Unit>()
        var hidden = 0
        tasks.start(
            this,
            "fixture",
            profile,
            onRemoteCancel = { true },
            finishRemoteCancel = {
                hidden++
                true
            }
        ) { beforeWrite ->
            beforeWrite()
            response.await()
        }
        requireNotNull(tasks.cancelBeforeWrite("fixture", profile))()
        response.completeExceptionally(IllegalStateException("Unknown result"))
        yield()
        assertEquals(StudioSharePhase.Verify, tasks.phase("fixture", profile))
        assertEquals(0, hidden)
        assertNull(tasks.retry("fixture", profile))
    }

    @Test
    fun persistedIntentCanClaimOnlyAcknowledgedExactReceiptOnceAfterRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uid = "synthetic-cancel-fixture"
        val id = UUID.randomUUID().toString()
        val intent = StudioUploadCancellation(context, uid, id, "revision", 100L)
        val reopened = StudioUploadCancellation(context, uid, id, "revision", 100L)
        val prior = PublicationOutcome.Published("synthetic_1", "1:1")
        val exact = PublicationOutcome.Published("synthetic_1", "2:2")
        val other = StudioUploadCancellation(context, "other", id, "revision", 100L)
        val newer = StudioUploadCancellation(context, uid, id, "revision", 101L)
        try {
            assertTrue(intent.request())
            assertTrue(reopened.hasUnresolvedCancel())
            assertFalse(reopened.claimRemoval(exact, requireCurrentAttempt = false))
            assertFalse(reopened.recordReceipt(exact))
            assertTrue(intent.recordReceipt(exact))
            assertTrue(intent.recordReceipt(exact))
            assertFalse(reopened.claimRemoval(prior, requireCurrentAttempt = false))
            assertFalse(other.claimRemoval(exact, requireCurrentAttempt = false))
            assertFalse(newer.claimRemoval(exact, requireCurrentAttempt = false))
            assertTrue(reopened.claimRemoval(exact, requireCurrentAttempt = false))
            assertFalse(intent.claimRemoval(exact))
            assertFalse(reopened.claimRemoval(exact, requireCurrentAttempt = false))
            reopened.complete(exact)
            assertFalse(intent.hasUnresolvedCancel())
        } finally {
            context.getSharedPreferences("owned_publication_links", 0).edit()
                .remove(intent.key).commit()
        }
    }

    @Test
    fun renamedOrEditedSavedDesignCannotStartAnotherInFlightPublication() = runBlocking {
        val tasks = StudioBackgroundShares()
        val original = SavedPointer("same", "Original", PointerDesign())
        val renamed = original.copy(name = "Renamed")
        val different = original.copy(id = "distinct")
        val response = CompletableDeferred<Unit>()
        var writes = 0
        tasks.start(this, "fixture", original) { beforeWrite ->
            beforeWrite()
            writes++
            response.await()
        }
        tasks.start(this, "fixture", renamed) { error("Duplicate submission") }
        assertEquals(StudioSharePhase.Publishing, tasks.phase("fixture", renamed))
        assertNull(tasks.cancelBeforeWrite("fixture", renamed))
        tasks.start(this, "fixture", different) { beforeWrite ->
            beforeWrite()
            writes++
        }
        assertEquals(2, writes)
        response.completeExceptionally(IllegalStateException("Unknown result"))
        yield()
        assertEquals(StudioSharePhase.Verify, tasks.phase("fixture", original))
    }

    @Test
    fun regularReservationIsCreateOnlyAndSurvivesAnUnknownAck() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val uid = "synthetic-regular-reservation"
        val id = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        try {
            val results = List(12) {
                async(Dispatchers.Default) {
                    runCatching { markStudioPublicationPending(context, uid, id) }.isSuccess
                }
            }.awaitAll()
            assertEquals(1, results.count { it })
            assertEquals(StoredPublicationLink.Pending, readStoredPublicationLink(context, uid, id))
            assertTrue(runCatching { markStudioPublicationPending(context, uid, id) }.isFailure)
            markStudioPublicationPending(context, uid, other)
            savePublishedLibraryLink(
                context,
                uid,
                id,
                "revision",
                PublicationOutcome.Published("fixture_1", "1:1")
            )
            assertTrue(runCatching { markStudioPublicationPending(context, uid, id) }.isFailure)
            assertTrue(readStoredPublicationLink(context, uid, id) is StoredPublicationLink.Known)
        } finally {
            context.getSharedPreferences("owned_publication_links", 0).edit()
                .remove("$uid:$id").remove("$uid:$other").commit()
        }
    }

    @Test
    fun unsupportedExactRemovalDoesNotClaimCancellationSucceeded() = runBlocking {
        val tasks = StudioBackgroundShares()
        val profile = SavedPointer("unsupported", "Test design", PointerDesign())
        val receipt = CompletableDeferred<Unit>()
        tasks.start(this, "fixture", profile, onRemoteCancel = { true }) { beforeWrite ->
            beforeWrite()
            receipt.await()
        }
        requireNotNull(tasks.cancelBeforeWrite("fixture", profile))()
        receipt.complete(Unit)
        yield()
        assertTrue(tasks.phase("fixture", profile) == StudioSharePhase.Verify)
        assertNull(tasks.retry("fixture", profile))
    }
}
