package com.alroy.pointify

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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

    private class ReviewGateway : CloudBackupGateway {
        override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())
        var reads = 0

        override fun privateCursorBinding(
            session: CloudBackupSession
        ): PrivateCursorRemoteInventory? =
            PrivateCursorRemoteInventory(PrivateCursorAccount("test-owner", 5000L), session)
                .takeIf { isCurrent(session) }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
            check(isCurrent(session))
            reads++
            return null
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
