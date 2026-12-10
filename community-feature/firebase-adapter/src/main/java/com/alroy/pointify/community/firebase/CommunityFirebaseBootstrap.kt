package com.alroy.pointify.community.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

/**
 * Call only following explicit community opt-in and after live pilot approval.
 * Uses a named Firebase app; never falls back to the default app or another environment.
 * No device attestation is required. Authentication and server rules govern access.
 */
object CommunityFirebaseBootstrap {
    @Synchronized
    fun initialize(
        context: Context,
        environment: FirebaseEnvironment,
        config: CommunityFirebaseConfig,
    ): FirebaseApp {
        require(environment.accepts(context.packageName, config)) {
            "Community Firebase configuration does not match the application environment"
        }
        val name = communityAppName(environment)
        val appContext = context.applicationContext
        val existing = FirebaseApp.getApps(appContext).firstOrNull { it.name == name }
        if (existing != null) {
            require(existing.options.projectId == config.projectId &&
                existing.options.applicationId == config.appId &&
                existing.options.gcmSenderId == config.senderId &&
                existing.options.apiKey == config.apiKey) {
                "Existing community Firebase configuration mismatch"
            }
        }
        val app = existing ?: FirebaseApp.initializeApp(
            appContext,
            FirebaseOptions.Builder()
                .setProjectId(config.projectId)
                .setApplicationId(config.appId)
                .setGcmSenderId(config.senderId)
                .setApiKey(config.apiKey)
                .build(),
            name,
        )
        requireLiveApp(app, environment)
        return app
    }
}
