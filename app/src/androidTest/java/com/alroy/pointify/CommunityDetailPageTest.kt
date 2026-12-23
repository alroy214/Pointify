package com.alroy.pointify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.alroy.pointify.community.CommunityDetailCreatorLine
import com.alroy.pointify.community.CommunityDetailPage
import com.alroy.pointify.community.CommunityPreviewFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CommunityDetailPageTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun creatorCreditIsNotAnInternalLinkWithoutAnActualCallback() {
        val canOpenCreator = mutableStateOf(false)
        var creatorOpens = 0
        var saves = 0
        var backs = 0
        var backLabel = ""
        compose.setContent {
            MaterialTheme {
                backLabel = stringResource(
                    com.alroy.pointify.community.R.string.community_back
                )
                CommunityDetailPage(
                    title = "Fixture design",
                    onBack = { backs++ },
                    artwork = {
                        CommunityPreviewFrame(Modifier) {
                            Box(Modifier.fillMaxSize().testTag("fixture-artwork"))
                        }
                    },
                    creator = {
                        CommunityDetailCreatorLine(
                            name = "Fixture creator",
                            onOpen = if (canOpenCreator.value) {
                                { creatorOpens++ }
                            } else {
                                null
                            }
                        )
                    },
                    actions = {
                        TextButton(onClick = { saves++ }) { Text("Fixture save") }
                    }
                )
            }
        }
        compose.onNodeWithTag("community-detail-page").assertIsDisplayed()
        val artwork = compose.onNodeWithTag("fixture-artwork").getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("Fixture design").getUnclippedBoundsInRoot()
        assertTrue(artwork.bottom <= title.top)
        val credit = compose.onNodeWithTag("community-detail-creator")
        credit.assertIsDisplayed().assertHasNoClickAction()
        compose.runOnIdle { canOpenCreator.value = true }
        credit.assertHasClickAction().performClick()
        compose.onNodeWithText("Fixture save").performClick()
        compose.onNodeWithText(backLabel).performClick()
        compose.runOnIdle {
            assertEquals(1, creatorOpens)
            assertEquals(1, saves)
            assertEquals(1, backs)
        }
    }
}
