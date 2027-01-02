package com.alroy.pointify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.PublicationOutcome
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertLocalName
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun MountBackgroundStudioShares(
    state: NativeHostState,
    owner: FirebaseCommunityHostSession
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val vector = state.pendingVectorShare
    val expert = state.pendingExpertRecipe
    LaunchedEffect(state, owner, vector) {
        if (vector != null) {
            state.pendingVectorShare = null
            startVectorShare(scope, context, state, owner, vector)
        }
    }
    if (expert != null && expert.publishRequested) {
        val uid = state.expertShareOwner
        ExpertStudioNameDialog(
            request = expert,
            onCancel = {
                if (state.pendingExpertRecipe ===
                    expert
                ) {
                    state.pendingExpertRecipe = null
                }
            }
        ) { name, onLocalComplete ->
            scope.launch {
                try {
                    prepareExpertShare(scope, context, state, owner, expert, uid, name)
                } finally {
                    onLocalComplete()
                }
            }
        }
    }
}

private fun startVectorShare(
    scope: CoroutineScope,
    context: Context,
    state: NativeHostState,
    owner: FirebaseCommunityHostSession,
    request: NativeVectorShare
) {
    var intent: StudioUploadCancellation? = null
    var confirmed: PublicationOutcome.Published? = null
    state.studioShares.start(
        scope,
        request.uid,
        request.profile,
        onRemoteCancel = {
            val upload = intent
            upload != null && upload.request() && confirmed?.let(upload::recordReceipt) != false
        },
        finishRemoteCancel = {
            val upload = checkNotNull(intent)
            val publication = checkNotNull(confirmed)
            val uid = checkNotNull(request.uid)
            state.requireShareOwner(owner, uid)
            check(owner.shareOwnerGeneration(uid) == upload.generation)
            upload.recordReceipt(publication) && upload.claimRemoval(publication) &&
                checkNotNull(state.controllers).transfer.cancelConfirmedPublication(
                    publication,
                    upload.generation
                ).also { hidden -> if (hidden) upload.complete(publication) }
        }
    ) { beforeWrite ->
        val uid = checkNotNull(request.uid)
        state.requireShareOwner(owner, uid)
        val source = checkNotNull(state.bridge.reviewStudioVector(request.profile))
        if (hasStoredPublicationLink(context, uid, request.profile.id)) {
            beforeWrite()
            error("Verify the existing publication rather than creating a duplicate")
        }
        val generation = checkNotNull(owner.shareOwnerGeneration(uid))
        intent = StudioUploadCancellation(context, uid, request.profile.id, source.id, generation)
        val transfer = checkNotNull(state.controllers).transfer
        val published = transfer.publishExplicitOwnedShape(source) {
            state.requireShareOwner(owner, uid)
            check(!hasStoredPublicationLink(context, uid, request.profile.id))
            beforeWrite()
            withContext(Dispatchers.IO) {
                markStudioPublicationPending(context, uid, request.profile.id)
            }
            state.requireShareOwner(owner, uid)
        }
        state.requireShareOwner(owner, uid)
        check(owner.shareOwnerGeneration(uid) == generation)
        checkNotNull(published.incarnation) { "Verify the exact publication receipt" }
        confirmed = published
        savePublishedLibraryLink(context, uid, request.profile.id, source.id, published)
        state.libraryLinkRevision += 1
    }
}

private suspend fun prepareExpertShare(
    scope: CoroutineScope,
    context: Context,
    state: NativeHostState,
    owner: FirebaseCommunityHostSession,
    request: CommunityExpertRecipe,
    uid: String?,
    localName: ExpertLocalName
) {
    state.setDesignerShare(request, owner, uid)
    val profile = try {
        state.bridge.saveOwnExpertRecipe(request, localName)
    } catch (e: CancellationException) {
        state.cancelDesignerShare(request)
        throw e
    } catch (_: Exception) {
        state.setDesignerShare(request, owner, uid, localFailure = true)
        state.localShareSaveFailed = true
        return
    } finally {
        if (state.pendingExpertRecipe === request) state.pendingExpertRecipe = null
    }
    state.localShareSaveFailed = false
    state.setDesignerShare(request, owner, uid, profile)
    var intent: StudioUploadCancellation? = null
    state.studioShares.start(
        scope,
        uid,
        profile,
        onRemoteCancel = { intent?.request() == true }
    ) { beforeWrite ->
        val actor = checkNotNull(uid)
        val revision = expertLocalRevision(state, profile)
        if (readExpertStudioLink(context, actor, profile.id, revision) != null) {
            beforeWrite()
            error("Verify the existing Expert publication rather than creating a duplicate")
        }
        val upload = StudioUploadCancellation(
            context,
            actor,
            profile.id,
            revision,
            checkNotNull(owner.shareOwnerGeneration(actor))
        )
        intent = upload
        if (upload.hasUnresolvedCancel()) {
            beforeWrite()
            error("Verify the previous Expert cancellation before publishing again")
        }
        val confirmed = publishStudioExpert(state, owner, request, actor) {
            beforeWrite()
            reserveExpertStudioPublication(
                context,
                actor,
                profile.id,
                revision,
                upload.generation
            )
        }
        checkNotNull(confirmed) { "Verify the prior Expert publication before publishing again" }
        state.requireShareOwner(owner, actor)
        saveExpertStudioLink(context, actor, profile.id, revision, confirmed)
    }
}

private suspend fun publishStudioExpert(
    state: NativeHostState,
    owner: FirebaseCommunityHostSession,
    request: CommunityExpertRecipe,
    uid: String,
    beforeWrite: () -> Unit
): ExpertStudioReceipt? {
    state.requireShareOwner(owner, uid)
    val origin = checkNotNull(state.recipePublicationOrigin)
    val client = checkNotNull(owner.recipePublicationClient(origin))
    val local = checkNotNull(request.localSource).previewBytes()
    beforeWrite()
    val slot = owner.submitExpertRecipe(
        ExpertRecipeSubmission(request.recipe.tokens(), request.recipe.seed, animated = false),
        expectedOwner = uid
    )
    state.requireShareOwner(owner, uid)
    val receipt = NativeExpertReceipt(slot, request).also { state.lastExpertReceipt = it }
    val confirmed = publishExactExpertReceipt(client, receipt, local)
    state.guestExpertRevision += 1
    if (confirmed != null) {
        state.requireShareOwner(owner, uid)
        state.controllers?.ownPublications?.publicationsChanged()
    }
    return confirmed?.let { ExpertStudioReceipt(slot.slot, it.jobId, it.publicId, it.digest) }
}

private fun NativeHostState.requireShareOwner(owner: FirebaseCommunityHostSession, uid: String) {
    check(this.owner === owner && !owner.deletionInProcess.value && owner.ownsExpertSlot(uid))
}

/** Durable owner/source-specific consent; only a verified receipt may authorize removal. */
internal class StudioUploadCancellation(
    context: Context,
    uid: String,
    localId: String,
    private val revision: String,
    val generation: Long
) {
    private val prefs =
        context.getSharedPreferences("owned_publication_links", Context.MODE_PRIVATE)
    private val revisionKey = MessageDigest.getInstance("SHA-256")
        .digest(revision.encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    internal val key = "$uid:$localId:cancel-v1:$generation:$revisionKey"
    private val attempt = UUID.randomUUID().toString()

    fun hasUnresolvedCancel(): Boolean = synchronized(lock) {
        val value = prefs.getString(key, null) ?: return@synchronized false
        runCatching { JSONObject(value).getString("state") != "done" }.getOrDefault(true)
    }

    fun request(): Boolean = runCatching {
        synchronized(lock) {
            if (prefs.getString(key, null) != null) return@synchronized false
            val row = JSONObject().put("attempt", attempt).put("revision", revision)
                .put("generation", generation).put("state", "requested")
            store(row)
        }
    }.getOrDefault(false)

    fun recordReceipt(publication: PublicationOutcome.Published): Boolean = synchronized(lock) {
        val incarnation = publication.incarnation
        val row = read()
        when {
            incarnation == null || row == null || row.optString("attempt") != attempt -> false
            !matches(row) -> false
            row.optString("state") == "confirmed" -> matchesReceipt(row, publication)
            row.optString("state") != "requested" -> false
            else -> store(
                row.put("id", publication.id)
                    .put("incarnation", incarnation).put("state", "confirmed")
            )
        }
    }

    /** Mark the dispatch before sending. A crash or lost ACK afterwards allows reads only. */
    fun claimRemoval(
        publication: PublicationOutcome.Published,
        requireCurrentAttempt: Boolean = true
    ): Boolean = synchronized(lock) {
        val row = read() ?: return@synchronized false
        val current = !requireCurrentAttempt || row.optString("attempt") == attempt
        if (!current || !matchesReceipt(row, publication) ||
            row.optString("state") != "confirmed"
        ) {
            return@synchronized false
        }
        store(row.put("state", "dispatching"))
    }

    fun complete(publication: PublicationOutcome.Published) {
        synchronized(lock) {
            val row = read()
            if (row != null && matchesReceipt(row, publication) &&
                row.optString("state") == "dispatching"
            ) {
                store(row.put("state", "done"))
            }
        }
    }

    private fun read(): JSONObject? = prefs.getString(key, null)?.let {
        runCatching { JSONObject(it) }.getOrNull()
    }

    private fun matches(row: JSONObject): Boolean =
        row.optLong("generation", -1) == generation && row.optString("revision") == revision

    private fun matchesReceipt(
        row: JSONObject,
        publication: PublicationOutcome.Published
    ): Boolean {
        val incarnation = publication.incarnation ?: return false
        return matches(row) && row.optString("id") == publication.id &&
            row.optString("incarnation") == incarnation
    }

    private fun store(row: JSONObject): Boolean =
        prefs.edit().putString(key, row.toString()).commit()

    private companion object {
        val lock = Any()
    }
}

/** Complete a persisted, acknowledged intent before first dispatch; otherwise read status. */
internal suspend fun finishPersistedRegularCancellation(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer,
    link: LocalPublicationLink
) {
    val owner = state.owner ?: return
    val generation = owner.shareOwnerGeneration(uid) ?: return
    if (state.bridge.reviewStudioVector(profile)?.id == link.revision) {
        val intent = StudioUploadCancellation(context, uid, profile.id, link.revision, generation)
        val publication = PublicationOutcome.Published(link.id, link.incarnation)
        if (intent.claimRemoval(publication, requireCurrentAttempt = false)) {
            state.requireShareOwner(owner, uid)
            check(owner.shareOwnerGeneration(uid) == generation)
            val hidden = checkNotNull(state.controllers).transfer
                .cancelConfirmedPublication(publication, generation)
            if (hidden) intent.complete(publication)
        }
    }
}

@Composable
internal fun rememberPendingStudioCancellation(
    state: NativeHostState,
    profile: SavedPointer
): Boolean {
    val context = LocalContext.current
    val owner = state.owner
    val identity = owner?.let { actor ->
        actor.expertSubmissionOwner()?.let { uid ->
            actor.shareOwnerGeneration(uid)?.let { generation -> uid to generation }
        }
    }
    if (profile.design.imageId == null || identity == null) return false
    val (uid, generation) = identity
    val pending by key(owner, uid, generation, profile) {
        produceState(false) {
            value = try {
                val revision = expertLocalRevision(state, profile)
                StudioUploadCancellation(context, uid, profile.id, revision, generation)
                    .hasUnresolvedCancel() && state.owner === owner &&
                    owner?.shareOwnerGeneration(uid) == generation
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }
    return pending
}
