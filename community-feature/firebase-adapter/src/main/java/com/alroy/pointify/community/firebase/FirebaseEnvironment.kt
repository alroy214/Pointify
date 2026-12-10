package com.alroy.pointify.community.firebase

enum class FirebaseEnvironment(
    val packageName: String,
    val projectId: String,
    val appId: String,
    val senderId: String,
) {
    PRODUCTION(
        "com.alroy.pointify",
        "pointify-community",
        "1:126929205844:android:7da7895735c10e24058bc1",
        "126929205844",
    ),
    PREVIEW(
        "com.alroy.pointify.preview",
        "pointify-community-preview",
        "1:124314541334:android:84676963672f6145518437",
        "124314541334",
    ),
}

class CommunityFirebaseConfig(
    val projectId: String,
    val appId: String,
    val senderId: String,
    val apiKey: String,
)

fun FirebaseEnvironment.accepts(packageName: String, config: CommunityFirebaseConfig): Boolean =
    this.packageName == packageName &&
        projectId == config.projectId &&
        appId == config.appId &&
        senderId == config.senderId &&
        config.apiKey.isNotBlank()
