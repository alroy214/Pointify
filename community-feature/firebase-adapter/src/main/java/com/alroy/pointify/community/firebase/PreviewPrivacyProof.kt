package com.alroy.pointify.community.firebase

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

internal enum class PreviewPrivacyOperation { Review, Hide, Restore }

internal data class PreviewPrivacyIntent(
    val operation: PreviewPrivacyOperation,
    val expectedRevision: String? = null,
) {
    fun valid(): Boolean = if (operation == PreviewPrivacyOperation.Review) {
        expectedRevision == null
    } else {
        expectedRevision?.let { revision ->
            REVISION.matches(revision) && revision.toLongOrNull()?.let { it < Long.MAX_VALUE } == true
        } == true
    }

    private companion object {
        val REVISION = Regex("0|[1-9][0-9]{0,18}")
    }
}

/** One verified Preview login generation: replace on suspension, sign-out or ownership change. */
internal class PreviewPrivacyBinding(val getFirebaseIdToken: suspend () -> String?)

internal interface PreviewPrivacyProofIssuer {
    suspend fun begin(intent: PreviewPrivacyIntent, firebaseIdToken: String): String?

    /** Trusted server validates provider proof independently before minting a one-use ticket. */
    suspend fun finish(
        intent: PreviewPrivacyIntent,
        firebaseIdToken: String,
        challenge: String,
        providerEvidence: String,
    ): String?
}

/** Attestation must be verifiably bound to this challenge, not merely a valid app token. */
internal fun interface PreviewChallengeAttestor {
    suspend fun attest(challenge: String): String?
}

/** Header material only. Never persist/log this object or put these values into JSON. */
internal class PreviewPrivacyAuthorization(
    private val firebaseIdToken: String,
    private val scopedTicket: String,
    private val current: () -> Boolean,
) {
    private val used = AtomicBoolean(false)

    fun takeHeaders(): Map<String, String>? {
        if (!used.compareAndSet(false, true) || !current()) return null
        return mapOf(
            "Authorization" to "Bearer $firebaseIdToken",
            "X-Pointify-App-Proof" to scopedTicket,
        )
    }
}

/**
 * Unmounted native sequencing boundary. No mint endpoint, credentials, or provider is
 * configured here. Identity and proof remain authoritative at the trusted server.
 */
internal class PreviewPrivacyProofCall(
    private val currentVerifiedBinding: () -> PreviewPrivacyBinding?,
    private val enabled: Boolean = false,
    private val issuer: PreviewPrivacyProofIssuer? = null,
    private val attestor: PreviewChallengeAttestor? = null,
) {
    suspend fun authorize(intent: PreviewPrivacyIntent): PreviewPrivacyAuthorization? {
        if (!enabled || issuer == null || attestor == null || !intent.valid()) return null
        return try {
            prepare(intent)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun prepare(intent: PreviewPrivacyIntent): PreviewPrivacyAuthorization? {
        val source = issuer ?: return null
        val provider = attestor ?: return null
        val binding = currentVerifiedBinding() ?: return null
        val current = {
            try {
                currentVerifiedBinding() === binding
            } catch (_: Exception) {
                false
            }
        }
        val bearer = binding.getFirebaseIdToken().credential() ?: return null
        if (!current()) return null
        val challenge = source.begin(intent, bearer).credential() ?: return null
        if (!current()) return null
        val evidence = provider.attest(challenge)?.takeIf { it.isNotBlank() && it.length <= 32768 } ?: return null
        if (!current()) return null
        val ticket = source.finish(intent, bearer, challenge, evidence).credential() ?: return null
        if (!current() || ticket == evidence || ticket == challenge || ticket == bearer) return null
        return PreviewPrivacyAuthorization(bearer, ticket, current)
    }

    private fun String?.credential(): String? = this?.takeIf(CREDENTIAL::matches)

    private companion object {
        val CREDENTIAL = Regex("[A-Za-z0-9._-]{1,8192}")
    }
}
