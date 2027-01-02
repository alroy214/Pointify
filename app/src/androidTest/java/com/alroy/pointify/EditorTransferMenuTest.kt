package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import org.junit.Assert.assertEquals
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

    @Test
    fun disabledPublicationStatusNeverLooksLikePublish() {
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = mutableStateOf(R.string.studio_community_checking)
        compose.setContent {
            MaterialTheme {
                EditorShareMenu(null, actions, {}, communityStatus = status.value)
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        val row = compose.onNodeWithTag("publish-saved-design")
        listOf(
            R.string.studio_community_checking to R.string.studio_community_checking,
            R.string.library_community_publishing to R.string.library_community_publishing,
            R.string.library_community_share_verify to R.string.library_community_share_verify,
            R.string.library_community_published to R.string.library_community_published
        ).forEach { (source, expected) ->
            compose.runOnIdle { status.value = source }
            row.assertIsNotEnabled().assertTextEquals(context.getString(expected))
        }
    }

    @Test
    fun explicitVerificationShowsUnconfirmedStatusAndRunsOnlyTheStatusAction() {
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var checks = 0
        compose.setContent {
            MaterialTheme {
                EditorShareMenu(
                    profile = null,
                    actions = actions,
                    shareImage = {},
                    shareToCommunity = { checks++ },
                    communityStatus = R.string.library_community_share_verify,
                    communityActionLabel = R.string.studio_community_check_status
                )
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithTag("publish-saved-design")
            .assertIsEnabled()
            .assertTextEquals(
                context.getString(R.string.studio_community_check_status),
                context.getString(R.string.library_community_share_verify)
            ).performClick()
        compose.runOnIdle { assertEquals(1, checks) }
    }

    @Test
    fun eligiblePublishAndExplicitHideRetainTheirActions() {
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val published = mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                EditorShareMenu(
                    null,
                    actions,
                    {},
                    shareToCommunity = { clicks++ },
                    communityStatus = if (published.value) {
                        R.string.library_community_published
                    } else {
                        R.string.studio_community_not_on_server
                    },
                    communityActionLabel = R.string.studio_community_hide_action.takeIf {
                        published.value
                    }
                )
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        val row = compose.onNodeWithTag("publish-saved-design")
        row.assertIsEnabled().assertTextEquals(
            context.getString(R.string.editor_share_to_community),
            context.getString(R.string.studio_community_not_on_server)
        ).performClick()
        compose.runOnIdle {
            assertEquals(1, clicks)
            published.value = true
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        row.assertIsEnabled().assertTextEquals(
            context.getString(R.string.studio_community_hide_action),
            context.getString(R.string.library_community_published)
        ).performClick()
        compose.runOnIdle { assertEquals(2, clicks) }
    }
}
