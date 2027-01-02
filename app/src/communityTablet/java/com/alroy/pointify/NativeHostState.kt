package com.alroy.pointify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.SubmittedExpertSlot
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.ExpertDraftPublicationUi
import com.alroy.pointify.designer.ExpertRasterDraft

internal class NativeHostState(
    val store: StudioStore,
    val images: LocalImages,
    val expertShelf: ExpertCommunityShelf?,
    val recipePublicationOrigin: String?,
    val firestoreExpertVisibilityEnabled: Boolean = false,
    val firestoreExpertImagePagingEnabled: Boolean = false
) {
    val favorites = NativeCommunityFavorites(store, images)
    val bridge = NativeCommunityStudioBridge(store, images, expertShelf) { candidate = it }
    var owner by mutableStateOf<FirebaseCommunityHostSession?>(null)
    var controllers by mutableStateOf<CommunityHostControllers?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var pendingExpertRecipe by mutableStateOf<CommunityExpertRecipe?>(null)
    var lastExpertReceipt by mutableStateOf<NativeExpertReceipt?>(null)
    var expertShareOwner by mutableStateOf<String?>(null)
    var localShareSaveFailed by mutableStateOf(false)
    val studioShares = StudioBackgroundShares()
    private var designerShare by mutableStateOf<DesignerShare?>(null)

    fun setDesignerShare(
        request: CommunityExpertRecipe,
        session: FirebaseCommunityHostSession,
        uid: String?,
        profile: SavedPointer? = null,
        localFailure: Boolean = false
    ) {
        val draft = request.localSource ?: return
        if (uid != null && owner === session && session.expertSubmissionOwner() == uid) {
            designerShare = DesignerShare(draft, session, uid, profile, localFailure)
        }
    }

    fun cancelDesignerShare(request: CommunityExpertRecipe) {
        if (designerShare?.draft === request.localSource) designerShare = null
    }

    fun draftPublication(draft: ExpertRasterDraft): ExpertDraftPublicationUi? {
        val share = designerShare?.takeIf {
            it.draft === draft && owner === it.session &&
                it.session.expertSubmissionOwner() == it.uid
        } ?: return null
        val profile = share.profile
        val phase = profile?.let { studioShares.phase(share.uid, it) }
            ?: if (share.localFailure) StudioSharePhase.Retry else StudioSharePhase.Publishing
        return ExpertDraftPublicationUi(
            phase.label,
            profile,
            working = phase == StudioSharePhase.Publishing,
            published = phase == StudioSharePhase.Published,
            canRetry = phase == StudioSharePhase.Retry,
            retry = profile?.let { studioShares.retry(share.uid, it) }
        )
    }

    fun openExpertShare(candidate: CommunityExpertRecipe) {
        if (pendingExpertRecipe != null) return
        if (!candidate.publishRequested || candidate.animated ||
            candidate.localSource == null
        ) {
            return
        }
        expertShareOwner = owner?.expertSubmissionOwner()
        pendingExpertRecipe = candidate
    }
    var pendingVectorShare by mutableStateOf<NativeVectorShare?>(null)
    var libraryLinkRevision by mutableIntStateOf(0)
    var librarySurfaceVisible by mutableStateOf(false)
    fun retryPublication(profile: SavedPointer): (() -> Unit)? =
        owner?.expertSubmissionOwner()?.let { studioShares.retry(it, profile) }

    fun beginVectorShare(): (SavedPointer) -> Unit {
        val uid = owner?.expertSubmissionOwner()
        return { profile ->
            if (profile.canPublishFromStudio && pendingVectorShare == null) {
                pendingVectorShare = NativeVectorShare(profile, uid)
            }
        }
    }

    var guestExpertRevision by mutableIntStateOf(0)
    var failed by mutableStateOf(false)

    fun openGallery() {
        val session = owner ?: return
        if (session.deletionInProcess.value) return
        controllers = runCatching { session.openGallery(bridge) }.getOrNull()
        failed = controllers == null
    }

    fun clearGallery() {
        controllers = null
        candidate = null
        designerShare = null
        studioShares.cancel()
        failed = false
    }
}

private data class DesignerShare(
    val draft: ExpertRasterDraft,
    val session: FirebaseCommunityHostSession,
    val uid: String,
    val profile: SavedPointer?,
    val localFailure: Boolean
)

internal data class NativeVectorShare(val profile: SavedPointer, val uid: String?)

/** A single owner-approved submission, even if its numeric slot is later reused. */
internal class NativeExpertReceipt(
    val slot: SubmittedExpertSlot,
    val recipe: CommunityExpertRecipe? = null
) {
    private var id: String? = null

    fun pin(observedId: String): String {
        val pinned = id ?: observedId.also { id = it }
        require(observedId == pinned)
        return pinned
    }
}
