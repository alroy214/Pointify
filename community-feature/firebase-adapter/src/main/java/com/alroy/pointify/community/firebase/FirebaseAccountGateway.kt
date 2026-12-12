package com.alroy.pointify.community.firebase

import android.app.Activity
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountGateway

/** Activity is supplied on demand by the host. Do not retain an Activity across recreation. */
class FirebaseAccountGateway(
    private val auth: CommunityAuth,
    private val activity: () -> Activity,
    private val webClientId: String?,
) : CommunityAccountGateway {
    override fun currentIdentity(): AccountIdentity? =
        auth.currentIdentity()?.let { AccountIdentity(it.uid, it.emailVerified) }

    override suspend fun emailSignIn(email: String, password: String) {
        auth.signInWithEmail(email, password)
    }
    override suspend fun createAccount(email: String, password: String) {
        auth.createAccount(email, password)
    }
    override suspend fun googleSignIn() {
        auth.signInWithGoogle(activity(), requireNotNull(webClientId))
    }
    override suspend fun sendVerification() { auth.sendVerification() }
    override suspend fun refreshVerification() { auth.refreshIdentity() }
    override suspend fun resetPassword(email: String) { auth.resetPassword(email) }
    override suspend fun signOut(): Boolean = auth.signOut(activity())
}
