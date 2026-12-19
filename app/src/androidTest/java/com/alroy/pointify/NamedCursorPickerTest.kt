package com.alroy.pointify

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NamedCursorPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onlyConfirmedChoiceChangesTheActiveProfile() {
        val first = NamedCursorProfile(UUID.randomUUID(), "Tablet", byteArrayOf())
        val second = NamedCursorProfile(UUID.randomUUID(), "Phone", byteArrayOf())
        val profiles = listOf(first, second)
        val active = mutableStateOf(first)
        val visible = mutableStateOf(false)
        val choices = mutableListOf<UUID>()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cancel = context.getString(android.R.string.cancel)
        val confirm = context.getString(R.string.backup_named_confirm_choice)
        compose.setContent {
            TextButton(onClick = { visible.value = true }) { Text("Open profile picker") }
            if (visible.value) {
                NamedCursorPicker(
                    profiles,
                    active.value,
                    enabled = true,
                    dismiss = { visible.value = false },
                    create = {}
                ) { id ->
                    choices.add(id)
                    active.value = profiles.single { it.id == id }
                    visible.value = false
                }
            }
        }
        open()
        compose.onNodeWithText(second.name).performClick().assertIsSelected()
        compose.onNodeWithText(cancel).performClick()
        compose.runOnIdle { assertEquals(emptyList<UUID>(), choices) }
        open()
        compose.onNodeWithText(first.name).assertIsSelected()
        compose.onNodeWithText(second.name).performClick()
        compose.onNodeWithText(confirm).performClick()
        compose.runOnIdle { assertEquals(listOf(second.id), choices) }
        open()
        compose.onNodeWithText(second.name).assertIsSelected()
    }

    private fun open() {
        compose.onNodeWithText("Open profile picker").performClick()
    }
}
