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
    val expertMediaEnabled: Boolean,
    val expertCatalogEndpoint: String?,
    val expertPublicationOrigin: String?,
    val sparkExpertAssetIds: List<String>,
    val expertRecipeQueueEnabled: Boolean,
    val nativeVisibilityOrigin: String?,
    val namedCursorProfilesEnabled: Boolean = false,
    val firestoreExpertVisibilityEnabled: Boolean = false,
    val firestoreExpertImagePagingEnabled: Boolean = false,
    val regularPublicationOrigin: String? = null,
    val regularDurableWakeEnabled: Boolean = false,
    val ownerExpertCatalogEnabled: Boolean = false,
    val ownerExpertReadOrigin: String? = null,
    val publicExpertAvatarEnabled: Boolean = false,
    val expertCreatorSourceAliasEnabled: Boolean = false,
    val expertCanonicalQuickShareEnabled: Boolean = false,
    val regularCanonicalQuickShareEnabled: Boolean = false,
    val reportReceiptEnabled: Boolean = false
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
    val approved = approvedPreviewExpertIds(json)
    val publicationOrigin = json.optString("expertPublicationOrigin")
    val ownerCatalogReady = json.opt("enableOwnerExpertCatalog") == true &&
        json.opt("enableOwnerNativeExpertCatalog") == true &&
        json.opt("enableExpertMedia") == true &&
        publicationOrigin == "https://pointify-expert-preview-backup.onrender.com"
    PreviewCommunityConfig(
        config,
        json.optString("webClientId").takeIf { it.isNotBlank() },
        json.opt("enableAccountBackup") == true,
        json.opt("enableExpertMedia") == true,
        json.optString("expertCatalogEndpoint").takeIf { it.isNotBlank() },
        publicationOrigin.takeIf {
            it.isNotBlank() &&
                json.opt("enableExpertMedia") == true
        },
        approved,
        json.opt("enableExpertMedia") == true && json.opt("enableExpertRecipeQueue") == true &&
            publicationOrigin == "https://pointify-expert-preview-backup.onrender.com",
        (json.opt("nativeVisibilityOrigin") as? String).takeIf {
            json.opt("enableNativeVisibility") ==
                true
        },
        namedCursorProfilesEnabled =
        json.opt("enableAccountBackup") == true && json.opt("enableNamedCursorProfiles") == true,
        firestoreExpertVisibilityEnabled = firestoreExpertVisibilityRequested(json),
        firestoreExpertImagePagingEnabled = json.opt("enableFirestoreExpertImagePaging") == true,
        regularPublicationOrigin = previewRegularPublicationOrigin(json),
        regularDurableWakeEnabled = json.opt("enableRegularDurableWakeReceipt") == true &&
            previewRegularPublicationOrigin(json) != null,
        ownerExpertCatalogEnabled = ownerCatalogReady,
        ownerExpertReadOrigin = publicationOrigin.takeIf { ownerCatalogReady },
        publicExpertAvatarEnabled =
        ownerCatalogReady &&
            json.opt("enablePublicExpertAvatar") == true,
        expertCreatorSourceAliasEnabled = expertCreatorSourceAliasRequested(
            json,
            publicationOrigin
        ),
        expertCanonicalQuickShareEnabled = expertCanonicalQuickShareRequested(
            json,
            publicationOrigin
        ),
        regularCanonicalQuickShareEnabled = regularCanonicalQuickShareRequested(
            json,
            publicationOrigin
        ),
        reportReceiptEnabled = reportReceiptRequested(json)
    )
}.getOrNull()

// Report receipt transport is off until explicitly enabled in a reviewed Preview build.
internal fun reportReceiptRequested(json: JSONObject): Boolean =
    json.opt("enableReportNotificationReceipt") == true

private const val MAX_SPARK_EXPERT_ASSET_IDS = 8

private fun approvedPreviewExpertIds(json: JSONObject): List<String> =
    json.optJSONArray("sparkExpertAssetIds")?.let { ids ->
        require(ids.length() in 1..MAX_SPARK_EXPERT_ASSET_IDS)
        List(ids.length()) { ids.getString(it) }.also {
            require(it.distinct() == it && it.all { id -> id.matches(Regex("[0-9a-f]{64}")) })
        }
    }.orEmpty()

// Separately opt in only after the exact source-proof backend is deployed and reviewed.
internal fun expertCreatorSourceAliasRequested(json: JSONObject, origin: String): Boolean =
    json.opt("enableExpertMedia") == true &&
        origin == "https://pointify-expert-preview-backup.onrender.com" &&
        json.opt("enableExpertCreatorSourceAlias") == true

// Not emitted by current staging. An owner-reviewed Preview activation requires an exact
// deployed share-v1 proof and the published canonical asset pair/page. This opt-in
// only admits lookups; the per-marker reader still proves current identity and all assets.
internal fun expertCanonicalQuickShareRequested(json: JSONObject, origin: String): Boolean =
    expertCreatorSourceAliasRequested(json, origin) &&
        json.opt("enableExpertCanonicalQuickShare") == true

// Independent Regular route and client capability; not emitted by current staging.
internal fun regularCanonicalQuickShareRequested(json: JSONObject, origin: String): Boolean =
    expertCreatorSourceAliasRequested(json, origin) &&
        json.opt("enableRegularCanonicalQuickShare") == true

// Intentionally not emitted by current Preview staging; activate only with proven guest rules.
internal fun firestoreExpertVisibilityRequested(json: JSONObject): Boolean =
    json.opt("enableFirestoreExpertVisibility") == true

private fun previewRegularPublicationOrigin(json: JSONObject): String? {
    if (!json.has("enableRegularPublicationReceipts") &&
        !json.has("enableRegularFinalization") && !json.has("regularFinalizationOrigin")
    ) {
        return null
    }
    require(json.opt("enableRegularPublicationReceipts") == true)
    require(json.opt("enableRegularFinalization") == true)
    return json.getString("regularFinalizationOrigin").also {
        require(it == "https://pointify-expert-preview-backup.onrender.com")
    }
}
