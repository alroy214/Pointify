package com.alroy.pointify.community.firebase

import android.app.Activity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Explicit, opt-in authentication for the closed pilot.
 * Authentication is not admission. Firestore rules make all authorization decisions.
 * UI must serialize operations, cancel its scope on exit, and never log credentials/errors verbatim.
 */
class CommunityAuth(app: FirebaseApp, private val environment: FirebaseEnvironment) {
    init {
        require(CommunityAuthPolicy.acceptsAuthProject(environment, app.options.projectId, app.options.applicationId))
    }
    private val auth = FirebaseAuth.getInstance(app)

    fun currentIdentity(): CommunityIdentity? = auth.currentUser?.identity()

    suspend fun signInWithEmail(email: String, password: String): CommunityIdentity {
        require(email.isNotBlank() && password.isNotEmpty())
        require(auth.currentUser == null) { "Sign out before changing account" }
        val result = auth.signInWithEmailAndPassword(email.trim(), password).await()
        return requireNotNull(result.user).identity()
    }

    suspend fun signInWithGoogle(activity: Activity, webClientId: String): CommunityIdentity {
        require(CommunityAuthPolicy.acceptsGoogleClient(environment, webClientId)) {
            "Google sign-in is not configured for this environment"
        }
        require(auth.currentUser == null) { "Sign out before changing account" }
        val option = GetSignInWithGoogleOption.Builder(webClientId).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = CredentialManager.create(activity).getCredential(activity, request).credential
        require(credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Unsupported credential"
        }
        val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
        val result = auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
        return requireNotNull(result.user).identity()
    }

    suspend fun sendVerification() {
        val user = requireNotNull(auth.currentUser)
        if (!user.isEmailVerified) user.sendEmailVerification().await()
    }

    suspend fun refreshIdentity(): CommunityIdentity? {
        val user = auth.currentUser ?: return null
        user.reload().await()
        user.getIdToken(true).await()
        return auth.currentUser?.identity()
    }

    suspend fun resetPassword(email: String) {
        require(email.isNotBlank())
        auth.sendPasswordResetEmail(email.trim()).await()
    }

    /** Returns false if provider-session cleanup failed; Firebase sign-out still takes effect. */
    suspend fun signOut(activity: Activity): Boolean {
        auth.signOut()
        return try {
            CredentialManager.create(activity).clearCredentialState(ClearCredentialStateRequest())
            true
        } catch (_: ClearCredentialException) {
            false
        }
    }

    private fun FirebaseUser.identity() = CommunityIdentity(uid, isEmailVerified)
}
