package com.alroy.pointify.designer

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

class GuidedBasicFieldsStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun formValuesSurviveTheSceneSwapWhileCreatingAReplacementCandidate() {
        val ready = mutableStateOf(true)
        var request = ""
        compose.setContent {
            MaterialTheme {
                val holder = rememberSaveableStateHolder()
                if (ready.value) {
                    holder.SaveableStateProvider("designer-fields") {
                        GuidedBasicFields(onRequest = {
                            request = it
                        }, clear = {}, unsupported = false)
                    }
                }
            }
        }
        compose.onNodeWithTag("designer-guided-shape-select")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Ring").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("designer-guided-fill")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Blue").performSemanticsAction(SemanticsActions.OnClick)
        lateinit var before: String
        compose.runOnIdle {
            before = request
            ready.value = false
        }
        val session = DesignerSession(BasicDesignerSelector(null))
        runBlocking { session.generate(before) }
        compose.runOnIdle { ready.value = true }
        compose.runOnIdle {
            assertEquals(before, request)
            assertNotNull(session.state.value.candidate)
        }
    }
}
