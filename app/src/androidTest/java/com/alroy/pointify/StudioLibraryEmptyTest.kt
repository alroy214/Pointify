package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class StudioLibraryEmptyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyFavoritesOpensSuggestedWithoutRetainingPreviousStyle() {
        val selection = mutableStateOf(LibraryFilter.Favorites)
        val style = mutableStateOf<PresetStyle?>(PresetStyle.Dex)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioLibraryScreen(
                        state = StudioState(),
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        filter = selection.value,
                        suggestedFilter = style.value,
                        onFilter = { selection.value = it },
                        onSuggestedFilter = { style.value = it },
                        actions = DesignActions(emptySet(), false, {}, {}, {}),
                        choose = {},
                        favorite = {},
                        importImage = {},
                        importDesign = {},
                        canEditNew = false,
                        editNew = {}
                    )
                }
            }
        }
        val browse = compose.onNodeWithTag("library-browse-suggested")
        browse.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(LibraryFilter.Suggested, selection.value)
            assertNull(style.value)
        }
        browse.assertDoesNotExist()
    }

    @Test
    fun newCursorIsASeparateActionAlongsideBothImports() {
        val canEditNew = mutableStateOf(false)
        var newClicks = 0
        var importClicks = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioLibraryScreen(
                        state = StudioState(),
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        filter = LibraryFilter.MyDesigns,
                        suggestedFilter = null,
                        onFilter = {},
                        onSuggestedFilter = {},
                        actions = DesignActions(emptySet(), true, {}, {}, {}),
                        choose = {},
                        favorite = {},
                        importImage = { importClicks++ },
                        importDesign = { importClicks++ },
                        canEditNew = canEditNew.value,
                        editNew = { newClicks++ }
                    )
                }
            }
        }
        compose.onNodeWithTag("import-image").assertIsDisplayed()
        compose.onNodeWithTag("import-design").assertIsDisplayed()
        val editNew = compose.onNodeWithTag("library-edit-new")
        editNew.assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { canEditNew.value = true }
        editNew.performClick()
        compose.runOnIdle {
            assertEquals(1, newClicks)
            assertEquals(0, importClicks)
        }
    }
}
