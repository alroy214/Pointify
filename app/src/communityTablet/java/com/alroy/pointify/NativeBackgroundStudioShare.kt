package com.alroy.pointify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertLocalName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    state.studioShares.start(scope, request.uid, request.profile) { beforeWrite ->
        val uid = checkNotNull(request.uid)
        state.requireShareOwner(owner, uid)
        val source = checkNotNull(state.bridge.reviewStudioVector(request.profile))
        if (hasStoredPublicationLink(context, uid, request.profile.id)) {
            beforeWrite()
            error("Verify the existing publication rather than creating a duplicate")
        }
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
    state.studioShares.start(scope, uid, profile) { beforeWrite ->
        val actor = checkNotNull(uid)
        val revision = expertLocalRevision(state, profile)
        if (readExpertStudioLink(context, actor, profile.id, revision) != null) {
            beforeWrite()
            error("Verify the existing Expert publication rather than creating a duplicate")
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
