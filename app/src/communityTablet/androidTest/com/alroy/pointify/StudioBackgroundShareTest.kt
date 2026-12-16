package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.saveProfile
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class StudioBackgroundShareTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun shareMenuLeavesLocalDesignAndEditorAvailableDuringUnknownRemoteWrite() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val id = UUID.randomUUID().toString()
        val draft = PointerDesign()
        val profile = CompletableDeferred<SavedPointer>()
        val tasks = StudioBackgroundShares()
        val response = CompletableDeferred<Unit>()
        val actions = DesignActions(emptySet(), true, {}, {}, {})
        try {
            compose.setContent {
                MaterialTheme {
                    val scope = rememberCoroutineScope()
                    Column {
                        EditorShareMenu(null, actions, shareImage = {}, shareToCommunity = {
                            scope.launch {
                                val local = store.changeAndRead {
                                    it.saveProfile(id, "Test design", draft, localAuthoring = true)
                                }.saved.single { it.id == id }
                                tasks.start(scope, "fixture", local) { beforeWrite ->
                                    beforeWrite()
                                    response.await()
                                }
                                profile.complete(local)
                            }
                        })
                        TextButton(onClick = {}) { Text("Editor still available") }
                    }
                }
            }
            compose.onNodeWithTag("editor-share-menu").performClick()
            compose.onNodeWithTag("publish-saved-design").performClick()
            compose.waitUntil(5_000) { profile.isCompleted }
            val saved = runBlocking { profile.await() }
            assertEquals(StudioSharePhase.Publishing, tasks.phase("fixture", saved))
            compose.onNodeWithText("Editor still available").assertIsDisplayed().performClick()
            assertEquals(saved, runBlocking { store.states.first().saved.single { it.id == id } })
            compose.runOnIdle {
                response.completeExceptionally(IllegalStateException("Unknown result"))
            }
            compose.waitUntil(5_000) { tasks.phase("fixture", saved) == StudioSharePhase.Verify }
            assertNull(tasks.retry("fixture", saved))
            assertEquals(saved, runBlocking { store.states.first().saved.single { it.id == id } })
        } finally {
            response.cancel()
            runBlocking {
                store.change { state ->
                    state.copy(
                        saved = state.saved.filterNot {
                            it.id ==
                                id
                        }
                    )
                }
            }
        }
    }
}
