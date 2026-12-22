package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class SavedExpertToolbarReviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun freshExactSavedImageCanReviewWithoutClaimingServerAbsence() {
        val saved = mutableStateOf<SavedPointer?>(null)
        val fixture = SavedPointer("generated", "Synthetic leaf", PointerDesign(imageId = "leaf"))
        var reviewed = 0
        val share: () -> Unit = { reviewed++ }
        compose.setContent {
            MaterialTheme {
                val review = savedExpertShareReview(saved.value, share, false, null)
                if (review != null) {
                    CommunityPublicationIcon(
                        R.string.studio_community_status,
                        R.string.library_community_publish,
                        review
                    )
                }
            }
        }
        compose.onNodeWithTag("studio-community-status").assertDoesNotExist()
        compose.runOnIdle { saved.value = fixture }
        compose.onNodeWithTag("studio-community-status").assertIsDisplayed().performClick()
        compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
            .assertDoesNotExist()
        compose.onNodeWithTag("studio-community-hint-action").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, reviewed) }
        assertNull(savedExpertShareReview(fixture, null, false, null))
        assertNull(savedExpertShareReview(fixture, share, true, null))
    }
}
