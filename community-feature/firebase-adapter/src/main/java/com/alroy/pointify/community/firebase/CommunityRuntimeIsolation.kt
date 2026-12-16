package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import java.util.Locale

internal fun communityAppName(environment: FirebaseEnvironment): String =
    "pointify-community-" + environment.name.lowercase(Locale.ROOT)

/** Local misconfiguration guard, not an authorization boundary. Server rules remain authoritative. */
internal fun requireLiveApp(app: FirebaseApp, environment: FirebaseEnvironment) {
    val options = app.options
    require(app.name == communityAppName(environment))
    require(environment.accepts(app.applicationContext.packageName, CommunityFirebaseConfig(
        options.projectId.orEmpty(), options.applicationId, options.gcmSenderId.orEmpty(), options.apiKey.orEmpty(),
    ))) { "Community app environment mismatch" }
}

internal fun requireLiveFirestore(db: FirebaseFirestore) {
    require(db.firestoreSettings.host == "firestore.googleapis.com" && db.firestoreSettings.isSslEnabled) {
        "Live community requires the default TLS Firestore endpoint"
    }
}
