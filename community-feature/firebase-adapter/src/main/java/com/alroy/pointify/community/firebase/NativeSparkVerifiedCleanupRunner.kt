package com.alroy.pointify.community.firebase

/** Native scope dispatcher. Progress persists in Firestore, never in WorkManager input. */
internal class NativeSparkVerifiedCleanupRunner(
    private val backup: FirebaseSparkPrivateBackupStage,
    private val canonicalProfile: FirebaseSparkCanonicalProfileStage,
    private val expert: FirebaseSparkExpertPublicationStage,
    private val canonicalVector: FirebaseSparkCanonicalVectorStage,
    private val otherScopes: Map<NativeSparkErasureScope, suspend (SparkPrivateBackupErasure.Fence) -> Boolean>,
    private val progress: Progress,
    private val authLast: NativeSparkAuthLast,
) {
    init {
        require(otherScopes.keys == NativeSparkErasureScope.entries.toSet() -
            setOf(NativeSparkErasureScope.CloudBackup, NativeSparkErasureScope.ProfileAndHandle,
                NativeSparkErasureScope.ExpertCurrentAndLegacy, NativeSparkErasureScope.VectorAndDescendants))
    }

    internal data class Checkpoint(
        val receipt: String,
        val fence: SparkPrivateBackupErasure.Fence,
        val next: NativeSparkErasureScope?,
        val ordinal: Int,
    )

    internal interface Progress {
        /** Fetch authoritative current checkpoint (including fence/generation) online. */
        suspend fun read(receipt: String): Checkpoint?
        /** Compare and advance the exact current checkpoint after the scope ran. */
        suspend fun advance(expected: Checkpoint): Boolean
    }

    suspend fun step(receipt: String): NativeSparkWorkOutcome {
        repeat(4) {
            val current = progress.read(receipt)?.takeIf { it.receipt == receipt }
                ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
            val scope = current.next ?: return authLast.run(receipt)
            val observedAbsent = when (scope) {
                NativeSparkErasureScope.CloudBackup ->
                    backup.run(current.fence) == SparkPrivateBackupErasure.Phase.PrivateBackupAbsent
                NativeSparkErasureScope.ProfileAndHandle -> canonicalProfile.run(current.fence)
                NativeSparkErasureScope.ExpertCurrentAndLegacy -> expert.run(current.fence)
                NativeSparkErasureScope.VectorAndDescendants -> canonicalVector.run(current.fence)
                else -> otherScopes.getValue(scope)(current.fence)
            }
            // A lost CAS never skips scope: the next WorkManager run rereads Firestore.
            if (!observedAbsent || !progress.advance(current)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        // Auth-last performs a separate, full readback even when stages were acknowledged.
        return NativeSparkWorkOutcome.MoreWorkOrUnresolved
    }
}
