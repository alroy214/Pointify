package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import org.junit.Rule
import org.junit.Test

class EditorTransferMenuTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun exportAndShareRowsExposeOnlyTheirLocalizedTitles() {
        val profile = SavedPointer("sample", "Sample", PointerDesign())
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                Column {
                    EditorExportMenu(profile, actions, exportImage = {})
                    EditorShareMenu(profile, actions, shareImage = {})
                }
            }
        }

        compose.onNodeWithTag("editor-export-menu").performClick()
        compose.onNodeWithTag("editor-export-image")
            .assertTextEquals(context.getString(R.string.editor_download_image))
        compose.onNodeWithTag("editor-export")
            .assertTextEquals(context.getString(R.string.editor_export_design))
        compose.onNodeWithTag("editor-export").performClick()

        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("editor-share-image")
            .assertTextEquals(context.getString(R.string.editor_share_image))
        compose.onNodeWithTag("editor-share")
            .assertTextEquals(context.getString(R.string.editor_share_design))
    }

    @Test
    fun unavailableCommunityShareRemainsVisibleWithReason() {
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                EditorShareMenu(
                    profile = null,
                    actions = actions,
                    shareImage = {},
                    communityBlocker = R.string.editor_community_raster_unavailable
                )
            }
        }

        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("publish-saved-design")
            .assertIsNotEnabled()
            .assertTextEquals(
                context.getString(R.string.editor_share_to_community),
                context.getString(R.string.editor_community_raster_unavailable)
            )
    }
}
