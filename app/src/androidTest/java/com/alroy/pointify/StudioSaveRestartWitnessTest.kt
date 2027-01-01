package com.alroy.pointify

import android.os.Process
import android.util.AtomicFile
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable unsigned Preview emulator only. Host must force-stop between phases. */
@RunWith(AndroidJUnit4::class)
class StudioSaveRestartWitnessTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val nonce: String
        get() = checkNotNull(InstrumentationRegistry.getArguments().getString("witness_nonce"))
            .also { check(it.matches(Regex("[1-9][0-9]{0,18}"))) }
    private val fixtureName get() = "QA local $nonce"
    private val receipt get() = AtomicFile(
        File(context.noBackupFilesDir, "save-restart-$nonce.json")
    )
    private val store get() = StudioStore(context)

    private fun checkpoint(phase: String) {
        Log.i("PointifySaveWitness", "nonce=$nonce stage=$phase")
    }

    private fun state(): StudioState = runBlocking { withTimeout(10_000) { store.states.first() } }

    private fun guard(phase: String) {
        check(InstrumentationRegistry.getArguments().getString("witness_phase") == phase)
        check(context.packageName == "com.alroy.pointify.preview")
        check("pointify-community-preview.json" !in checkNotNull(context.assets.list("")))
        check(state().accountDesignCopies.isEmpty())
    }

    private fun select(stage: String) {
        val tag = "nav-$stage"
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().size == 1
        }
        compose.waitForIdle()
    }

    private fun slider() = compose.onNode(
        hasContentDescription("Size") and hasAnyAncestor(hasTestTag("studio-detail-scroll"))
    ).performScrollTo()

    private fun size(): Float = slider().fetchSemanticsNode()
        .config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun newFixture(): SavedPointer {
        checkpoint("phase1-editor")
        select("Editor")
        compose.onNodeWithContentDescription("Expand Customize").performScrollTo().performClick()
        compose.onNodeWithTag("studio-detail-scroll").assertExists()
        slider().performSemanticsAction(SemanticsActions.SetProgress) { it(48f) }
        compose.waitForIdle()
        assertEquals(48f, size(), 0.01f)
        checkpoint("phase1-save")
        compose.onNodeWithTag("save-new-design").performScrollTo().performClick()
        compose.onNodeWithTag("design-name").performTextInput(fixtureName)
        compose.onAllNodesWithText(context.getString(R.string.ui_save))
            .filterToOne(hasAnyAncestor(isDialog())).assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("design-name").fetchSemanticsNodes().isEmpty()
        }
        checkpoint("phase1-commit")
        val saved = state().saved.single()
        assertEquals(fixtureName, saved.name)
        assertEquals(saved.id, UUID.fromString(saved.id).toString())
        assertTrue(saved.createdLocally)
        assertEquals(48f, saved.design.baseSizeDp, 0.01f)
        return saved
    }

    private fun openExact(saved: SavedPointer, phase: String) {
        checkpoint("$phase-library-tab")
        select("Library")
        val myDesigns = hasText(context.getString(R.string.ui_my_designs)) and
            hasAnyAncestor(hasTestTag("stage-Library"))
        compose.onNode(myDesigns).performScrollTo().assertIsDisplayed().performClick()
        val tab = hasTestTag("library-filter-MyDesigns") and isSelected()
        compose.waitUntil(10_000) {
            compose.onAllNodes(tab).fetchSemanticsNodes().size == 1
        }
        checkpoint("$phase-card")
        val description = context.getString(R.string.a11y_choose_design, saved.name)
        val choice = hasContentDescription(description) and
            hasAnyAncestor(hasTestTag("studio-detail-scroll"))
        compose.waitUntil(10_000) {
            compose.onAllNodes(choice).fetchSemanticsNodes().size == 1
        }
        val actions = hasTestTag("pointer-menu-${saved.id}") and
            hasContentDescription(context.getString(R.string.a11y_design_actions, saved.name))
        compose.onNode(actions).performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNode(
            choice
        ).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("save-design").fetchSemanticsNodes().size == 1
        }
        checkpoint("$phase-recipe")
        assertEquals(saved.design.baseSizeDp, size(), 0.01f)
        assertEquals(saved, state().saved.single())
    }

    private fun recipeHash(saved: SavedPointer): String = MessageDigest.getInstance("SHA-256")
        .digest(store.encodeDraftSnapshot(saved.design).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun writeReceipt(saved: SavedPointer) {
        val body = JSONObject().put("nonce", nonce)
            .put("id", saved.id)
            .put("recipe", recipeHash(saved))
            .put("pid", Process.myPid())
        val target = receipt
        val output = target.startWrite()
        var committed = false
        try {
            output.write(body.toString().toByteArray(Charsets.UTF_8))
            committed = true
        } finally {
            if (committed) target.finishWrite(output) else target.failWrite(output)
        }
    }

    @Test
    fun saveOnceAndReopenBeforeForceStop() {
        guard("save")
        assertTrue(state().saved.isEmpty())
        val receiptPath = receipt.baseFile
        assertFalse(
            listOf(
                receiptPath,
                File(receiptPath.path + ".bak"),
                File(receiptPath.path + ".new")
            ).any {
                it.exists()
            }
        )
        val saved = newFixture()
        checkpoint("phase1-back")
        compose.onNodeWithTag("studio-back").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("studio-main-scroll").fetchSemanticsNodes().size == 1
        }
        openExact(saved, "phase1")
        writeReceipt(saved)
        assertEquals(
            saved.id,
            JSONObject(receipt.readFully().toString(Charsets.UTF_8)).getString("id")
        )
        checkpoint("phase1-pass")
    }

    @Test
    fun reopenSameRecipeInFreshProcess() {
        guard("restart")
        checkpoint("phase2-receipt")
        val proof = JSONObject(receipt.readFully().toString(Charsets.UTF_8))
        assertEquals(nonce, proof.getString("nonce"))
        assertTrue(proof.getInt("pid") != Process.myPid())
        checkpoint("phase2-commit")
        val saved = state().saved.single()
        assertEquals(fixtureName, saved.name)
        assertEquals(proof.getString("id"), saved.id)
        assertEquals(proof.getString("recipe"), recipeHash(saved))
        assertTrue(saved.createdLocally)
        openExact(saved, "phase2")
        checkpoint("phase2-cleanup")
        runBlocking {
            store.change { current ->
                check(current.saved.single() == saved)
                current.copy(
                    saved = emptyList(),
                    favorites = current.favorites - saved.id,
                    activeProfileId = current.activeProfileId.takeUnless { it == saved.id }
                )
            }
        }
        receipt.delete()
        checkpoint("phase2-pass")
    }
}
