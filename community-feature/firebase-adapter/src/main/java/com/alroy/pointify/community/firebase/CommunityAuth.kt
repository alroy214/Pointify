package com.alroy.pointify.community.firebase

import android.app.Activity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.alroy.pointify.community.CommunityGoogleSignInException
import com.alroy.pointify.community.GoogleSignInProblem
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Explicit, opt-in authentication for the closed pilot.
 * Firestore rules authorize community operations using the verified email claim and service switches.
 * UI must serialize operations, cancel its scope on exit, and never log credentials/errors verbatim.
 */
class CommunityAuth(app: FirebaseApp, private val environment: FirebaseEnvironment) {
    init {
        requireLiveApp(app, environment)
    }
    private val auth = FirebaseAuth.getInstance(app)

    fun currentIdentity(): CommunityIdentity? = auth.currentUser?.identity()

    suspend fun signInWithEmail(email: String, password: String): CommunityIdentity {
        require(email.isNotBlank() && password.isNotEmpty())
        require(auth.currentUser == null) { "Sign out before changing account" }
        val result = auth.signInWithEmailAndPassword(email.trim(), password).await()
        return requireNotNull(result.user).identity()
    }

    suspend fun createAccount(email: String, password: String): CommunityIdentity {
        require(email.isNotBlank() && password.isNotEmpty())
        require(auth.currentUser == null) { "Sign out before changing account" }
        val result = auth.createUserWithEmailAndPassword(email.trim(), password).await()
        return requireNotNull(result.user).identity()
    }

    suspend fun signInWithGoogle(activity: Activity, webClientId: String): CommunityIdentity {
        if (!CommunityAuthPolicy.acceptsGoogleClient(environment, webClientId)) {
            throw CommunityGoogleSignInException(GoogleSignInProblem.UNAVAILABLE)
        }
        require(auth.currentUser == null) { "Sign out before changing account" }
        val option = GetSignInWithGoogleOption.Builder(webClientId).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (_: GetCredentialCancellationException) {
            throw CommunityGoogleSignInException(GoogleSignInProblem.CANCELED)
        } catch (_: GetCredentialProviderConfigurationException) {
            throw CommunityGoogleSignInException(GoogleSignInProblem.UNAVAILABLE)
        } catch (_: GetCredentialUnsupportedException) {
            throw CommunityGoogleSignInException(GoogleSignInProblem.UNAVAILABLE)
        } catch (_: NoCredentialException) {
            throw CommunityGoogleSignInException(GoogleSignInProblem.ACCOUNT_NOT_AVAILABLE)
        }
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
