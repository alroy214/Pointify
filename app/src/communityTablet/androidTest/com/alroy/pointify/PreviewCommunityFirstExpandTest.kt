package com.alroy.pointify

import androidx.compose.foundation.ScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import org.junit.Rule
import org.junit.Test

class PreviewCommunityFirstExpandTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun firstExpandShowsGallerySkeletonBeforeOwnerAndWhileStudioIsBusy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = NativeHostState(StudioStore(context), LocalImages(context), null, null)
        val navigation = StudioNavigationState(
            screenName = mutableStateOf(Screen.Home.name),
            detailAnchor = mutableStateOf(null),
            sectionName = mutableStateOf(null),
            pendingExitState = mutableStateOf(null),
            snapHome = mutableStateOf(false),
            homeScroll = ScrollState(0),
            editorScroll = ScrollState(0),
            libraryScroll = ScrollState(0),
            settingsScroll = ScrollState(0),
            editor = StudioEditorState(StudioState()),
            cancelPreview = { error("Home navigation must not cancel preview") },
            canLeave = { false }
        )
        val title = context.getString(R.string.community_host_title)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalNativeCommunityHost provides host) {
                    if (navigation.page == Screen.Home) {
                        ExpandButton(title) { navigation.expand(Screen.Community) }
                    } else {
                        CommunityTabletPage(
                            navigation::back,
                            null,
                            {},
                            openMyShapes = false,
                            onMyShapesHandled = { error("First expand must not route My Shapes") }
                        )
                    }
                }
            }
        }

        val expand = context.getString(R.string.a11y_expand_section, title)
        compose.onNodeWithContentDescription(expand).performClick()
        compose.onNodeWithTag("community-initial-loading").assertIsDisplayed()
        compose.onNodeWithTag("community-offline-demo").assertDoesNotExist()
    }
}
