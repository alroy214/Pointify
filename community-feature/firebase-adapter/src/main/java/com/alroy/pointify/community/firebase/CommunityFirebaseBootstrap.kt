package com.alroy.pointify.community.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import java.util.WeakHashMap

/**
 * Call only following explicit community opt-in and after live pilot approval.
 * Uses a named Firebase app; never falls back to the default app or another environment.
 * No device attestation is required. Authentication and server rules govern access.
 */
object CommunityFirebaseBootstrap {
    private val memoryConfigured = WeakHashMap<FirebaseFirestore, Boolean>()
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
        memoryFirestore(app, environment)
        return app
    }

    // Cache settings are immutable once any caller has opened Firestore. Configure here
    // before Auth listeners, recovery workers, or profile queries can start the shared SDK.
    @Synchronized
    internal fun memoryFirestore(app: FirebaseApp, environment: FirebaseEnvironment): FirebaseFirestore {
        requireLiveApp(app, environment)
        val instance = FirebaseFirestore.getInstance(app)
        requireLiveFirestore(instance)
        if (memoryConfigured[instance] != true) {
            instance.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
            memoryConfigured[instance] = true
        }
        return instance
    }
}
