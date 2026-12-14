package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudBackupSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun noProviderLeavesFileBackupAndNoAccountActions() {
        render(null)
        compose.onNodeWithText(text(R.string.backup_device_title)).assertExists()
        compose.onNodeWithText(text(R.string.backup_device_warning)).assertExists()
        compose.onNodeWithText(text(R.string.backup_action_save)).assertExists()
        compose.onNodeWithText(text(R.string.backup_action_restore)).assertExists()
        compose.onNodeWithText(text(R.string.backup_account_title)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.cloud_backup_opt_in)).assertDoesNotExist()
    }

    @Test
    fun explicitOptInDoesNotReadAndAccountChangeDiscardsReview() {
        val fixture = BackupGatewayFixture()
        render(fixture)
        click(R.string.cloud_backup_opt_in)
        compose.runOnIdle { assertEquals(0, fixture.reviews) }
        compose.onNodeWithText(text(R.string.backup_account_no_copy)).assertDoesNotExist()
        clickAccount("account-backup-save")
        compose.runOnIdle {
            assertEquals(1, fixture.reviews)
            assertEquals(0, fixture.writes)
        }
        dialogText(R.string.cloud_backup_save).assertExists()
        compose.runOnIdle { fixture.session.value = CloudBackupSession() }
        compose.onNodeWithText(text(R.string.cloud_backup_opt_in)).assertExists()
        dialogText(R.string.cloud_backup_save).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, fixture.writes) }
    }

    @Test
    fun directRestoreReviewsRealArchiveAndCanBeCanceledInRtl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = runBlocking { StudioBackupOperations(context).exportForAccount(StudioState()) }
        val fixture = BackupGatewayFixture().apply {
            snapshot = CloudBackupSnapshot(FixtureRevision, bytes)
        }
        render(fixture, layout = LayoutDirection.Rtl)
        click(R.string.cloud_backup_opt_in)
        compose.onNodeWithText(text(R.string.backup_account_copy_available)).assertDoesNotExist()
        clickAccount("account-backup-restore")
        compose.waitUntil(10_000) {
            compose.onAllNodes(
                hasText(text(R.string.backup_restore_confirm)) and hasClickAction() and
                    hasAnyAncestor(isDialog())
            ).fetchSemanticsNodes().size == 1
        }
        dialogText(R.string.backup_restore_confirm).assertExists()
        dialogText(android.R.string.cancel).performClick()
        compose.onNodeWithText(text(R.string.backup_account_copy_available)).assertExists()
        dialogText(R.string.backup_restore_confirm).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, fixture.reviews)
            assertEquals(0, fixture.writes)
        }
        click(R.string.backup_account_disconnect_here)
        compose.onNodeWithTag("account-backup-restore").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.backup_account_copy_available)).assertDoesNotExist()
    }

    @Test
    fun backupResultReusesPoliteStatusAndClearsOldFeedback() {
        val result = mutableStateOf<Int?>(null)
        compose.setContent { MaterialTheme { BackupResultStatus(result.value) } }
        val status = compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        )
        status.assertExists()
        compose.runOnIdle { result.value = R.string.backup_invalid_file }
        compose.onNodeWithText(text(R.string.backup_invalid_file)).assertExists()
        status.assertExists()
        compose.runOnIdle { result.value = null }
        compose.onNodeWithText(text(R.string.backup_invalid_file)).assertDoesNotExist()
        compose.runOnIdle { result.value = R.string.backup_restored }
        compose.onNodeWithText(text(R.string.backup_restored)).assertExists()
        status.assertExists()
    }

    private fun render(
        gateway: CloudBackupGateway?,
        layout: LayoutDirection = LayoutDirection.Ltr
    ) {
        compose.setContent {
            var busy by remember { mutableStateOf(false) }
            MaterialTheme {
                CompositionLocalProvider(
                    LocalCloudBackupGateway provides gateway,
                    LocalLayoutDirection provides layout
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        StudioBackupSection(StudioState(), Modifier, { !busy }) { busy = it }
                    }
                }
            }
        }
    }

    private fun dialogText(label: Int) =
        compose.onNode(hasText(text(label)) and hasClickAction() and hasAnyAncestor(isDialog()))

    private fun clickAccount(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun click(label: Int) {
        compose.onNodeWithText(text(label)).performScrollTo().performClick()
    }

    private fun text(id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}

private object FixtureRevision : CloudBackupRevision

private class BackupGatewayFixture : CloudBackupGateway {
    override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())
    var snapshot: CloudBackupSnapshot? = null
    var reviews = 0
        private set
    var writes = 0
        private set

    override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
        check(isCurrent(session))
        reviews++
        return snapshot
    }

    override suspend fun save(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision?,
        bytes: ByteArray
    ) {
        check(isCurrent(session))
        writes++
    }

    override suspend fun delete(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision
    ) {
        check(isCurrent(session))
        writes++
    }
}
