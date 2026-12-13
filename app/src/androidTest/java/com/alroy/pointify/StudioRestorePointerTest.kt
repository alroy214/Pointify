package com.alroy.pointify

import android.view.PointerIcon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioRestorePointerTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun installedSettingsPresentsOriginalPointerBeforeStartupPreference() {
        val context = compose.activity
        val available = compose.runOnIdle {
            ViewModelProvider(context)[StudioViewModel::class.java].engine.available
        }
        compose.openActualSettings()
        val action = compose.onNodeWithTag(RESTORE_ACTION).assertIsDisplayed()
        val startup = compose.onNodeWithText(context.getString(R.string.ui_remouse_on_boot))
        val y = action.fetchSemanticsNode().positionInRoot.y
        assertTrue(y < startup.fetchSemanticsNode().positionInRoot.y)
        if (available) {
            action.assertIsEnabled()
        } else {
            action.assertIsNotEnabled()
            compose.onNodeWithText(context.getString(R.string.restore_original_pointer_unavailable))
                .assertIsDisplayed()
            compose.onNodeWithTag(RESTORE_CONFIRM).assertDoesNotExist()
        }
    }
}

class StudioRestorePointerConfirmationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun supportedActionRequiresConfirmationAndCannotRestoreIfSupportDisappears() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val original = runBlocking { store.states.first() }
        val active = PointerRequest(PointerDesign(), 1f)
        val fixture = original.copy(lastPointerRequest = active, disabledPointerRequest = null)
        val engine = RecordingRestoreEngine()
        try {
            runBlocking { store.change { fixture } }
            compose.setContent {
                MaterialTheme {
                    Studio(fixture, store, LocalImages(context), engine)
                }
            }
            compose.openActualSettings()
            val action = compose.onNodeWithTag(RESTORE_ACTION)
            val confirmation = compose.onNodeWithTag(RESTORE_CONFIRM)
            action.assertIsEnabled().performClick()
            confirmation.assertIsEnabled()
            assertEquals(0, engine.restores)
            compose.runOnIdle { engine.available = false }
            confirmation.assertIsNotEnabled()
            compose.onNodeWithText(context.getString(R.string.ui_cancel)).performClick()
            assertEquals(0, engine.restores)
            assertEquals(active, runBlocking { store.states.first().lastPointerRequest })
            compose.runOnIdle { engine.available = true }
            action.assertIsEnabled().performClick()
            confirmation.assertIsEnabled().performClick()
            val restored = runBlocking {
                withTimeout(5_000) { store.states.first { it.lastPointerRequest == null } }
            }
            assertEquals(1, engine.restores)
            assertEquals(0, engine.applies)
            assertEquals(active, restored.disabledPointerRequest)
            assertEquals(fixture.saved, restored.saved)
        } finally {
            runBlocking { store.change { original } }
        }
    }

    private class RecordingRestoreEngine : PointerEngine {
        override var available by mutableStateOf(true)
        var restores = 0
            private set
        var applies = 0
            private set

        override fun apply(icon: PointerIcon): EngineResult {
            applies++
            return EngineResult.Submitted
        }

        override fun restore(): EngineResult {
            restores++
            return EngineResult.Submitted
        }
    }
}

private const val RESTORE_ACTION = "restore-original-pointer"
private const val RESTORE_CONFIRM = "confirm-restore-original-pointer"

private fun ComposeContentTestRule.openActualSettings() {
    waitUntil(10_000) { onAllNodes(hasTestTag("nav-Settings")).fetchSemanticsNodes().size == 1 }
    onNodeWithTag("nav-Settings").performTouchInput { doubleClick() }
    waitUntil(10_000) { onAllNodes(hasTestTag(RESTORE_ACTION)).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("studio-detail-scroll").assertIsDisplayed()
}
