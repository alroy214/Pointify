package com.alroy.pointify.designer

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AiDesignerScrollStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun deferredDesignerAvailabilityCannotClampRestoredScroll() {
        val inEditor = mutableStateOf(true)
        val scroll = ScrollState(0)
        val pending = CompletableDeferred<DesignerAvailability>()
        var gate = CompletableDeferred(DesignerAvailability.READY)
        lateinit var buttonLabel: String
        compose.setContent {
            MaterialTheme {
                val context = LocalContext.current
                buttonLabel = context.getString(R.string.designer_action)
                val images = remember(context) { LocalImages(context) }
                if (inEditor.value) {
                    Column(
                        Modifier.height(160.dp).testTag("editor-test-scroll").verticalScroll(scroll)
                    ) {
                        AiDesignerEntry(images, enabled = true, edit = {
                        }, createProvider = { fake(gate) })
                        Spacer(Modifier.height(500.dp))
                    }
                }
            }
        }
        compose.onNodeWithText(buttonLabel).assertIsEnabled()
        compose.onNodeWithTag(
            "editor-test-scroll"
        ).performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, 10_000f)
        }
        val bottom = compose.runOnIdle {
            assertEquals(scroll.maxValue, scroll.value)
            inEditor.value = false
            gate = pending
            scroll.value
        }
        compose.waitForIdle()
        compose.runOnIdle { inEditor.value = true }
        // Hold the asynchronous provider check open until the replacement viewport has measured.
        compose.onNodeWithText(buttonLabel).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(bottom, scroll.maxValue)
            assertEquals(bottom, scroll.value)
        }
        pending.complete(DesignerAvailability.READY)
        compose.waitForIdle()
        compose.onNodeWithText(buttonLabel).assertIsEnabled()
        compose.runOnIdle { assertEquals(bottom, scroll.value) }
    }

    private fun fake(gate: CompletableDeferred<DesignerAvailability>) = object : DesignerProvider {
        override suspend fun availability() = gate.await()
        override suspend fun download(onProgress: (Long) -> Unit) = Unit
        override suspend fun generate(prompt: String): String? = null
        override fun close() = Unit
    }
}
