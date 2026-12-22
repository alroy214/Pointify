package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.MintReceiptReconcileDiagnostic
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

private const val MINT_RECONCILE_TIMEOUT_MILLIS = 45_000L
private const val MINT_RECONCILE_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"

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
        check(preview.regularPublicationOrigin == MINT_RECONCILE_ORIGIN)
        runBlocking {
            withTimeout(MINT_RECONCILE_TIMEOUT_MILLIS) {
                MintReceiptReconcileDiagnostic.reconcileExistingMint(target, preview.firebase)
            }
        }
    }
}
