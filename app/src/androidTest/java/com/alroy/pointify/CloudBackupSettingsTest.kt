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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.StudioState
import kotlinx.coroutines.flow.MutableStateFlow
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
        compose.onNodeWithText(text(R.string.backup_export)).assertExists()
        compose.onNodeWithText(text(R.string.backup_import)).assertExists()
        compose.onNodeWithText(text(R.string.cloud_backup_opt_in)).assertDoesNotExist()
    }

    @Test
    fun explicitOptInDoesNotReadAndAccountChangeDiscardsReview() {
        val fixture = BackupGatewayFixture()
        render(fixture)
        click(R.string.cloud_backup_opt_in)
        compose.runOnIdle { assertEquals(0, fixture.reviews) }
        click(R.string.cloud_backup_check)
        compose.runOnIdle { assertEquals(1, fixture.reviews) }
        compose.onNodeWithText(text(R.string.cloud_backup_save)).assertExists()
        compose.runOnIdle { fixture.session.value = CloudBackupSession() }
        compose.onNodeWithText(text(R.string.cloud_backup_opt_in)).assertExists()
        compose.onNodeWithText(text(R.string.cloud_backup_save)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, fixture.writes) }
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

    private fun render(gateway: CloudBackupGateway?) {
        compose.setContent {
            var busy by remember { mutableStateOf(false) }
            MaterialTheme {
                CompositionLocalProvider(LocalCloudBackupGateway provides gateway) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        StudioBackupSection(StudioState(), Modifier, { !busy }) { busy = it }
                    }
                }
            }
        }
    }

    private fun click(label: Int) {
        compose.onNodeWithText(text(label)).performScrollTo().performClick()
    }

    private fun text(id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}

private class BackupGatewayFixture : CloudBackupGateway {
    override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())
    var reviews = 0
        private set
    var writes = 0
        private set

    override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
        check(isCurrent(session))
        reviews++
        return null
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
