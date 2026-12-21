package com.alroy.pointify

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.MintFrameOwnerDiagnostic
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** The guarded driver must have used the normal Preview Community/account UI before this test. */
@RunWith(AndroidJUnit4::class)
class PreviewMintFrameOwnerDiagnosticTest {
    @Test
    fun observeOneExactOwnerRecipeWithoutAnyWrite() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        // Do not mount a product Activity: ordinary app routing may start unrelated jobs.
        // Normal bootstrap can only reuse the session previously established via the approved UI.
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        val outcome = runBlocking {
            withTimeout(45_000) {
                try {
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
