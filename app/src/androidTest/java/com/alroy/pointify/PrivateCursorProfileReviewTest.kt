package com.alroy.pointify

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateCursorProfileReviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun readsOnlyAfterTapAndClearsOnSignOut() {
        val gateway = ReviewGateway()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            val executor = BackupActionRunner(rememberCoroutineScope(), { true }, {}) {}
            PrivateCursorProfileReview(gateway, executor) { true }
        }
        compose.runOnIdle { assertEquals(0, gateway.reads) }
        compose.onNodeWithText(context.getString(R.string.backup_profiles_action)).performClick()
        compose.onNodeWithText(context.getString(R.string.backup_profiles_empty)).assertExists()
        compose.runOnIdle {
            assertEquals(1, gateway.reads)
            gateway.session.value = null
        }
        compose.onNodeWithText(
            context.getString(R.string.backup_profiles_empty)
        ).assertDoesNotExist()
        compose.onNodeWithText(
            context.getString(R.string.backup_profiles_action)
        ).assertDoesNotExist()
    }

    @Test
    fun cancellingDoesNotPersistAndConfirmedChoiceReopensWithoutWritingTheBackup() {
        val account = PrivateCursorAccount("test-${UUID.randomUUID()}", 5000L)
        val chosen = UUID(0L, 2L)
        val inventory = listOf(UUID(0L, 1L), chosen)
        val gateway = ReviewGateway(account, profileIndex(account, inventory))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val open = context.getString(R.string.backup_profiles_action)
        val label = context.getString(R.string.backup_profiles_choose, 2)
        val confirm = context.getString(R.string.backup_profiles_confirm)
        val dismiss = context.getString(android.R.string.cancel)
        val profiles = inventory.map {
            PrivateCursorScope(account.uid, account.createdAtMillis, it)
        }.toSet()
        val expected = PrivateCursorScope(account.uid, account.createdAtMillis, chosen)
        val store = PrivateCursorInstallationProfiles(context)
        compose.setContent {
            val executor = BackupActionRunner(rememberCoroutineScope(), { true }, {}) {}
            PrivateCursorProfileReview(gateway, executor) { true }
        }
        openAndSelect(open, label)
        compose.onNodeWithText(dismiss).performClick()
        assertNull(store.restoreSelection(account, profiles))
        openAndSelect(open, label)
        compose.onNodeWithText(confirm).performClick()
        compose.waitUntil(5_000) {
            store.restoreSelection(account, profiles) == expected &&
                compose.onAllNodesWithText(confirm).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(open).performClick()
        waitForRow(label)
        compose.onNodeWithText(label).assertIsSelected()
    }

    private fun openAndSelect(open: String, label: String) {
        compose.onNodeWithText(open).performClick()
        waitForRow(label)
        compose.onNodeWithText(label).performClick().assertIsSelected()
    }

    private fun waitForRow(label: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun profileIndex(account: PrivateCursorAccount, ids: List<UUID>): ByteArray {
        val buffer = ByteBuffer.allocate(16 + ids.size * 16)
            .putInt(0x50464931)
            .putLong(account.createdAtMillis)
            .putInt(ids.size)
        ids.forEach { buffer.putLong(it.mostSignificantBits).putLong(it.leastSignificantBits) }
        return buffer.array()
    }

    private class ReviewGateway(
        private val account: PrivateCursorAccount = PrivateCursorAccount("test-owner", 5000L),
        private val bytes: ByteArray? = null
    ) : CloudBackupGateway {
        override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())
        var reads = 0

        override fun privateCursorBinding(
            session: CloudBackupSession
        ): PrivateCursorRemoteInventory? = PrivateCursorRemoteInventory(account, session)
            .takeIf { isCurrent(session) }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
            check(isCurrent(session))
            reads++
            return bytes?.let { CloudBackupSnapshot(object : CloudBackupRevision {}, it) }
        }

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ): Unit = error("Read-only UI must not write")

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ): Unit = error("Read-only UI must not delete")
    }
}
