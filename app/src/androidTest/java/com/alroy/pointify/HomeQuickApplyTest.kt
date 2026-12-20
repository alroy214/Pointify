package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.Presets
import com.alroy.pointify.core.SavedPointer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeQuickApplyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun menuAppliesOnlyTheExactInactiveTileWithoutChoosingItForEditing() {
        val profiles = Presets.all.take(2)
        val active = mutableStateOf(profiles[0].id)
        val available = mutableStateOf(false)
        val applied = mutableListOf<SavedPointer>()
        compose.setContent {
            MaterialTheme {
                PointerGrid(
                    entries = profiles,
                    columns = 2,
                    images = LocalImages(LocalContext.current),
                    favorites = emptySet(),
                    choose = { error("Quick Apply must not open the editor") },
                    favorite = {},
                    actions = DesignActions(
                        ids = profiles.map { it.id }.toSet(),
                        enabled = true,
                        export = {},
                        share = {},
                        remove = {},
                        quickApply = { applied.add(it) },
                        canQuickApply = available.value,
                        appliedProfileId = active.value
                    )
                )
            }
        }
        val apply = compose.onNodeWithTag("home-quick-apply")
        compose.onNodeWithTag("pointer-menu-${profiles[1].id}").performClick()
        apply.assertIsNotEnabled()
        compose.runOnIdle { available.value = true }
        apply.performClick()
        apply.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(profiles[1]), applied)
            active.value = profiles[1].id
        }
        compose.onNodeWithTag("pointer-menu-${profiles[1].id}").performClick()
        apply.assertDoesNotExist()
    }
}
