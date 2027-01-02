package com.alroy.pointify.community.firebase

import android.app.Activity
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.lang.ref.WeakReference
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/**
 * Process-scoped native Preview runtime. Recovery may read previously accepted
 * Firebase state, but only a complete independently approved provider can
 * process it or expose new destructive confirmation.
 */
class FirebaseSparkApplicationErasure(
    context: Context,
    config: CommunityFirebaseConfig,
    private val includeNamedProfiles: Boolean = false,
    private val purgeNamedDeviceOutbox: suspend (String, Long) -> Boolean = { _, _ -> true },
) {
    private val applicationContext = context.applicationContext
    private val app = CommunityFirebaseBootstrap.initialize(
        applicationContext, FirebaseEnvironment.PREVIEW, config,
    )
    private val auth = FirebaseAuth.getInstance(app)
    private val db = FirebaseFirestore.getInstance(app)
    private val completedReceipt = MutableStateFlow<String?>(null)
    internal val completedDeletionReceipt = completedReceipt.asStateFlow()
    private val recovery = FirebaseSparkOwnerErasureSession(
        app,
        reauthenticateUser = { false }, // Recovery never initiates acceptance.
        fenceCommunityAccess = {},
    )
    private val acknowledgement = NativeSparkLocalAuthAcknowledgement(applicationContext)
    private val preparation = FirebaseSparkNativePreparation(
        applicationContext, app, includeNamedProfiles = includeNamedProfiles,
    )
    private val needsConfirmation = MutableStateFlow(false)
    internal val deletionNeedsReauthentication = needsConfirmation.asStateFlow()
    @Volatile private var confirmationReceipt: String? = null
    @Volatile private var credentialReauthentication: FirebaseSparkCredentialReauthentication? = null

    @Volatile private var provider: FirebaseSparkNativeErasureProvider? = null
    @Volatile private var hostActivity: WeakReference<Activity>? = null
    @Volatile private var hostFence: (() -> Unit)? = null

    /**
     * Configure from the app's trusted Preview origin, never an owner-supplied URL.
     * Configuration mounts only the implementation; readiness still needs the same live seal.
     */
    fun connectFirestoreDeletion(
        webClientId: String?,
        configuredExpertOrigin: String?,
    ) {
        val origin = configuredExpertOrigin?.let { value ->
            runCatching { URI(value) }.getOrNull()?.takeIf(::allowedExpertOrigin) ?: return
        }
        preparation.configureGalleryRetirement(origin?.toString())
        val inventory = FirebaseSparkSealedDeletionInventory(
            app, origin?.let { setOf(URI("https", it.host, null, null)) }.orEmpty(),
        )
        val runner = composeFirebaseSparkDeletion(
            app, recovery, inventory, authLast = ::nativeAuthLast, includeNamedProfiles = includeNamedProfiles,
        )
        attachVerifiedRunner(runner, webClientId)
    }

    private fun allowedExpertOrigin(origin: URI): Boolean =
        origin.scheme == "https" && !origin.host.isNullOrBlank() && origin.rawUserInfo == null &&
            origin.port == -1 && origin.rawPath.orEmpty() in setOf("", "/") &&
            origin.rawQuery == null && origin.rawFragment == null

    private fun nativeAuthLast(
        inspectCompleteAbsence: suspend (String) -> NativeSparkTerminalProof?,
    ): NativeSparkAuthLast = NativeSparkAuthLast(
        app,
        inspectCompleteAbsence,
        FirebaseSparkAuthProgress(app),
        acknowledgement,
    )

    internal fun attachForeground(activity: Activity, fence: () -> Unit) {
        hostActivity = WeakReference(activity)
        hostFence = fence
    }

    internal fun detachForeground(activity: Activity) {
        if (hostActivity?.get() !== activity) return
        hostFence = null
        hostActivity = null
    }

    /** A complete registered runner is prerequisite; this method does not build a placeholder. */
    private fun attachVerifiedRunner(
        runner: NativeSparkVerifiedCleanupRunner,
        webClientId: String?,
    ) {
        val reauth = FirebaseSparkCredentialReauthentication(
            app,
            activity = { checkNotNull(hostActivity?.get()) },
            webClientId = webClientId,
        )
        credentialReauthentication = reauth
        val session = FirebaseSparkOwnerErasureSession(
            app,
            reauthenticateUser = { false },
            fenceCommunityAccess = { hostFence?.invoke() },
            credentialReauthentication = reauth,
        )
        attachComplete(FirebaseSparkNativeErasureProvider(session, runner))
    }

    /**
     * This source never binds a placeholder authority. A separate integration
     * must supply concrete write fences, complete scoped observers and one-shot
     * terminal reservation before this call is reachable.
     */
    internal fun attachComplete(candidate: FirebaseSparkNativeErasureProvider) {
        check(provider == null || provider === candidate)
        provider = candidate
    }

    internal fun sessionFor(firebase: FirebaseApp, uid: String): NativeSparkErasureSession? =
        provider?.session?.takeIf { firebase === app && auth.currentUser?.uid == uid }

    /** Reconcile committed consent even if the process died before the original enqueue. */
    internal suspend fun recoverAcceptedFor(
        firebase: FirebaseApp,
        uid: String,
        fence: (String) -> Unit,
    ) {
        if (firebase !== app) return
        val observed = auth.currentUser?.let(::requestOwner)?.takeIf { it.uid == uid } ?: return
        val accepted = try {
            recovery.readCurrentPending()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An offline or denied read cannot accept work or arm a Ready state.
            null
        } ?: return
        withContext(NonCancellable) {
            if (auth.currentUser?.let(::requestOwner) != observed) return@withContext
            try {
                fence(accepted.receipt)
            } finally {
                try {
                    // WorkManager's unique receipt key reconciles a duplicate scheduling attempt.
                    enqueueAccepted(accepted.receipt)
                } catch (_: Exception) {
                    // The accepted Firebase receipt survives an enqueue failure.
                }
            }
        }
    }

    internal suspend fun enqueueAccepted(receipt: String) =
        NativeSparkErasureWorker.enqueue(applicationContext, receipt)

    internal fun pendingRequiresPassword(): Boolean =
        auth.currentUser?.let { credentialReauthentication?.method(it) } ==
            FirebaseSparkCredentialReauthentication.Method.Password

    internal suspend fun resumePendingDeletion(receipt: String, password: String?): Boolean {
        if (confirmationReceipt != receipt || !needsConfirmation.value) return false
        val user = auth.currentUser ?: return false
        val owner = requestOwner(user) ?: return false
        if (recovery.readCurrentPending()?.receipt != receipt) return false
        val reauth = credentialReauthentication ?: return false
        if (!reauth.authenticate(user, password)) return false
        if (auth.currentUser?.let(::requestOwner) != owner) return false
        auth.currentUser?.getIdToken(true)?.await()
        if (auth.currentUser?.let(::requestOwner) != owner ||
            recovery.readCurrentPending()?.receipt != receipt
        ) return false
        // The old work stopped at a provider-required reauthentication pause.
        // Explicit confirmation schedules a fresh attempt without new consent.
        confirmationReceipt = null
        needsConfirmation.value = false
        try {
            NativeSparkErasureWorker.enqueue(applicationContext, receipt, replace = true)
        } catch (error: Exception) {
            confirmationReceipt = receipt
            needsConfirmation.value = true
            throw error
        }
        return true
    }

    private suspend fun finishLocal(receipt: String) {
        withContext(NonCancellable) {
            preparation.clear(receipt)
            confirmationReceipt = null
            needsConfirmation.value = false
            completedReceipt.value = receipt
        }
    }

    private suspend fun terminalObserved(receipt: String): Boolean {
        val result = db.collection(FirebaseSparkOwnerErasureSession.RECEIPTS).document(receipt)
            .get(Source.SERVER).await()
        return !result.metadata.isFromCache && result.data == mapOf("state" to "verified_deleted")
    }

    suspend fun process(receipt: String): NativeSparkWorkOutcome {
        if (!NativeSparkErasureWorker.RECEIPT.matches(receipt)) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        // The native runner has already verified all cleanup scopes before Auth-last.
        // A durable acknowledgement means the exact Firebase Auth delete RPC succeeded;
        // it does not mean an independent E2E observer has verified the backend.
        if (acknowledgement.contains(receipt)) {
            finishLocal(receipt)
            return NativeSparkWorkOutcome.AuthDeletionAcknowledged
        }
        if (terminalObserved(receipt)) {
            finishLocal(receipt)
            return NativeSparkWorkOutcome.VerifiedTerminal
        }
        val bound = provider ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        val owner = auth.currentUser?.let(::requestOwner) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        val accepted = recovery.readCurrentPending()
        // Fence the same generation before Auth deletion; never purge an unrelated local library.
        if (accepted?.receipt != receipt || auth.currentUser?.let(::requestOwner) != owner ||
            !purgeNamedDeviceOutbox(owner.uid, owner.createdAtMs) || auth.currentUser?.let(::requestOwner) != owner
        ) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        // Newly accepted requests execute the native owner-scoped pipeline.
        // Previously admitted sealed requests retain their existing runner.
        val nativeOutcome = preparation.process(receipt, acknowledgement)
        val outcome = nativeOutcome ?: bound.step(receipt)
        if (nativeOutcome == NativeSparkWorkOutcome.NeedsFreshConfirmation) {
            confirmationReceipt = receipt
            needsConfirmation.value = true
        }
        if (outcome == NativeSparkWorkOutcome.AuthDeletionAcknowledged ||
            outcome == NativeSparkWorkOutcome.VerifiedTerminal
        ) {
            finishLocal(receipt)
        }
        return outcome
    }
}
