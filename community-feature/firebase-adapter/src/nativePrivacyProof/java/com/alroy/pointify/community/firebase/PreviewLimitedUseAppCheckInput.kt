package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Optional app-identity input, NOT a PreviewChallengeAttestor. A standard App Check token
 * does not attest an arbitrary server nonce, does not carry the Firebase Auth user's UID,
 * and must never be used directly as X-Pointify-App-Proof. No provider is installed here.
 */
internal class PreviewLimitedUseAppCheckInput(
    private val previewApp: FirebaseApp,
    private val approved: Boolean = false,
) {
    suspend fun load(): String? {
        if (!approved) return null
        return try {
            requireLiveApp(previewApp, FirebaseEnvironment.PREVIEW)
            FirebaseAppCheck.getInstance(previewApp).getLimitedUseAppCheckToken().await().token
                .takeIf { it.isNotBlank() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
}
