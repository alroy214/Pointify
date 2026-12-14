package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import kotlinx.coroutines.tasks.await

/** Result of an exact authenticated verification of the accepted request and all owner scopes. */
internal data class NativeSparkTerminalProof(
    val receipt: String,
    val uid: String,
    val createdAtMillis: Long,
    val independentlyAbsent: Set<NativeSparkErasureScope>,
)

internal enum class NativeSparkErasureScope {
    ProfileAndHandle,
    VectorAndDescendants,
    CuratedAndSocial,
    ExpertCurrentAndLegacy,
    QuotaAndJobs,
    CloudBackup,
    PublicLinksAndCaches,
}

/**
 * Auth-last adapter. A returned deletion acknowledgement is not terminal success:
 * only a separate online observation of the terminal disappearance can report it.
 */
internal class NativeSparkAuthLast(
    app: FirebaseApp,
    private val inspectCompleteAbsence: suspend (String) -> NativeSparkTerminalProof?,
    private val observeTerminalAbsence: suspend (String) -> Boolean,
    private val markNeedsFreshConfirmation: suspend (String) -> Boolean,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    suspend fun run(receipt: String): NativeSparkWorkOutcome {
        if (!Regex("[a-f0-9]{64}").matches(receipt)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (observeTerminalAbsence(receipt)) return NativeSparkWorkOutcome.VerifiedTerminal
        val proof = inspectCompleteAbsence(receipt) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (proof.receipt != receipt || proof.createdAtMillis <= 0 ||
            proof.independentlyAbsent != NativeSparkErasureScope.entries.toSet()
        ) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        // Re-read the SDK User after every suspension: not just a matching email.
        val user = auth.currentUser ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (user.uid != proof.uid || user.metadata?.creationTimestamp != proof.createdAtMillis) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        try {
            user.delete().await()
        } catch (_: FirebaseAuthRecentLoginRequiredException) {
            return if (markNeedsFreshConfirmation(receipt)) {
                NativeSparkWorkOutcome.NeedsFreshConfirmation
            } else {
                NativeSparkWorkOutcome.MoreWorkOrUnresolved
            }
        }
        // Firebase may clear its session on delete. A trusted/exact receipt or
        // equivalent definitive observation must be readable without normal access.
        return if (observeTerminalAbsence(receipt)) {
            NativeSparkWorkOutcome.VerifiedTerminal
        } else {
            NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
    }
}
