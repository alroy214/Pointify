package com.alroy.pointify.community.firebase

/**
 * Pairs the real owner session with the verified cleanup runner.
 * The application only attaches this after supplying all live authorities;
 * a recovery-only session must never offer new deletion consent.
 */
internal class FirebaseSparkNativeErasureProvider(
    val session: FirebaseSparkOwnerErasureSession,
    private val runner: NativeSparkVerifiedCleanupRunner,
) {
    suspend fun step(receipt: String): NativeSparkWorkOutcome {
        if (!NativeSparkErasureWorker.RECEIPT.matches(receipt)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (session.readCurrentPending()?.receipt != receipt) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        return runner.step(receipt)
    }
}
