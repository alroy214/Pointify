package com.alroy.pointify

import android.os.Bundle
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioBackupFiles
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
    fun observeExistingNamedBackupTitlesWithoutRestoreOrPublication() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        val output = runBlocking {
            withTimeout(70_000) {
                try {
                    MintFrameOwnerDiagnostic.signInOnceFromAppPrivateInput(target, preview.firebase)
                    val remote = MintFrameOwnerDiagnostic.readExistingNamedBackup(target, preview.firebase)
                    val local = StudioStore(target).states.first().saved
                    val names = listOf("Mint Frame", "Amber Cut", "Ivory Tide")
                    fun flags(entries: List<com.alroy.pointify.core.SavedPointer>) =
                        names.map { name ->
                            val exact = entries.filter { it.name == name }
                            exact.size == 1 && exact[0].createdLocally && exact[0].design.imageId == null
                        }
                    val named = remote.bytes?.let {
                        NamedCursorBank.read(it, PrivateCursorAccount(remote.account.uid, remote.account.createdAtMillis))
                    }.orEmpty()
                    val profiles = named.map { profile ->
                        flags(profile.archive.inputStream().use(StudioBackupFiles::read).metadata.saved)
                    }
                    val present = names.indices.map { i -> profiles.any { it[i] } }
                    val same = profiles.count { flags -> flags.all { it } }
                    fun mask(values: List<Boolean>) = values.joinToString("") { if (it) "1" else "0" }
                    "local=${mask(flags(local))};backup=${mask(present)};same_profile=$same;bank=${if (remote.bytes == null) "missing" else "present"}"
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error("Existing app backup inventory could not be verified; no changes attempted.")
                }
            }
        }
        instrumentation.sendStatus(2, Bundle().apply { putString("pointifyNamedBackupInventory", output) })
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
