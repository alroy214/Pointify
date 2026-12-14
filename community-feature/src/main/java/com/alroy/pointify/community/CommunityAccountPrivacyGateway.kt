package com.alroy.pointify.community

import kotlinx.coroutines.flow.StateFlow

data class CommunityVisibilityReview(val hidden: Boolean, val revision: String)

/** Null visibility and Unavailable deletion mean that no capable trusted provider is mounted. */
data class CommunityAccountPrivacyState(
    val visibility: CommunityVisibilityReview? = null,
    val erasure: CommunityErasureState = CommunityErasureState.Unavailable,
)

enum class CommunityErasureState { Unavailable, Ready, Received }

/** A one-use in-memory authorization bound by the adapter to the same account and fresh auth. */
fun interface CommunityErasureConsent {
    suspend fun requestDeletion(): Boolean
}

/**
 * Optional, trusted Preview session capability, never constructed from UI/user-selected IDs.
 * An adapter must bind every action to the current verified owner (including after suspension),
 * use the server revision for visibility, and report Received only from a trusted receipt.
 * A true deletion response acknowledges receipt, not that account or data were deleted.
 */
interface CommunityAccountPrivacyGateway {
    val state: StateFlow<CommunityAccountPrivacyState>
    val shapeVisibilityOnly: Boolean get() = false
    val canRefreshVisibility: Boolean get() = false
    val requiresDeletionPassword: Boolean get() = false
    val supportsDeletionRequest: Boolean get() = false
    suspend fun refreshDeletionAvailability(): Boolean = state.value.erasure == CommunityErasureState.Ready
    suspend fun refreshVisibility(): Boolean = false

    suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean): Boolean

    /** Performs provider re-authentication and returns an opaque consent action; no deletion here. */
    suspend fun reauthenticateForDeletion(): CommunityErasureConsent?

    suspend fun reauthenticateForDeletion(password: String?): CommunityErasureConsent? =
        if (password == null) reauthenticateForDeletion() else null
}
