package com.alroy.pointify

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.MintFrameOwnerDiagnostic
import kotlinx.coroutines.runBlocking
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
