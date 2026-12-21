package com.alroy.pointify

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.alroy.pointify.core.StudioStore
import kotlinx.coroutines.flow.first
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.MintFrameOwnerDiagnostic
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** One same-application diagnostic read, without mounting any production Activity. */
@RunWith(AndroidJUnit4::class)
class PreviewMintFrameOwnerDiagnosticTest {
    @Test
    fun observeOneExactOwnerRecipeWithoutAnyWrite() {
        observe(signIn = false)
    }

    @Test
    fun observeMintAfterOneFreshSdkSignIn() {
        observe(signIn = true)
    }

    @Test
    fun verifySequentialOwnerPublicationsInOneProcess() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        val readiness = target.filesDir.resolve("pointify-live-owner-ready")
        readiness.writeText("STARTED\n")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        check(preview.regularDurableWakeEnabled)
        check(preview.regularPublicationOrigin == "https://pointify-expert-preview-backup.onrender.com")
        val cmd = target.filesDir.resolve("pointify-live-owner-command")
        val proof = target.filesDir.resolve("pointify-live-owner-proof")
        runBlocking {
            withTimeout(12 * 60_000L) {
                readiness.writeText("AUTH\n")
                try {
                    withTimeout(30_000L) {
                        MintFrameOwnerDiagnostic.signInOnceFromAppPrivateInput(target, preview.firebase)
                    }
                } catch (_: Exception) {
                    readiness.writeText("AUTH_UNAVAILABLE\n")
                    error("Protected native sign-in unavailable; no publication attempted.")
                }
                readiness.writeText("READY\n")
                var next = 0
                val recipes = listOf("MINT", "AMBER", "IVORY")
                repeat(22) {
                    val command = withContext(Dispatchers.IO) {
                        FileInputStream(cmd).use { stream ->
                            val bytes = stream.readNBytes(32)
                            check(bytes.size in 2..31)
                            bytes.decodeToString(throwOnInvalidSequence = true).trim()
                        }
                    }
                    if (command == "FINISH") {
                        check(next == recipes.size)
                        return@withTimeout
                    }
                    val code = command.substringBefore('_')
                    val field = command.substringAfter('_', "")
                    check(next < recipes.size && code == recipes[next])
                    instrumentation.waitForIdleSync()
                    val outcome = try {
                        if (field.isNotEmpty()) {
                            val recipe = recipesForEditor.getValue(code)
                            if (field == "LOCAL") {
                                val profile = StudioStore(target).states.first().saved.single { it.name == recipe.name }
                                val d = profile.design
                                check(profile.createdLocally && d.imageId == null && !d.microPointer &&
                                    d.defaultScale == 1f && d.shape.name == recipe.shape && d.fill == recipe.fill &&
                                    d.outline == recipe.outline && d.sizeDp == recipe.size && d.strokeDp == recipe.stroke &&
                                    d.opacity == 1f && d.hotspotX == recipe.xPercent / 100f &&
                                    d.hotspotY == recipe.yPercent / 100f)
                            } else {
                                val (label, value) = when (field) {
                                    "SIZE" -> "Size" to recipe.size
                                    "STROKE" -> "Outline width" to recipe.stroke
                                    "X" -> "Horizontal" to recipe.xPercent
                                    "Y" -> "Vertical" to recipe.yPercent
                                    else -> error("Unapproved exact control.")
                                }
                                val result = setExactNativeProgress(label, value)
                                if (result != null) {
                                    withContext(Dispatchers.IO) { proof.writeText("editor-error|$result\n") }
                                    return@repeat
                                }
                            }
                            withContext(Dispatchers.IO) {
                                proof.writeText("exact-editor-ok\n")
                            }
                            return@repeat
                        }
                        MintFrameOwnerDiagnostic.readFromPersistedPreviewSession(
                            target,
                            preview.firebase,
                            command,
                            true
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "unproven|TRANSPORT"
                    }
                    if (outcome.startsWith("found|") && outcome.split('|')[2] == "published") next++
                    withContext(Dispatchers.IO) {
                        proof.outputStream().use { stream ->
                            stream.write((outcome + "\n").encodeToByteArray())
                        }
                    }
                }
                error("Protected sequence did not finish after its fixed bound.")
            }
        }
    }

    private data class EditorRecipe(
        val name: String, val shape: String, val fill: Int, val outline: Int,
        val size: Float, val stroke: Float, val xPercent: Float, val yPercent: Float,
    )

    private val recipesForEditor = mapOf(
        "MINT" to EditorRecipe("Mint Frame", "ClassicArrow", 0xff222b30.toInt(), 0xff86c8ab.toInt(), 34f, 2.4f, 18f, 10f),
        "AMBER" to EditorRecipe("Amber Cut", "Diamond", 0xffdfa84c.toInt(), 0xff593616.toInt(), 36f, 2.6f, 50f, 50f),
        "IVORY" to EditorRecipe("Ivory Tide", "Arrow", 0xfffff3d8.toInt(), 0xff223968.toInt(), 34f, 2.2f, 16f, 12f),
    )

    private fun setExactNativeProgress(label: String, value: Float): String? {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS
        fun exactSlider(): AccessibilityNodeInfo? {
            val candidates = mutableListOf<AccessibilityNodeInfo>()
            var visited = 0
            fun visit(node: AccessibilityNodeInfo) {
                check(++visited <= 1500)
                if (node.packageName == "com.alroy.pointify.preview" && node.isVisibleToUser &&
                    node.isEnabled && node.className == "android.widget.SeekBar" &&
                    node.contentDescription?.toString() == label && node.actionList.any { it.id == action.id }
                ) candidates += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            automation.rootInActiveWindow?.let(::visit)
            return candidates.singleOrNull()
        }
        val control = exactSlider() ?: return "action_node"
        val range = control.rangeInfo ?: return "range_unavailable"
        if (value !in range.min..range.max) return "range_unavailable"
        if (range.current != value && !control.performAction(action.id, Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value)
            })
        ) return "action_rejected"
        // No second SetProgress action: wait only for recomposition/accessibility readback.
        repeat(6) {
            instrumentation.waitForIdleSync()
            if (exactSlider()?.rangeInfo?.current == value) return null
            android.os.SystemClock.sleep(150)
        }
        return "raw_value_mismatch"
    }

    private fun observe(signIn: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        // Do not mount a product Activity: ordinary app routing may start unrelated jobs.
        // Normal named Preview bootstrap and exact owner read; no Activity/account lifecycle hooks.
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        val outcome = runBlocking {
            withTimeout(45_000) {
                try {
                    if (signIn) {
                        MintFrameOwnerDiagnostic.signInOnceFromAppPrivateInput(
                            target,
                            preview.firebase
                        )
                    }
                    MintFrameOwnerDiagnostic.readFromPersistedPreviewSession(
                        target,
                        preview.firebase,
                    )
                } catch (_: Exception) {
                    error("Native owner evidence unavailable; no change attempted.")
                }
            }
        }
        val report = Bundle().apply {
            putString("pointifyMintObservation", outcome)
        }
        instrumentation.sendStatus(2, report)
    }
}
