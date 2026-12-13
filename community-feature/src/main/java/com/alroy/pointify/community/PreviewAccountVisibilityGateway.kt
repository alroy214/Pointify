package com.alroy.pointify.community

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** No owner, proof, credential, or network origin can enter the application request body. */
internal data class VisibilityWireRequest(
    val method: String,
    val path: String,
    val body: String? = null,
) {
    val contentType: String? get() = if (body == null) null else "application/json"
}

internal data class VisibilityWireResponse(val status: Int, val contentType: String?, val body: String)

/**
 * Future trusted transport boundary. Bind to one current, verified Preview account and
 * approved app-policy proof. The transport must attach these out of band (Firebase bearer
 * and X-Pointify-App-Proof), prohibit redirects and cross-origin credential forwarding,
 * enforce the selected Preview service, and bound bytes before allocating the response body.
 * No implementation is installed in the app.
 */
internal interface VerifiedPreviewVisibilityTransport {
    fun isCurrentVerifiedPreviewSession(): Boolean
    suspend fun exchange(request: VisibilityWireRequest): VisibilityWireResponse
}

internal const val PREVIEW_VISIBILITY_PATH = "/v2/community/account/visibility"
private const val MAX_VISIBILITY_BODY = 128
private val canonicalRevision = Regex("0|[1-9][0-9]{0,18}")
private val canonicalResult = Regex("""\{"hidden":(false|true),"revision":"(0|[1-9][0-9]{0,18})"\}""")

private fun String.revisionOrNull(): Long? =
    if (canonicalRevision.matches(this)) toLongOrNull() else null

internal fun visibilityReviewRequest() = VisibilityWireRequest("GET", PREVIEW_VISIBILITY_PATH)

internal fun visibilityMutationRequest(
    expected: CommunityVisibilityReview,
    hidden: Boolean
): VisibilityWireRequest? {
    if (expected.revision.revisionOrNull() == null || hidden == expected.hidden) return null
    val json = """{"hidden":$hidden,"expectedRevision":"${expected.revision}"}"""
    return VisibilityWireRequest("POST", PREVIEW_VISIBILITY_PATH, json)
}

/** Matches the pinned unmounted Preview WSGI handler's exact bounded success response. */
internal fun parseVisibilityReview(response: VisibilityWireResponse): CommunityVisibilityReview? {
    if (response.status != 200 || response.contentType != "application/json" ||
        response.body.length !in 1..MAX_VISIBILITY_BODY
    ) return null
    val fields = canonicalResult.matchEntire(response.body)?.groupValues ?: return null
    val revision = fields[2]
    if (revision.revisionOrNull() == null) return null
    return CommunityVisibilityReview(hidden = fields[1] == "true", revision = revision)
}

/**
 * Source-only reversible bridge. State is the server's current response, never optimistic.
 * A failed HTTP/contract result clears the capability until a fresh review; a revoked owner
 * binding cannot be reused. No deletion path or live provider is exposed.
 */
internal class PreviewAccountVisibilityGateway(
    private val transport: VerifiedPreviewVisibilityTransport
) : CommunityAccountPrivacyGateway {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(CommunityAccountPrivacyState())
    override val state = mutableState.asStateFlow()
    private var ownerBindingLost = false

    suspend fun refresh(): Boolean = mutex.withLock {
        update(exchange(visibilityReviewRequest()))
    }

    override suspend fun setCommunityHidden(
        expected: CommunityVisibilityReview,
        hidden: Boolean
    ): Boolean = mutex.withLock {
        if (!isCurrent() || state.value.visibility != expected) return false
        val revision = expected.revision.revisionOrNull() ?: return false
        if (revision == Long.MAX_VALUE) return update(null)
        val request = visibilityMutationRequest(expected, hidden) ?: return false
        val acknowledged = exchange(request)
        update(acknowledged?.takeIf {
            it.hidden == hidden && it.revision.revisionOrNull() == revision + 1
        })
    }

    override suspend fun reauthenticateForDeletion(): CommunityErasureConsent? = null

    private fun update(review: CommunityVisibilityReview?): Boolean {
        mutableState.value = CommunityAccountPrivacyState(visibility = review)
        return review != null
    }

    private fun isCurrent(): Boolean {
        if (!ownerBindingLost) {
            ownerBindingLost = try {
                !transport.isCurrentVerifiedPreviewSession()
            } catch (_: Exception) {
                true
            }
        }
        if (ownerBindingLost) update(null)
        return !ownerBindingLost
    }

    private suspend fun exchange(request: VisibilityWireRequest): CommunityVisibilityReview? = try {
        if (!isCurrent()) null else {
            val response = transport.exchange(request)
            if (isCurrent()) parseVisibilityReview(response) else null
        }
    } catch (failure: CancellationException) {
        // A mutating response may have been lost. Require a fresh review before another write.
        update(null)
        throw failure
    } catch (_: Exception) {
        null
    }
}
