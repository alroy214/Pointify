package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.MintReceiptReconcileDiagnostic
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in debug instrumentation; uses only the already verified persisted native SDK session. */
@RunWith(AndroidJUnit4::class)
class PreviewMintReceiptReconcileDiagnosticTest {
    @Test
    fun reconcileOnlyVerifiedAlreadyPublicMint() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        check(instrumentation.context.packageName == "com.alroy.pointify.preview.test")
        val preview = checkNotNull(loadPreviewCommunityConfig(target))
        check(preview.regularDurableWakeEnabled)
        check(preview.regularPublicationOrigin == "https://pointify-expert-preview-backup.onrender.com")
        runBlocking {
            withTimeout(45_000L) {
                MintReceiptReconcileDiagnostic.reconcileExistingMint(target, preview.firebase)
            }
        }
    }
}
