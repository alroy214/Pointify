package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityAccountPrivacyGateway
import com.alroy.pointify.community.CommunityAccountPrivacyState
import com.alroy.pointify.community.CommunityErasureConsent
import com.alroy.pointify.community.CommunityErasureState
import com.alroy.pointify.community.CommunityVisibilityReview
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** No credentials are carried by the work payload or put in local preferences. */
data class NativeSparkAcceptedErasure(val receipt: String)

interface NativeSparkErasureSession {
    /** Only present for a complete Preview Firebase deployment; missing scopes are not Ready. */
    val requiresDeletionPassword: Boolean get() = false
    suspend fun readyForDeletion(): Boolean = false
    suspend fun reauthenticate(): NativeSparkFreshConsent?
    suspend fun reauthenticate(password: String?): NativeSparkFreshConsent? =
        if (password == null) reauthenticate() else null
    suspend fun readCurrentPending(): NativeSparkAcceptedErasure?

    /** Hide normal account access immediately; keep the existing Firebase SDK session worker-only. */
    fun fenceOrdinaryUse()
}

fun interface NativeSparkFreshConsent {
    /** Atomically persist acceptance/fence in Firestore, then read it back online for this generation. */
    suspend fun accept(): NativeSparkAcceptedErasure?
}

/** Wraps the existing profile screen gateway without changing visibility behavior pre-consent. */
internal class NativeSparkErasureGateway(
    private val visibility: CommunityAccountPrivacyGateway,
    private val session: NativeSparkErasureSession,
    private val enqueue: suspend (String) -> Unit,
) : CommunityAccountPrivacyGateway {
    private val mutable = MutableStateFlow(
        visibility.state.value.copy(erasure = CommunityErasureState.Unavailable)
    )
    override val state: StateFlow<CommunityAccountPrivacyState> = mutable
    override val shapeVisibilityOnly get() = visibility.shapeVisibilityOnly
    override val canRefreshVisibility get() = visibility.canRefreshVisibility
    override val requiresDeletionPassword get() = session.requiresDeletionPassword
    override val supportsDeletionRequest = true
    private val readinessMutex = Mutex()

    private var accepted = false

    /** Recover between Firestore acknowledgement and WorkManager enqueue after process death. */
    suspend fun recoverAccepted() = readinessMutex.withLock {
        if (accepted) return@withLock
        val pending = session.readCurrentPending()
        if (pending != null) {
            markInProcess(pending)
        } else if (!accepted) {
            val ready = session.readyForDeletion()
            val erasure = if (ready) CommunityErasureState.Ready else CommunityErasureState.Unavailable
            if (!accepted) mutable.value = visibility.state.value.copy(erasure = erasure)
        }
    }

    override suspend fun refreshDeletionAvailability(): Boolean {
        try {
            recoverAccepted()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!accepted) {
                mutable.value = visibility.state.value.copy(erasure = CommunityErasureState.Unavailable)
            }
        }
        return mutable.value.erasure == CommunityErasureState.Ready
    }

    private suspend fun markInProcess(pending: NativeSparkAcceptedErasure) {
        check(Regex("[a-f0-9]{64}").matches(pending.receipt))
        withContext(NonCancellable) {
            // The UI must show accepted even if enqueuing fails; startup replays from Firestore.
            session.fenceOrdinaryUse()
            accepted = true
            mutable.value = CommunityAccountPrivacyState(erasure = CommunityErasureState.Received)
            try {
                enqueue(pending.receipt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Firebase already owns acceptance. Reconcile, don't ask for consent again.
            }
        }
    }

    override suspend fun refreshVisibility(): Boolean {
        if (accepted) return false
        val updated = visibility.refreshVisibility()
        if (!accepted) mutable.value = visibility.state.value.copy(erasure = mutable.value.erasure)
        return updated
    }

    override suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean): Boolean {
        if (accepted) return false
        val updated = visibility.setCommunityHidden(expected, hidden)
        if (!accepted) mutable.value = visibility.state.value.copy(erasure = mutable.value.erasure)
        return updated
    }

    override suspend fun reauthenticateForDeletion(): CommunityErasureConsent? =
        reauthenticateForDeletion(null)

    override suspend fun reauthenticateForDeletion(password: String?): CommunityErasureConsent? {
        if (accepted) return null
        val proof = session.reauthenticate(password) ?: return null
        val used = AtomicBoolean(false)
        return CommunityErasureConsent {
            if (accepted || !used.compareAndSet(false, true)) return@CommunityErasureConsent false
            val receipt = proof.accept() ?: return@CommunityErasureConsent false
            markInProcess(receipt)
            true
        }
    }
}
