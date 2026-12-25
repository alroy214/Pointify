package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AccountRemovalChooserTest {
    @get:Rule
    val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val row = AccountCopyRow(
        SavedPointer(UUID.randomUUID().toString(), "Account cursor", StudioState().draft),
        "row"
    )

    @Test
    fun accountOnlyHasExplicitConfirmationAndNoDeviceAction() {
        val removed = mutableListOf<AccountCopyRow>()
        val device = context.getString(R.string.account_design_remove_device)
        val account = context.getString(R.string.account_design_remove_account)
        val confirmation = context.getString(R.string.account_design_remove_account_confirm)
        compose.setContent {
            MaterialTheme {
                AccountRemovalDialog(
                    selection = listOf(row),
                    local = emptySet(),
                    enabled = true,
                    canRemoveDevice = true,
                    canRemoveAccount = true,
                    dismiss = {},
                    removeDevice = { error("No device item") },
                    removeAccount = { removed.addAll(it) }
                )
            }
        }
        compose.onNodeWithText(device).assertDoesNotExist()
        compose.onNodeWithText(confirmation).assertIsDisplayed()
        compose.runOnIdle { assertTrueEmpty(removed) }
        compose.onNodeWithText(account).performClick()
        compose.runOnIdle { assertEquals(listOf(row), removed) }
    }

    @Test
    fun localChoiceImmediatelyBacksUpButAccountChoiceNeedsAnotherConfirmation() {
        val localRemoved = mutableListOf<AccountCopyRow>()
        val accountRemoved = mutableListOf<AccountCopyRow>()
        val generation = mutableStateOf(0)
        val device = context.getString(R.string.account_design_remove_device)
        val account = context.getString(R.string.account_design_remove_account)
        val confirmation = context.getString(R.string.account_design_remove_account_confirm)
        compose.setContent {
            MaterialTheme {
                key(generation.value) {
                    AccountRemovalDialog(
                        selection = listOf(row),
                        local = setOf(row.key),
                        enabled = true,
                        canRemoveDevice = true,
                        canRemoveAccount = true,
                        dismiss = {},
                        removeDevice = { localRemoved.addAll(it) },
                        removeAccount = { accountRemoved.addAll(it) }
                    )
                }
            }
        }
        compose.onNodeWithText(device).performClick()
        compose.runOnIdle {
            assertEquals(listOf(row), localRemoved)
            assertTrueEmpty(accountRemoved)
            generation.value++
        }
        compose.onNodeWithText(account).performClick()
        compose.onNodeWithText(confirmation).assertIsDisplayed()
        compose.runOnIdle { assertTrueEmpty(accountRemoved) }
        compose.onNodeWithText(account).performClick()
        compose.runOnIdle { assertEquals(listOf(row), accountRemoved) }
    }

    private fun assertTrueEmpty(rows: List<AccountCopyRow>) =
        assertEquals(emptyList<AccountCopyRow>(), rows)
}
