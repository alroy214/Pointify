package com.alroy.pointify.community.firebase

import android.app.Activity
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountGateway

/** Activity is supplied on demand by the host. Do not retain an Activity across recreation. */
class FirebaseAccountGateway(
    private val auth: CommunityAuth,
    private val activity: () -> Activity,
    private val webClientId: String?,
    private val ordinaryUseAllowed: () -> Boolean = { true },
) : CommunityAccountGateway {
    override fun currentIdentity(): AccountIdentity? =
        auth.currentIdentity()?.takeIf { ordinaryUseAllowed() }?.let { AccountIdentity(it.uid, it.emailVerified) }

    override suspend fun emailSignIn(email: String, password: String) {
        check(ordinaryUseAllowed())
        auth.signInWithEmail(email, password)
    }
    override suspend fun createAccount(email: String, password: String) {
        check(ordinaryUseAllowed())
        auth.createAccount(email, password)
    }
    override suspend fun googleSignIn() {
        check(ordinaryUseAllowed())
        auth.signInWithGoogle(activity(), requireNotNull(webClientId))
    }
    override suspend fun sendVerification() {
        check(ordinaryUseAllowed())
        auth.sendVerification()
    }
    override suspend fun refreshVerification() {
        check(ordinaryUseAllowed())
        auth.refreshIdentity()
    }
    override suspend fun resetPassword(email: String) {
        check(ordinaryUseAllowed())
        auth.resetPassword(email)
    }
    override suspend fun signOut(): Boolean = ordinaryUseAllowed() && auth.signOut(activity())
}
