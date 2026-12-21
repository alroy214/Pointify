package com.alroy.pointify

import android.os.Bundle
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.saveProfile
import java.util.Locale
import java.util.UUID
import com.alroy.pointify.core.LocalImages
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
    fun signInAndCreateThreeApprovedNativeCursorDesigns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        runBlocking {
            withTimeout(35_000) {
                try {
                    MintFrameOwnerDiagnostic.signInOnceFromAppPrivateInput(target, preview.firebase)
                    MintFrameOwnerDiagnostic.assertExactPreviewAuthor(target, preview.firebase)
                    val recipes = listOf(
                        "Mint Frame" to PointerDesign(
                            shape = Shape.ClassicArrow, fill = 0xff222b30.toInt(), outline = 0xff86c8ab.toInt(),
                            sizeDp = 34f, strokeDp = 2.4f, opacity = 1f, hotspotX = 0.18f, hotspotY = 0.10f,
                        ),
                        "Amber Cut" to PointerDesign(
                            shape = Shape.Diamond, fill = 0xffdfa84c.toInt(), outline = 0xff593616.toInt(),
                            sizeDp = 36f, strokeDp = 2.6f, opacity = 1f, hotspotX = 0.50f, hotspotY = 0.50f,
                        ),
                        "Ivory Tide" to PointerDesign(
                            shape = Shape.Arrow, fill = 0xfffff3d8.toInt(), outline = 0xff223968.toInt(),
                            sizeDp = 34f, strokeDp = 2.2f, opacity = 1f, hotspotX = 0.16f, hotspotY = 0.12f,
                        ),
                    )
                    val names = recipes.map { it.first.lowercase(Locale.ROOT) }.toSet()
                    val ids = recipes.map { UUID.randomUUID().toString() }
                    // The normal Studio Save reducer owns state validation and createdLocally.
                    // Check and append in the same native edit; never replace an existing entry.
                    StudioStore(target).change { before ->
                        check(before.saved.none { it.name.trim().lowercase(Locale.ROOT) in names || it.id in ids })
                        recipes.zip(ids).fold(before) { state, (recipe, id) ->
                            state.saveProfile(id, recipe.first, recipe.second, localAuthoring = true)
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error("Native Preview creation unavailable; no publication attempted.")
                }
            }
        }
    }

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
                        val names = listOf("Mint Frame", "Amber Cut", "Ivory Tide")
                        val store = StudioStore(target)
                        val saved = store.states.first().saved
                        if (field == "INVENTORY") {
                            val results = names.map { title ->
                                val matches = saved.filter { it.name == title }
                                when {
                                    matches.isEmpty() -> "missing"
                                    matches.size != 1 -> "ambiguous"
                                    !matches[0].createdLocally || matches[0].design.imageId != null -> "not_local"
                                    else -> "eligible"
                                }
                            }
                            "inventory|" + results.joinToString(",")
                        } else {
                            check(field == "BEFORE" || field == "AFTER")
                            val local = saved.single { it.name == names[next] }
                            check(local.createdLocally && local.design.imageId == null)
                            val bridge = NativeCommunityStudioBridge(store, LocalImages(target), null) {}
                            val revision = "studio:" + bridge.sourceRevision(local)
                            val result = MintFrameOwnerDiagnostic.exactSavedPublicationReceipt(
                                target, preview.firebase, local.id, revision,
                            )
                            if (field == "AFTER" && result == "published") next++
                            "receipt|" + result
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "unproven|TRANSPORT"
                    }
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
