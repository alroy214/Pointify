package com.alroy.pointify

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateCursorAutoRestoreTest {
    // Queue IO completions for the Compose test clock running on Android Main.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createComposeRule(effectContext = StandardTestDispatcher())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun loadsPrivateDesignsOnOpenWithoutWritingStudioAndClosesOnSignOut() {
        val gateway = RestoreGateway()
        val before = runBlocking { StudioStore(context).states.first() }
        val label = context.getString(R.string.backup_copy_account_design, "Remote cursor")
        compose.setContent {
            CompositionLocalProvider(LocalCloudBackupGateway provides gateway) {
                PrivateCursorAutomaticRestore {
                    RestoredAccountDesigns(
                        StudioBackupOperations(context),
                        BackupActionRunner(rememberCoroutineScope(), { true }, {}) {},
                        { true },
                        AccountBackupFeedback()
                    )
                }
            }
        }
        compose.waitUntil(5_000) { gateway.reads > 0 }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("restored-account-designs").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("restored-account-designs").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Remote cursor").assertIsDisplayed()
        compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled()
        assertEquals(before, runBlocking { StudioStore(context).states.first() })
        compose.runOnIdle {
            gateway.session.value = null
            assertNull(gateway.privateCursorBinding(gateway.origin))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("Remote cursor").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithContentDescription(label).assertDoesNotExist()
        compose.onNodeWithText("Remote cursor").assertDoesNotExist()
        assertEquals(before, runBlocking { StudioStore(context).states.first() })
    }

    @Test
    fun oldAccountCannotApplyResultsAndNamedSelectionSkipsLegacyCloudRead() = runBlocking {
        val install = PrivateCursorInstallationProfiles(context)
        val gateway = RestoreGateway()
        val first = checkNotNull(gateway.privateCursorBinding(gateway.origin))
        val selection =
            PrivateCursorScope(first.account.uid, first.account.createdAtMillis, UUID.randomUUID())
        check(install.rememberSelection(first.account, selection, setOf(selection)))
        assertNull(readDefaultPrivateCursorDesigns(gateway, first, install))
        assertEquals(0, gateway.reads)
        val second = RestoreGateway()
        val binding = checkNotNull(second.privateCursorBinding(second.origin))
        second.onRead = { second.session.value = CloudBackupSession() }
        assertNull(readDefaultPrivateCursorDesigns(second, binding, install))
        assertEquals(1, second.reads)
    }

    private class RestoreGateway : CloudBackupGateway {
        val origin = CloudBackupSession()
        override val session = MutableStateFlow<CloudBackupSession?>(origin)
        private val account = PrivateCursorAccount("restore-test-${UUID.randomUUID()}", 1L)
        var onRead: () -> Unit = {}

        @Volatile var reads = 0

        override fun privateCursorBinding(
            session: CloudBackupSession
        ): PrivateCursorRemoteInventory? =
            PrivateCursorRemoteInventory(account, session).takeIf { isCurrent(session) }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
            check(isCurrent(session))
            reads++
            onRead()
            val state = StudioState().let {
                it.copy(
                    saved = listOf(
                        SavedPointer(UUID.randomUUID().toString(), "Remote cursor", it.draft)
                    )
                )
            }
            val bytes = ByteArrayOutputStream().also {
                StudioBackupFiles.write(it, StudioBackups.capture(state)) {
                    error("Unexpected image")
                }
            }.toByteArray()
            return CloudBackupSnapshot(object : CloudBackupRevision {}, bytes)
        }

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ): Unit = error("Automatic restore must not write to the cloud")

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ): Unit = error("Automatic restore must not delete cloud data")
    }
}
