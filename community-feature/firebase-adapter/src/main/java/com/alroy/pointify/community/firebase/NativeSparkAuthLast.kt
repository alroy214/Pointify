package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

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

internal enum class NativeSparkAuthPhase { Ready, AttemptRecorded, NeedsFreshConfirmation }

internal data class NativeSparkAuthCheckpoint(
    val receipt: String,
    val uid: String,
    val createdAtMillis: Long,
    val phase: NativeSparkAuthPhase,
)

/** Authoritative network observation, not a local FirebaseAuth null result. */
internal data class NativeSparkTerminalObservation(
    val receipt: String,
    val uid: String,
    val createdAtMillis: Long,
)

internal interface NativeSparkAuthProgress {
    suspend fun readCheckpoint(receipt: String): NativeSparkAuthCheckpoint?
    /** Persist a same-generation one-attempt reservation with CAS before deleting. */
    suspend fun reserveAuthAttempt(expected: NativeSparkAuthCheckpoint): Boolean
    /** Persist a provider-required reauthentication pause without reopening ordinary access. */
    suspend fun requireFreshConfirmation(expected: NativeSparkAuthCheckpoint): Boolean
    suspend fun observeTerminalAbsence(receipt: String): NativeSparkTerminalObservation?
}

/**
 * Auth-last adapter. A returned deletion acknowledgement is not terminal success:
 * only a separate online observation of the terminal disappearance can report it.
 */
internal class NativeSparkAuthLast(
    app: FirebaseApp,
    private val inspectCompleteAbsence: suspend (String) -> NativeSparkTerminalProof?,
    private val progress: NativeSparkAuthProgress,
    private val localAcknowledgement: NativeSparkLocalAuthAcknowledgement,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    suspend fun run(receipt: String): NativeSparkWorkOutcome {
        if (!Regex("[a-f0-9]{64}").matches(receipt)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (localAcknowledgement.contains(receipt)) return NativeSparkWorkOutcome.AuthDeletionAcknowledged
        val checkpoint = progress.readCheckpoint(receipt)
            ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (checkpoint.receipt != receipt || checkpoint.createdAtMillis <= 0) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        if (terminalVerified(checkpoint)) return NativeSparkWorkOutcome.VerifiedTerminal
        if (checkpoint.phase == NativeSparkAuthPhase.NeedsFreshConfirmation) {
            return NativeSparkWorkOutcome.NeedsFreshConfirmation
        }
        if (checkpoint.phase == NativeSparkAuthPhase.AttemptRecorded) {
            // Do not blindly dispatch again after an interruption or lost acknowledgement.
            // Only independent reconciliation may reset a reservation or acknowledge absence.
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        val proof = inspectCompleteAbsence(receipt) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (proof.receipt != receipt || proof.uid != checkpoint.uid ||
            proof.createdAtMillis != checkpoint.createdAtMillis ||
            proof.independentlyAbsent != NativeSparkErasureScope.entries.toSet()
        ) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        // Re-read the SDK User after every suspension: not just a matching email.
        val user = auth.currentUser ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (user.uid != proof.uid || user.metadata?.creationTimestamp != proof.createdAtMillis) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        if (!progress.reserveAuthAttempt(checkpoint)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        val current = auth.currentUser
        if (current == null || current !== user || current.uid != proof.uid || current.metadata?.creationTimestamp != proof.createdAtMillis) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        try {
            user.delete().await()
        } catch (_: FirebaseAuthRecentLoginRequiredException) {
            return if (progress.requireFreshConfirmation(checkpoint.copy(phase = NativeSparkAuthPhase.AttemptRecorded))) {
                NativeSparkWorkOutcome.NeedsFreshConfirmation
            } else {
                NativeSparkWorkOutcome.MoreWorkOrUnresolved
            }
        }
        // The exact Firebase Auth RPC acknowledged deletion. Persist that fact
        // locally without retaining a credential or writing a shared receipt as
        // if an independent privileged observer had verified it.
        return if (withContext(NonCancellable) { localAcknowledgement.record(receipt) }) {
            NativeSparkWorkOutcome.AuthDeletionAcknowledged
        } else {
            NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
    }
    private suspend fun terminalVerified(expected: NativeSparkAuthCheckpoint): Boolean {
        val observed = progress.observeTerminalAbsence(expected.receipt) ?: return false
        return observed.receipt == expected.receipt && observed.uid == expected.uid &&
            observed.createdAtMillis == expected.createdAtMillis
    }
}
