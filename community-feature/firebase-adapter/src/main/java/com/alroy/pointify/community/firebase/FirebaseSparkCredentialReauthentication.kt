package com.alroy.pointify.community.firebase

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/** Reauthenticate the exact existing Firebase Preview identity, never switch or create a user. */
internal class FirebaseSparkCredentialReauthentication(
    app: FirebaseApp,
    private val activity: () -> Activity,
    private val webClientId: String?,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    enum class Method { Password, Google }

    fun method(user: FirebaseUser): Method? {
        val linked = user.providerData.map { it.providerId }.toSet()
        val supportsGoogle = webClientId?.let {
            CommunityAuthPolicy.acceptsGoogleClient(FirebaseEnvironment.PREVIEW, it)
        } == true
        val hasPassword = EmailAuthProvider.PROVIDER_ID in linked && !user.email.isNullOrEmpty()
        return when {
            hasPassword -> Method.Password
            GoogleAuthProvider.PROVIDER_ID in linked && supportsGoogle -> Method.Google
            else -> null
        }
    }

    suspend fun authenticate(user: FirebaseUser, password: String?): Boolean {
        val before = requestOwner(user) ?: return false
        if (requestOwner(auth.currentUser ?: return false) != before) return false
        val credential = when (method(user)) {
            Method.Password -> {
                val ephemeral = password?.takeIf { it.isNotEmpty() } ?: return false
                EmailAuthProvider.getCredential(user.email ?: return false, ephemeral)
            }
            Method.Google -> {
                if (password != null) return false
                val currentActivity = activity()
                val clientId = webClientId ?: return false
                val googleOption = GetSignInWithGoogleOption.Builder(clientId).build()
                val request = GetCredentialRequest.Builder().addCredentialOption(googleOption).build()
                val credentials = CredentialManager.create(currentActivity)
                val credential = credentials.getCredential(currentActivity, request).credential
                if (credential !is CustomCredential ||
                    credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                ) return false
                val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                GoogleAuthProvider.getCredential(idToken, null)
            }
            null -> return false
        }
        val current = auth.currentUser ?: return false
        if (requestOwner(current) != before) return false
        current.reauthenticate(credential).await()
        return requestOwner(auth.currentUser ?: return false) == before
    }
}
