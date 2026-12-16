package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore

/** Debug-only local instrumentation path. Never accepts live project IDs. */
internal object CommunityBuildIsolation {
    fun requireDemo(app: FirebaseApp, db: FirebaseFirestore) {
        require(app.options.projectId == "demo-pointify-community" && app.name.startsWith("pointify-demo-"))
        require(db.firestoreSettings.host in setOf("10.0.2.2:8080", "127.0.0.1:8080") &&
            !db.firestoreSettings.isSslEnabled)
    }
}

internal fun FirestoreCommunityRepository.Companion.forDemoEmulator(app: FirebaseApp): FirestoreCommunityRepository =
    FirestoreCommunityRepository(app, null, FirebaseFirestore.getInstance(app))
