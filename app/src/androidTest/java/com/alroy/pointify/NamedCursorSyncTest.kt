package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NamedCursorSyncTest {
    // Queue IO completions for the Compose test clock running on Android Main.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test
    fun offlineSaveReappearsExactlyOnceAfterReloginEvenWhenAcknowledgementIsLost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val localId = UUID.randomUUID().toString()
        val service = FakeNamedGateway()
        val images = LocalImages(context)
        var mounted: NamedCursorSync? = null
        val online = mutableStateOf(true)
        mount(service, images, online) { mounted = it }
        compose.waitUntil(8_000) { mounted?.selected != null }
        val first = compose.runOnIdle { checkNotNull(mounted) }
        assertEquals(1, service.writes)
        val before = runBlocking { store.states.first() }
        val persistence = StudioPersistence(store, first::captureSave)
        val expected = "Restored fixture"
        try {
            compose.runOnIdle { online.value = false }
            compose.waitForIdle()
            awaitFixtureSave { persistence.saveDesign(localId, expected, StudioState().draft) }
            awaitStagedOfflineSave(first)
            assertEquals(1, service.writes)
            compose.runOnIdle { service.session.value = null }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText("No profile").fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnIdle {
                service.session.value = CloudBackupSession()
                service.loseNextAcknowledgement = true
                online.value = true
            }
            // The fake counts the server commit before the IO-backed replay handles the lost reply.
            compose.waitUntil(8_000) {
                compose.runOnIdle {
                    val relogged = mounted
                    service.writes == 2 && relogged != null && relogged !== first &&
                        relogged.failed && relogged.pending == 1
                }
            }
            reconnectAfterOfflineComposition(online)
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText("Pending: 0").fetchSemanticsNodes().isNotEmpty() &&
                    compose.runOnIdle { mounted != null && mounted !== first }
            }
            val bank = NamedCursorBank.read(checkNotNull(service.backup).bytes, service.account)
            assertEquals(
                listOf("Earlier backup", expected),
                bank.single().archive().metadata.saved.map { it.name }
            )
            val now = runBlocking { store.states.first() }
            assertEquals(before, now.copy(saved = now.saved.filterNot { it.id == localId }))
            assertEquals(2, service.writes)
        } finally {
            runBlocking { persistence.removeDesign(localId) }
        }
    }

    // Keep the instrumentation thread available to advance Compose while the fixture save
    // waits for an IO-backed queue update that may already hold the shared mutex.
    private fun awaitFixtureSave(save: suspend () -> Unit) {
        val result = AtomicReference<Result<Unit>?>(null)
        val job = CoroutineScope(Dispatchers.Main).launch {
            result.set(runCatching { save() })
        }
        try {
            compose.waitUntil(8_000) { result.get() != null }
            checkNotNull(result.get()).getOrThrow()
        } finally {
            job.cancel()
        }
    }

    private fun awaitStagedOfflineSave(sync: NamedCursorSync) {
        compose.runOnIdle {
            assertTrue("Queue staging failed", !sync.queueFailed)
            assertEquals(1, sync.pending)
        }
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("Pending: 1").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun reconnectAfterOfflineComposition(
        online: androidx.compose.runtime.MutableState<Boolean>
    ) {
        compose.runOnIdle { online.value = false }
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("Network: offline").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { online.value = true }
    }

    @Test
    fun verifiedSignInInitializesAutomaticallyAndLeavesLocalDesignsUntouched() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = runBlocking { StudioStore(context).states.first() }
        val service = FakeNamedGateway().also { it.session.value = null }
        var mounted: NamedCursorSync? = null
        mount(service, LocalImages(context), mutableStateOf(true)) { mounted = it }
        compose.waitForIdle()
        assertEquals(0, service.writes)
        compose.runOnIdle { service.session.value = CloudBackupSession() }
        compose.waitUntil(8_000) { mounted?.selected != null }
        assertEquals(1, service.writes)
        assertEquals(before, runBlocking { StudioStore(context).states.first() })
    }

    @Test
    fun deniedFirstBootstrapRetriesAfterTrustedGenerationAndPreservesLegacyDesigns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = runBlocking { StudioStore(context).states.first() }
        val service = FakeNamedGateway().also { it.denyNamedCreation = true }
        var mounted: NamedCursorSync? = null
        mount(service, LocalImages(context), mutableStateOf(true)) { mounted = it }

        compose.waitUntil(8_000) {
            compose.runOnIdle { mounted?.failed == true && mounted?.requiresEnrollment == true } &&
                compose.onAllNodesWithTag(
                    "named-cursor-sync-details"
                ).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(
                    "named-cursor-sync-start"
                ).fetchSemanticsNodes().isNotEmpty()
        }
        val diagnostic = "BANK_CREATE / PERMISSION_DENIED"
        assertEquals(diagnostic, compose.runOnIdle { mounted?.failureDetails })
        assertTrue(compose.onAllNodesWithText(diagnostic).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("named-cursor-sync-details").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText(diagnostic).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(diagnostic).assertIsDisplayed()
        assertEquals(0, service.writes)
        assertEquals(null, service.backup)
        assertEquals(before, runBlocking { StudioStore(context).states.first() })

        // A trusted external enrollment is modeled here; the app has no issuer or Rules bypass.
        compose.onNodeWithTag("named-cursor-sync-start").assertIsDisplayed()
        compose.runOnIdle { service.denyNamedCreation = false }
        compose.onNodeWithTag("named-cursor-sync-start").performClick()
        // The IO-backed model result and its rendered semantics must both settle.
        compose.waitUntil(8_000) {
            compose.runOnIdle { mounted?.selected != null && mounted?.failed == false } &&
                compose.onAllNodesWithTag(
                    "named-cursor-sync-details"
                ).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag(
                    "named-cursor-sync-start"
                ).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(null, compose.runOnIdle { mounted?.failureDetails })
        compose.onNodeWithTag("named-cursor-sync-details").assertDoesNotExist()
        compose.onNodeWithTag("named-cursor-sync-start").assertDoesNotExist()
        compose.onNodeWithText(diagnostic).assertDoesNotExist()
        val bank = NamedCursorBank.read(checkNotNull(service.backup).bytes, service.account)
        val savedNames = bank.single().archive().metadata.saved.map { it.name }
        assertEquals(listOf("Earlier backup"), savedNames)
        assertEquals(1, service.writes)
        assertEquals(before, runBlocking { StudioStore(context).states.first() })
    }

    @Test
    fun anExistingBankIsNotReplacedAndEachProfileCanBeSelected() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = FakeNamedGateway()
        val ids = List(2) { UUID.randomUUID() }
        val archive = encodeNamedArchive(StudioBackups.capture(StudioState())) { error("No image") }
        service.backup = CloudBackupSnapshot(
            object : CloudBackupRevision {},
            NamedCursorBank.write(
                ids.mapIndexed { index, id ->
                    NamedCursorProfile(id, "Profile ${index + 1}", archive)
                },
                service.account
            )
        )
        var mounted: NamedCursorSync? = null
        mount(service, LocalImages(context), mutableStateOf(true)) { mounted = it }
        compose.waitUntil(8_000) { mounted?.profiles?.size == 2 }
        val sync = compose.runOnIdle { checkNotNull(mounted) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals(0, service.writes)
        ids.forEachIndexed { index, id ->
            instrumentation.runOnMainSync {
                CoroutineScope(Dispatchers.Main).launch { sync.select(id) }
            }
            compose.waitUntil(8_000) { sync.selected == id }
            val save = compose.runOnIdle { checkNotNull(sync.captureSave()) }
            val cursor =
                SavedPointer(UUID.randomUUID().toString(), "Saved $index", StudioState().draft)
            awaitFixtureSave { save(cursor) }
            compose.waitUntil(8_000) { service.writes == index + 1 && sync.pending == 0 }
        }
        val profiles = NamedCursorBank.read(checkNotNull(service.backup).bytes, service.account)
        assertEquals(ids, profiles.map { it.id })
        assertEquals(
            listOf("Saved 0", "Saved 1"),
            profiles.map { it.archive().metadata.saved.single().name }
        )
    }

    private fun mount(
        service: FakeNamedGateway,
        images: LocalImages,
        online: androidx.compose.runtime.MutableState<Boolean>,
        update: (NamedCursorSync?) -> Unit
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalCloudBackupGateway provides service,
                LocalNamedCursorCloudGateway provides service
            ) {
                NamedCursorSyncHost(images, online = online.value) {
                    Column {
                        val sync = LocalNamedCursorSync.current
                        update(sync)
                        val selected = sync?.selected
                        val selectedName = sync?.profiles?.singleOrNull { it.id == selected }?.name
                        Text(selectedName ?: "No profile")
                        Text("Pending: ${sync?.pending ?: 0}")
                        if (!online.value) Text("Network: offline")
                        if (sync != null) {
                            val context = LocalContext.current
                            NamedCursorProfileControls(
                                sync,
                                remember(context) { StudioBackupOperations(context) },
                                BackupActionRunner(rememberCoroutineScope(), { true }, {}) {},
                                canStart = { true },
                                feedback = remember { AccountBackupFeedback() }
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun erasurePurgesOnlyOriginalAccountGenerationAndStopsItsFutureQueueWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "named-fixture-${UUID.randomUUID()}")
        val bank = NamedCursorOutbox(directory)
        val one = PrivateCursorScope("fake-owner", 100L, UUID.randomUUID())
        val later = one.copy(accountCreatedAtMillis = 101L)
        val second = PrivateCursorScope("other-owner", 100L, one.profileId)
        val id = UUID.randomUUID().toString()
        val cursor = SavedPointer(id, "Fixture", StudioState().draft)
        val bytes = packNamedCursor(cursor) { error("No image") }
        try {
            listOf(one, later, second).forEach { bank.add(it, id, null, bytes) { true } }
            assertTrue(bank.erase(PrivateCursorAccount(one.accountUid, one.accountCreatedAtMillis)))
            assertTrue(bank.pending(one).isEmpty())
            assertEquals(1, bank.pending(later).size)
            assertEquals(1, bank.pending(second).size)
            assertThrows(IllegalStateException::class.java) {
                bank.add(one, id, null, bytes) { true }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private class FakeNamedGateway :
        CloudBackupGateway,
        NamedCursorCloudGateway,
        NamedProfileSyncDiagnostics {
        val account = PrivateCursorAccount("named-fixture-${UUID.randomUUID()}", 50L)
        override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())

        @Volatile var writes = 0

        @Volatile var denyNamedCreation = false

        @Volatile var loseNextAcknowledgement = false

        @Volatile var backup: CloudBackupSnapshot? = null

        override fun namedProfileStatusCode(error: Exception): String? =
            if (error is SecurityException) "PERMISSION_DENIED" else null

        override fun privateCursorBinding(session: CloudBackupSession) =
            PrivateCursorRemoteInventory(account, session).takeIf { isCurrent(session) }

        override suspend fun reviewNamedProfiles(session: CloudBackupSession) = backup.also {
            check(isCurrent(session))
        }

        override suspend fun saveNamedProfiles(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray,
            stillSelected: () -> Boolean
        ) {
            check(isCurrent(session) && stillSelected() && backup?.revision === expectedRevision)
            if (denyNamedCreation && expectedRevision == null) {
                throw SecurityException("Synthetic create-only authorization denied")
            }
            backup = CloudBackupSnapshot(object : CloudBackupRevision {}, bytes.copyOf())
            writes++
            if (loseNextAcknowledgement) {
                loseNextAcknowledgement = false
                throw IOException("Fake connection lost after commit")
            }
        }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot {
            check(isCurrent(session))
            val initial = StudioState()
            val pointer =
                SavedPointer(UUID.randomUUID().toString(), "Earlier backup", initial.draft)
            val meta = StudioBackups.capture(initial.copy(saved = listOf(pointer)))
            return CloudBackupSnapshot(
                object : CloudBackupRevision {},
                encodeNamedArchive(meta) { error("No image") }
            )
        }

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ): Unit = error("Never replace legacy backup")

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ): Unit = error("Never delete legacy backup")
    }
}
