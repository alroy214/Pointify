package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityAccountPrivacyGateway
import com.alroy.pointify.community.CommunityAccountPrivacyState
import com.alroy.pointify.community.CommunityErasureConsent
import com.alroy.pointify.community.CommunityVisibilityReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One verified account in the foreground. Only Firebase's shape/profile rules are supported. */
internal class FirebaseShapePrivacyGateway(
    private val firebase: FirebaseVectorAccountVisibility,
    private val current: () -> Boolean,
) : CommunityAccountPrivacyGateway {
    override val shapeVisibilityOnly = true
    override val canRefreshVisibility = true
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(CommunityAccountPrivacyState())
    override val state = mutableState.asStateFlow()

    override suspend fun refreshVisibility() = mutex.withLock { resolve { true } }

    override suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean) =
        mutex.withLock {
            if (mutableState.value.visibility != expected) return@withLock false
            resolve { firebase.setHidden(expected, hidden) } &&
                mutableState.value.visibility?.hidden == hidden
        }

    private suspend fun resolve(action: suspend () -> Boolean): Boolean {
        val result = try {
            if (!current()) null else {
                val accepted = action()
                val review = if (current()) firebase.load() else null
                if (current() && review != null) accepted to review else null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        mutableState.value = CommunityAccountPrivacyState(visibility = result?.second)
        return result?.first == true
    }

    override suspend fun reauthenticateForDeletion(): CommunityErasureConsent? = null
}
