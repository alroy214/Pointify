package com.alroy.pointify.community.firebase

import android.app.Activity
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException

/**
 * Process-scoped native Preview runtime. Recovery may read previously accepted
 * Firebase state, but only a complete independently approved provider can
 * process it or expose new destructive confirmation.
 */
class FirebaseSparkApplicationErasure(
    context: Context,
    config: CommunityFirebaseConfig,
) {
    private val applicationContext = context.applicationContext
    private val app = CommunityFirebaseBootstrap.initialize(applicationContext, FirebaseEnvironment.PREVIEW, config)
    private val auth = FirebaseAuth.getInstance(app)
    private val recovery = FirebaseSparkOwnerErasureSession(
        app,
        reauthenticateUser = { false }, // Recovery never collects credentials or initiates acceptance.
        fenceCommunityAccess = {},
    )
    private val acknowledgement = NativeSparkLocalAuthAcknowledgement(applicationContext)

    @Volatile private var provider: FirebaseSparkNativeErasureProvider? = null
    @Volatile private var hostActivity: WeakReference<Activity>? = null
    @Volatile private var hostFence: (() -> Unit)? = null

    /** Only a verified read-only inventory can be attached by the Preview composition root. */
    internal fun attachVerifiedInventory(
        inventory: FirebaseSparkDeletionInventory,
        webClientId: String?,
    ) {
        val runner = composeFirebaseSparkDeletion(
            app, recovery, inventory,
            authLast = ::nativeAuthLast,
        )
        attachVerifiedRunner(runner, webClientId)
    }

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
    internal fun attachVerifiedRunner(
        runner: NativeSparkVerifiedCleanupRunner,
        webClientId: String?,
    ) {
        val reauth = FirebaseSparkCredentialReauthentication(
            app,
            activity = { checkNotNull(hostActivity?.get()) },
            webClientId = webClientId,
        )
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

    internal suspend fun hasAcceptedFor(firebase: FirebaseApp, uid: String): Boolean {
        if (firebase !== app || auth.currentUser?.uid != uid) return false
        return try {
            recovery.readCurrentPending() != null && auth.currentUser?.uid == uid
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Not visible as active from an offline/denied read; no Ready inference.
            false
        }
    }

    suspend fun process(receipt: String): NativeSparkWorkOutcome {
        if (!NativeSparkErasureWorker.RECEIPT.matches(receipt)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (acknowledgement.contains(receipt)) return NativeSparkWorkOutcome.AuthDeletionAcknowledged
        val bound = provider ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        val accepted = recovery.readCurrentPending()
        // A missing SDK session or foreign receipt must not run any write.
        return if (accepted?.receipt == receipt) bound.step(receipt) else NativeSparkWorkOutcome.MoreWorkOrUnresolved
    }
}
