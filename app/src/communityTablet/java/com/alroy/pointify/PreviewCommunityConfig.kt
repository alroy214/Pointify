package com.alroy.pointify

import android.content.Context
import com.alroy.pointify.community.firebase.CommunityFirebaseConfig
import com.alroy.pointify.community.firebase.FirebaseEnvironment
import com.alroy.pointify.community.firebase.PreviewRegularReceiptConfig
import com.alroy.pointify.community.firebase.accepts
import org.json.JSONObject

internal class PreviewCommunityConfig(
    val firebase: CommunityFirebaseConfig,
    val webClientId: String?,
    val backupEnabled: Boolean,
    val expertMediaEnabled: Boolean,
    val expertCatalogEndpoint: String?,
    val expertPublicationOrigin: String?,
    val sparkExpertAssetIds: List<String>,
    val expertRecipeQueueEnabled: Boolean,
    val regularFinalizationOrigin: String?,
    val regularReceipts: PreviewRegularReceiptConfig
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
    val approved = json.optJSONArray("sparkExpertAssetIds")?.let { ids ->
        require(ids.length() in 1..8)
        List(ids.length()) { ids.getString(it) }.also {
            require(it.distinct() == it && it.all { id -> id.matches(Regex("[0-9a-f]{64}")) })
        }
    }.orEmpty()
    val regularReceipts = PreviewRegularReceiptConfig.fromPackagedOptions(
        FirebaseEnvironment.PREVIEW,
        json
    )
    PreviewCommunityConfig(
        config,
        json.optString("webClientId").takeIf { it.isNotBlank() },
        json.opt("enableAccountBackup") == true,
        json.opt("enableExpertMedia") == true,
        json.optString("expertCatalogEndpoint").takeIf { it.isNotBlank() },
        json.optString("expertPublicationOrigin").takeIf {
            it.isNotBlank() &&
                json.opt("enableExpertMedia") == true
        },
        approved,
        json.opt("enableExpertMedia") == true && json.opt("enableExpertRecipeQueue") == true,
        json.optString("expertPublicationOrigin").takeIf {
            it.isNotBlank() && regularReceipts.publicationReceiptsEnabled &&
                json.opt("enableRegularFinalization") == true
        },
        regularReceipts
    )
}.getOrNull()
