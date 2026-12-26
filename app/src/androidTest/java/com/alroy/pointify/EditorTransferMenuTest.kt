package com.alroy.pointify

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import java.util.Locale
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
    fun statusOnlyRowsAndVerifiedActionsInEnglish() = verifyCommunityMenu("en")

    @Test
    fun statusOnlyRowsAndVerifiedActionsInHebrew() = verifyCommunityMenu("he")

    private fun verifyCommunityMenu(language: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        val localized = context.createConfigurationContext(config)
        val direction = if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        val status = mutableIntStateOf(R.string.studio_community_checking)
        val actionLabel = mutableStateOf<Int?>(null)
        var calls = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalLayoutDirection provides direction
            ) {
                MaterialTheme {
                    EditorShareMenu(
                        profile = null,
                        actions = actions,
                        shareImage = {},
                        shareToCommunity = actionLabel.value?.let { { calls++ } },
                        communityStatus = status.intValue,
                        communityActionLabel = actionLabel.value
                    )
                }
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        val row = compose.onNodeWithTag("publish-saved-design")
        row.assertIsNotEnabled()
            .assertTextEquals(localized.getString(R.string.studio_community_checking))
        row.performTouchInput { click() }
        assertEquals(0, calls)

        compose.runOnIdle { status.intValue = R.string.library_community_publishing }
        row.assertIsNotEnabled()
            .assertTextEquals(localized.getString(R.string.library_community_publishing))
        compose.runOnIdle { status.intValue = R.string.studio_community_not_verified }
        row.assertIsNotEnabled()
            .assertTextEquals(localized.getString(R.string.editor_community_status_unknown))
        row.performTouchInput { click() }
        assertEquals(0, calls)

        compose.runOnIdle {
            actionLabel.value = R.string.studio_community_check_status
        }
        row.assertIsEnabled().assertTextEquals(
            localized.getString(R.string.studio_community_check_status),
            localized.getString(R.string.studio_community_not_verified)
        )
        compose.runOnIdle {
            status.intValue = R.string.library_community_published
            actionLabel.value = R.string.studio_community_hide_action
        }
        row.assertIsEnabled().assertTextEquals(
            localized.getString(R.string.studio_community_hide_action),
            localized.getString(R.string.library_community_published)
        )
        row.performClick()
        compose.runOnIdle { assertEquals(1, calls) }

        compose.runOnIdle {
            status.intValue = R.string.studio_community_not_on_server
            actionLabel.value = R.string.studio_community_publish_action
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        row.assertIsEnabled().assertTextEquals(
            localized.getString(R.string.studio_community_publish_action),
            localized.getString(R.string.studio_community_not_on_server)
        )
    }
}
