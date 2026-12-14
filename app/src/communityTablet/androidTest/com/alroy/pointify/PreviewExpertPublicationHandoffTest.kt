package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertCommunityHandoff
import com.alroy.pointify.designer.LocalOpenCommunityForExpert
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe
import com.alroy.pointify.designer.SpriteRecipeV2
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PreviewExpertPublicationHandoffTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun designerLinkDoesNotSubmitRecipeAndReviewRequiresExplicitCommunityAction() {
        val fixture = candidate(animated = false)
        val submissions = AtomicInteger()
        var destination by mutableStateOf(false)
        var ready by mutableStateOf(false)
        var selected by mutableStateOf<CommunityExpertRecipe?>(null)
        compose.setContent {
            MaterialTheme {
                if (destination) {
                    ExpertCommunityStart(requireNotNull(selected), ready, onCancel = {}) {
                        assertEquals(fixture, it)
                        submissions.incrementAndGet()
                    }
                } else {
                    CompositionLocalProvider(
                        LocalStageCommunityExpertRecipe provides { selected = it },
                        LocalOpenCommunityForExpert provides { destination = true }
                    ) {
                        ExpertCommunityHandoff(fixture, dismiss = {})
                    }
                }
            }
        }
        compose.onNodeWithTag("expert-community-png").performClick()
        compose.onNodeWithTag("expert-community-png").assertDoesNotExist()
        compose.onNodeWithTag("community-start-expert-review").assertIsNotEnabled()
        assertEquals(0, submissions.get())
        compose.runOnIdle { ready = true }
        assertEquals(0, submissions.get())
        compose.onNodeWithTag("community-start-expert-review").performClick()
        compose.runOnIdle { assertEquals(1, submissions.get()) }
    }

    @Suppress("MagicNumber")
    private fun candidate(animated: Boolean): CommunityExpertRecipe {
        val prompt = LongArray(24).also {
            it[0] = 3L
            it[12] = 2L
        }
        return CommunityExpertRecipe(SpriteRecipeV2.capture(seed = 7L, prompt = prompt), animated)
    }
}
