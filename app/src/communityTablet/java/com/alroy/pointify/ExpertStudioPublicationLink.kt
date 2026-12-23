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
private val expertReservationLock = Any()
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

    suspend fun isPublic(
        current: suspend (Int) -> ExpertRecipeJob,
        preview: suspend (String, String) -> Boolean
    ): Boolean {
        val state = current(slot)
        return state.id == jobId && state.status == "published" && state.publicId == publicId &&
            preview(publicId, digest)
    }
}

internal suspend fun expertLocalRevision(state: NativeHostState, profile: SavedPointer): String =
    withContext(Dispatchers.IO) {
        state.bridge.sourceRevision(profile.copy(name = "Expert local source"))
    }

private fun expertLinkKey(uid: String, id: String) = "$uid:$id:expert-receipt-v1"

/** Refuse any established or uncertain publication of this stable saved design. */
internal fun reserveExpertStudioPublication(
    context: Context,
    uid: String,
    id: String,
    revision: String,
    generation: Long
) {
    synchronized(expertReservationLock) {
        val prefs = context.getSharedPreferences(EXPERT_LINK_PREFS, Context.MODE_PRIVATE)
        val key = expertLinkKey(uid, id)
        check(!prefs.contains(key)) { "Verify the prior Expert publication first" }
        val pending = JSONObject().put("revision", revision).put("generation", generation)
            .put("state", "pending")
        check(prefs.edit().putString(key, pending.toString()).commit())
    }
}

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
    synchronized(expertReservationLock) {
        check(
            context.getSharedPreferences(EXPERT_LINK_PREFS, Context.MODE_PRIVATE)
                .edit().putString(expertLinkKey(uid, id), raw.toString()).commit()
        )
    }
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

internal suspend fun readExpertStudioStatus(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer
): Int? {
    val owner = state.owner
    val origin = state.recipePublicationOrigin
    if (owner == null || origin == null || !owner.ownsExpertSlot(uid)) return null
    val revision = expertLocalRevision(state, profile)
    val link = readExpertStudioLink(context, uid, profile.id, revision)
    val client = owner.recipePublicationClient(origin)
    val public = if (link == null || client == null) {
        false
    } else {
        link.isPublic({ client.state(it, uid) }, client::verifyPublishedPng)
    }
    val same = state.owner === owner && owner.ownsExpertSlot(uid) &&
        expertLocalRevision(state, profile) == revision
    return R.string.library_community_published.takeIf { same && public }
}

internal data class ExpertStudioVisibility(
    val uid: String,
    val profile: SavedPointer,
    val revision: String,
    val receipt: ExpertStudioReceipt,
    val hidden: Boolean
) {
    val label: Int
        get() = if (hidden) {
            R.string.expert_individual_hidden
        } else {
            R.string.library_community_published
        }
}

internal suspend fun readFirestoreExpertStudioStatus(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer
): ExpertStudioVisibility? {
    val owner = state.owner
    val origin = state.recipePublicationOrigin
    if (owner == null || origin == null) return null
    val client = owner.recipePublicationClient(origin)
    val revision = expertLocalRevision(state, profile)
    val link = readExpertStudioLink(context, uid, profile.id, revision)
    return if (client == null || link == null) {
        null
    } else {
        val job = client.state(link.slot, uid)
        val matches =
            job.canChangeVisibility && job.id == link.jobId && job.publicId == link.publicId
        val current = state.owner === owner && expertLocalRevision(state, profile) == revision
        ExpertStudioVisibility(uid, profile, revision, link, job.status == "hidden").takeIf {
            current &&
                matches
        }
    }
}

internal suspend fun updateExpertStudioVisibility(
    context: Context,
    state: NativeHostState,
    reviewed: ExpertStudioVisibility
): ExpertStudioVisibility {
    check(state.firestoreExpertVisibilityEnabled)
    val owner = checkNotNull(state.owner)
    val origin = checkNotNull(state.recipePublicationOrigin)
    val client = checkNotNull(owner.recipePublicationClient(origin))
    val latest = readFirestoreExpertStudioStatus(context, state, reviewed.uid, reviewed.profile)
    check(latest == reviewed && state.owner === owner)
    val link = reviewed.receipt
    val hidden = confirmExpertVisibilityChange(
        previousHidden = reviewed.hidden,
        stillCurrent = { state.owner === owner && owner.ownsExpertSlot(reviewed.uid) },
        update = { desired ->
            val current = client.state(link.slot, reviewed.uid)
            val previousStatus = if (reviewed.hidden) "hidden" else "published"
            check(current.id == link.jobId && current.publicId == link.publicId)
            check(current.status == previousStatus && state.owner === owner)
            val result = client.changePublicationVisibility(current, reviewed.uid)
            (result.status == "hidden").also { check(it == desired) }
        },
        refreshGuest = { state.guestExpertRevision += 1 }
    )
    return reviewed.copy(hidden = hidden)
}

/** Only a server-confirmed action owned by the still-current session may refresh the guest list. */
internal suspend fun confirmExpertVisibilityChange(
    previousHidden: Boolean,
    stillCurrent: () -> Boolean,
    update: suspend (hidden: Boolean) -> Boolean,
    refreshGuest: () -> Unit
): Boolean {
    check(stillCurrent())
    val hidden = update(!previousHidden)
    check(stillCurrent() && hidden != previousHidden)
    refreshGuest()
    return hidden
}

internal suspend fun <T> readExpertStudioUsingGate(
    enabled: Boolean,
    established: suspend () -> T?,
    direct: suspend () -> T?
): T? = if (enabled) direct() else established()
