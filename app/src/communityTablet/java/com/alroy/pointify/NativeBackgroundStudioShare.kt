package com.alroy.pointify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.PublicationOutcome
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertLocalName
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
        scope, request.uid, request.profile,
        onRemoteCancel = { intent?.request() == true },
        finishRemoteCancel = {
            val upload = checkNotNull(intent)
            val publication = checkNotNull(confirmed)
            val uid = checkNotNull(request.uid)
            state.requireShareOwner(owner, uid)
            check(owner.shareOwnerGeneration(uid) == upload.generation)
            upload.recordReceipt(publication) &&
                checkNotNull(state.controllers).transfer.cancelConfirmedPublication(
                    publication, upload.generation
                )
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
            withContext(Dispatchers.IO) {
                markStudioPublicationPending(context, uid, request.profile.id)
            }
            state.requireShareOwner(owner, uid)
            beforeWrite()
        }
        state.requireShareOwner(owner, uid)
        if (published.incarnation != null) {
            confirmed = published
            savePublishedLibraryLink(context, uid, request.profile.id, source.id, published)
            state.libraryLinkRevision += 1
        }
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
        scope, uid, profile, onRemoteCancel = { intent?.request() == true }
    ) { beforeWrite ->
        val actor = checkNotNull(uid)
        val revision = expertLocalRevision(state, profile)
        if (readExpertStudioLink(context, actor, profile.id, revision) != null) {
            beforeWrite()
            error("Verify the existing Expert publication rather than creating a duplicate")
        }
        val upload = StudioUploadCancellation(
            context, actor, profile.id, revision, checkNotNull(owner.shareOwnerGeneration(actor))
        )
        intent = upload
        if (upload.hasUnresolvedCancel()) {
            beforeWrite()
            error("Verify the previous Expert cancellation before publishing again")
        }
        val confirmed =
            checkNotNull(publishStudioExpert(state, owner, request, actor, beforeWrite)) {
                "Verify the prior Expert publication before publishing again"
            }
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
    return confirmed?.let { ExpertStudioReceipt(slot.slot, it.jobId, it.publicId, it.digest) }
}

private fun NativeHostState.requireShareOwner(owner: FirebaseCommunityHostSession, uid: String) {
    check(this.owner === owner && !owner.deletionInProcess.value && owner.ownsExpertSlot(uid))
}

/** Durable user consent for this upload only; unknown receipts never authorize remote mutations. */
private class StudioUploadCancellation(
    context: Context, uid: String, localId: String, revision: String, val generation: Long
) {
    private val prefs =
        context.getSharedPreferences("owned_publication_links", Context.MODE_PRIVATE)
    private val key = "$uid:$localId:cancel-v1"
    private val sourceRevision = revision
    private val request = JSONObject()
        .put("attempt", UUID.randomUUID().toString())
        .put("revision", revision)
        .put("generation", generation)
        .toString()

    fun hasUnresolvedCancel(): Boolean {
        val value = prefs.getString(key, null) ?: return false
        return runCatching {
            val stored = JSONObject(value)
            stored.getLong("generation") == generation &&
                stored.getString("revision") == sourceRevision
        }.getOrDefault(true)
    }

    fun request(): Boolean = prefs.edit().putString(key, request).commit()

    fun recordReceipt(publication: PublicationOutcome.Published): Boolean {
        val incarnation = publication.incarnation ?: return false
        if (prefs.getString(key, null) != request) return false
        val bound = JSONObject(request).put("id", publication.id).put("incarnation", incarnation)
        return prefs.edit().putString(key, bound.toString()).commit()
    }
}
