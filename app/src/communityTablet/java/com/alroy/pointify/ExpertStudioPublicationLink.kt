package com.alroy.pointify

import android.content.Context
import com.alroy.pointify.community.firebase.ExpertRecipeJob
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

private const val MAX_EXPERT_SLOT = 10
private const val EXPERT_LINK_PREFS = "owned_publication_links"
private val expertLinkHash = Regex("[0-9a-f]{64}")

internal data class ExpertStudioReceipt(
    val slot: Int,
    val jobId: String,
    val publicId: String,
    val digest: String
) {
    init {
        require(
            slot in 1..MAX_EXPERT_SLOT &&
                listOf(jobId, publicId, digest).all(expertLinkHash::matches)
        )
    }

    fun matches(state: ExpertRecipeJob): Boolean =
        state.id == jobId && state.publicId == publicId &&
            state.status in setOf("published", "hidden")

    suspend fun isPublic(
        current: suspend (Int) -> ExpertRecipeJob,
        preview: suspend (String, String) -> Boolean
    ): Boolean {
        val state = current(slot)
        return matches(state) && state.status == "published" && preview(publicId, digest)
    }
}

internal suspend fun expertLocalRevision(state: NativeHostState, profile: SavedPointer): String =
    withContext(Dispatchers.IO) {
        state.bridge.sourceRevision(profile.copy(name = "Expert local source"))
    }

private fun expertLinkKey(uid: String, id: String) = "$uid:$id:expert-receipt-v1"

internal fun saveExpertStudioLink(
    context: Context,
    uid: String,
    id: String,
    revision: String,
    receipt: ExpertStudioReceipt
) {
    val raw = JSONObject()
        .put("revision", revision)
        .put("slot", receipt.slot)
        .put("job", receipt.jobId)
        .put("public", receipt.publicId)
        .put("digest", receipt.digest)
    context.getSharedPreferences(EXPERT_LINK_PREFS, Context.MODE_PRIVATE)
        .edit().putString(expertLinkKey(uid, id), raw.toString()).apply()
}

internal fun readExpertStudioLink(
    context: Context,
    uid: String,
    id: String,
    revision: String
): ExpertStudioReceipt? {
    val prefs = context.getSharedPreferences(EXPERT_LINK_PREFS, Context.MODE_PRIVATE)
    val raw = prefs.getString(expertLinkKey(uid, id), null) ?: return null
    return decodeExpertStudioLink(raw, revision)
}

private fun decodeExpertStudioLink(raw: String, revision: String): ExpertStudioReceipt? = try {
    val row = JSONObject(raw)
    if (row.getString("revision") == revision) {
        ExpertStudioReceipt(
            row.getInt("slot"),
            row.getString("job"),
            row.getString("public"),
            row.getString("digest")
        )
    } else {
        null
    }
} catch (_: JSONException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

internal data class ExpertStudioVisibility(
    val revision: String,
    val receipt: ExpertStudioReceipt,
    val job: ExpertRecipeJob
) {
    val label: Int
        get() = if (job.status == "hidden") {
            R.string.expert_individual_hidden
        } else {
            R.string.library_community_published
        }
}

internal suspend fun readExpertStudioStatus(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer
): ExpertStudioVisibility? {
    val owner = state.owner ?: return null
    val origin = state.recipePublicationOrigin ?: return null
    if (!owner.ownsExpertSlot(uid)) return null
    val revision = expertLocalRevision(state, profile)
    val link = readExpertStudioLink(context, uid, profile.id, revision) ?: return null
    val client = owner.recipePublicationClient(origin) ?: return null
    val job = client.state(link.slot, uid)
    if (!link.matches(job)) return null
    if (job.status == "published" && !client.verifyPublishedPng(link.publicId, link.digest)) return null
    val same = state.owner === owner && owner.ownsExpertSlot(uid) &&
        expertLocalRevision(state, profile) == revision
    return ExpertStudioVisibility(revision, link, job).takeIf { same }
}

internal suspend fun updateExpertStudioVisibility(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer,
    reviewed: ExpertStudioVisibility
): ExpertStudioVisibility {
    val owner = checkNotNull(state.owner)
    val client = owner.recipePublicationClient(checkNotNull(state.recipePublicationOrigin))
    val latest = readExpertStudioStatus(context, state, uid, profile)
    checkNotNull(latest)
    check(client != null && latest == reviewed && latest.job.individualVisibilityEnabled)
    check(state.owner === owner && owner.ownsExpertSlot(uid))
    val confirmed = client.setOwnPublicationHidden(latest.job, uid, latest.job.status == "published")
    check(latest.receipt.matches(confirmed) && state.owner === owner && owner.ownsExpertSlot(uid))
    if (confirmed.status == "published") {
        check(client.verifyPublishedPng(latest.receipt.publicId, latest.receipt.digest))
    }
    return latest.copy(job = confirmed)
}
