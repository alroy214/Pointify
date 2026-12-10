package com.alroy.pointify

import android.content.Context
import com.alroy.pointify.community.firebase.CommunityFirebaseConfig
import com.alroy.pointify.community.firebase.FirebaseEnvironment
import com.alroy.pointify.community.firebase.accepts
import org.json.JSONObject

internal class PreviewCommunityConfig(
    val firebase: CommunityFirebaseConfig,
    val webClientId: String?,
    val backupEnabled: Boolean,
    val expertMediaEnabled: Boolean
)

/** Only the opt-in Preview ships client configuration. Missing or mismatched configuration fails closed. */
internal fun loadPreviewCommunityConfig(context: Context): PreviewCommunityConfig? = runCatching {
    val json = context.assets.open("pointify-community-preview.json").bufferedReader().use {
        JSONObject(it.readText())
    }
    val config = CommunityFirebaseConfig(
        json.getString("projectId"),
        json.getString("appId"),
        json.getString("senderId"),
        json.getString("apiKey")
    )
    require(FirebaseEnvironment.PREVIEW.accepts(context.packageName, config))
    PreviewCommunityConfig(
        config,
        json.optString("webClientId").takeIf { it.isNotBlank() },
        json.opt("enableAccountBackup") == true,
        json.opt("enableExpertMedia") == true
    )
}.getOrNull()
