package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AccountDesignRecoveryUiTest {
    @get:Rule
    val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rows = List(15) { index ->
        AccountCopyRow(
            SavedPointer(UUID.randomUUID().toString(), "Design $index", StudioState().draft),
            "row-$index"
        )
    }
    private val archive = StudioBackupArchive(
        StudioBackups.capture(StudioState(saved = rows.map { it.pointer })),
        emptyMap()
    )

    @Test
    fun unresolvedSelectionHasVisibleRecheckThenMissingDownloadInRtl() {
        val selected = rows.last()
        val verifiedMissing = mutableStateOf(false)
        val requests = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AccountDesignList(
                        archive,
                        rows,
                        AccountCopyActions(
                            selected = setOf(selected.key),
                            local = emptySet(),
                            exact = rows.dropLast(1).map { it.key }.toSet(),
                            enabled = true,
                            select = {},
                            download = { items -> requests.addAll(items.map { it.key }) },
                            remove = { error("No removal authority") },
                            unresolved = if (verifiedMissing.value) {
                                emptySet()
                            } else {
                                setOf(selected.key)
                            },
                            missing = if (verifiedMissing.value) {
                                setOf(selected.key)
                            } else {
                                emptySet()
                            },
                            recheck = { verifiedMissing.value = true }
                        ),
                        dismiss = {}
                    )
                }
            }
        }
        val recheck = context.getString(R.string.account_design_recheck)
        val download = context.getString(R.string.account_design_download_selected)
        compose.onNodeWithText(recheck).assertIsDisplayed()
        compose.onNodeWithText(download).assertDoesNotExist()
        compose.onNodeWithText(recheck).performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), requests) }
        compose.onNodeWithText(download).assertIsDisplayed()
        compose.onNodeWithText(download).performClick()
        compose.runOnIdle { assertEquals(listOf(selected.key), requests) }
    }

    @Test
    fun provenUnlinkedEquivalentShowsCheckmarkWithoutCopyOrRemove() {
        val row = rows.first()
        compose.setContent {
            MaterialTheme {
                AccountDesignList(
                    archive,
                    listOf(row),
                    AccountCopyActions(
                        selected = setOf(row.key),
                        local = emptySet(),
                        exact = setOf(row.key),
                        enabled = true,
                        select = {},
                        download = { error("Must not duplicate an equivalent design") },
                        remove = { error("No linked device removal authority") },
                        canRemoveDevice = true
                    ),
                    dismiss = {}
                )
            }
        }
        compose.onNodeWithContentDescription(context.getString(R.string.account_design_equivalent))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.account_design_download_selected))
            .assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.account_design_remove_selected))
            .assertDoesNotExist()
    }

    @Test
    fun equivalentNamedSelectionRequiresAccountConfirmationAndNeverOffersDeviceErase() {
        val row = rows.first()
        val removing = mutableStateOf<List<AccountCopyRow>>(emptyList())
        val committed = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AccountDesignList(
                        archive,
                        listOf(row),
                        AccountCopyActions(
                            selected = setOf(row.key),
                            local = emptySet(),
                            exact = setOf(row.key),
                            enabled = true,
                            select = {},
                            download = { error("Equivalent must not duplicate") },
                            remove = { removing.value = it },
                            canRemoveDevice = true,
                            canRemoveAccount = true
                        ),
                        dismiss = {}
                    )
                    if (removing.value.isNotEmpty()) {
                        AccountRemovalDialog(
                            selection = removing.value,
                            local = emptySet(),
                            enabled = true,
                            canRemoveDevice = true,
                            canRemoveAccount = true,
                            dismiss = { removing.value = emptyList() },
                            removeDevice = { error("Equivalent has no local linkage") },
                            removeAccount = { committed.addAll(it.map(AccountCopyRow::key)) }
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(context.getString(R.string.account_design_equivalent))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.account_design_download_selected)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.account_design_remove_selected)).performClick()
        compose.onNodeWithText(context.getString(R.string.account_design_remove_account_confirm)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.account_design_remove_device)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), committed) }
        compose.onNodeWithText(context.getString(R.string.account_design_remove_account)).performClick()
        compose.runOnIdle { assertEquals(listOf(row.key), committed) }
    }
}
