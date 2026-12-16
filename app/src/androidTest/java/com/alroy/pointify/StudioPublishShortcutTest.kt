package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class StudioPublishShortcutTest {
    @get:Rule
    val compose = createComposeRule()

    private val local = SavedPointer("mine", "Own design", PointerDesign(), createdLocally = true)
    private val imported = SavedPointer("foreign", "Imported design", PointerDesign())

    @Test
    fun myDesignsOnlyStagesTheExactEligibleItemAndLeavesShareIntact() {
        val filter = mutableStateOf(LibraryFilter.MyDesigns)
        val chosen = mutableStateOf<SavedPointer?>(null)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioLibraryScreen(
                        state = StudioState(
                            saved = listOf(local, imported),
                            favorites = setOf(local.id)
                        ),
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        filter = filter.value,
                        suggestedFilter = null,
                        onFilter = { filter.value = it },
                        onSuggestedFilter = {},
                        actions = actions(chosen),
                        choose = {},
                        favorite = {},
                        importImage = {},
                        importDesign = {},
                        canEditNew = true,
                        editNew = {}
                    )
                    Text(chosen.value?.id.orEmpty())
                }
            }
        }
        val publish = compose.onNodeWithTag("publish-library-design")
        openMenu(imported)
        publish.assertDoesNotExist()
        compose.runOnIdle { assertNull(chosen.value) }
        compose.onNodeWithText(label(R.string.ui_share)).assertIsDisplayed().performClick()
        openMenu(local)
        publish.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(local, chosen.value) }
        compose.runOnIdle { filter.value = LibraryFilter.Favorites }
        openMenu(local)
        publish.assertDoesNotExist()
    }

    @Test
    fun customizeStagesOnlySavedUnchangedDesign() {
        val chosen = mutableStateOf<SavedPointer?>(null)
        val unsaved = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioCustomizeScreen(
                        draft = if (unsaved.value) {
                            local.design.copy(
                                sizeDp = 40f
                            )
                        } else {
                            local.design
                        },
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        anchor = { Modifier },
                        profile = local,
                        hasSavedDesign = true,
                        actions = actions(chosen),
                        canApply = false,
                        previewSeconds = 0,
                        reset = {},
                        edit = {},
                        save = {},
                        saveNew = {},
                        apply = {},
                        preview = {},
                        cancelPreview = {},
                        importImage = {},
                        importDesign = {},
                        shareImage = {},
                        exportImage = {},
                        displayScaling = {}
                    )
                }
            }
        }
        val publish = compose.onNodeWithTag("publish-saved-design")
        compose.onNodeWithTag("editor-share-menu").performScrollTo().performClick()
        publish.assertDoesNotExist()
        compose.onNodeWithTag("editor-share-image").performClick()
        compose.runOnIdle { unsaved.value = false }
        compose.onNodeWithTag("editor-share-menu").performScrollTo().performClick()
        publish.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(local, chosen.value) }
    }

    private fun label(id: Int, vararg args: String): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun openMenu(profile: SavedPointer) {
        compose.onNodeWithContentDescription(label(R.string.a11y_design_actions, profile.name))
            .performScrollTo().performClick()
    }

    private fun actions(chosen: MutableState<SavedPointer?>) = DesignActions(
        setOf(local.id, imported.id),
        true,
        {},
        {},
        {},
        publish = { chosen.value = it }
    )
}
