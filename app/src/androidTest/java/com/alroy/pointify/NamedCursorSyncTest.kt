package com.alroy.pointify

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NamedCursorSyncTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun committedLocalSaveReappearsOnSameVerifiedAccountAfterRelogin() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val localId = UUID.randomUUID().toString()
        val service = FakeNamedGateway()
        val images = LocalImages(context)
        var mounted: NamedCursorSync? = null
        compose.setContent {
            CompositionLocalProvider(
                LocalCloudBackupGateway provides service,
                LocalNamedCursorCloudGateway provides service
            ) {
                NamedCursorSyncHost(images) {
                    val sync = LocalNamedCursorSync.current
                    mounted = sync
                    val selected = sync?.selected
                    Text(sync?.profiles?.singleOrNull { it.id == selected }?.name ?: "No profile")
                }
            }
        }
        compose.waitUntil(8_000) { service.writes == 1 }
        val first = compose.runOnIdle { checkNotNull(mounted) }
        compose.waitUntil(8_000) { first.selected != null }
        val before = runBlocking { store.states.first() }
        val persistence = StudioPersistence(store, first::captureSave)
        val expected = "Restored fixture"
        try {
            runBlocking { persistence.saveDesign(localId, expected, StudioState().draft) }
            compose.waitUntil(8_000) { service.writes == 2 }
            compose.runOnIdle { service.session.value = null }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText("No profile").fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnIdle { service.session.value = CloudBackupSession() }
            compose.waitUntil(8_000) {
                compose.runOnIdle {
                    val current = mounted
                    current != null && current !== first && current.profiles?.size == 1
                }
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

    private class FakeNamedGateway :
        CloudBackupGateway,
        NamedCursorCloudGateway {
        val account = PrivateCursorAccount("named-fixture-${UUID.randomUUID()}", 50L)
        override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())

        @Volatile var writes = 0

        @Volatile var backup: CloudBackupSnapshot? = null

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
            backup = CloudBackupSnapshot(object : CloudBackupRevision {}, bytes.copyOf())
            writes++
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
