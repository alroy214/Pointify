package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore

/** Release variant has no emulator factory or emulator endpoint. */
internal object CommunityBuildIsolation {
    @Suppress("UNUSED_PARAMETER")
    fun requireDemo(app: FirebaseApp, db: FirebaseFirestore): Nothing =
        error("Test-only repository is unavailable in release builds")
}
