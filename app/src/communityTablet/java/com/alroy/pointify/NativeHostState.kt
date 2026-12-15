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

internal class NativeHostState(
    val store: StudioStore,
    val images: LocalImages,
    val expertShelf: ExpertCommunityShelf?,
    val recipePublicationOrigin: String?
) {
    val favorites = NativeCommunityFavorites(store, images)
    val bridge = NativeCommunityStudioBridge(store, images, expertShelf) { candidate = it }
    var owner by mutableStateOf<FirebaseCommunityHostSession?>(null)
    var controllers by mutableStateOf<CommunityHostControllers?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var pendingExpertRecipe by mutableStateOf<CommunityExpertRecipe?>(null)
    var lastExpertReceipt by mutableStateOf<NativeExpertReceipt?>(null)
    var expertShareOwner by mutableStateOf<String?>(null)
    var expertShareStartPending by mutableStateOf(false)

    fun openExpertShare(candidate: CommunityExpertRecipe) {
        if (!candidate.publishRequested || candidate.animated ||
            candidate.localSource == null
        ) {
            return
        }
        expertShareOwner = owner?.expertSubmissionOwner()
        expertShareStartPending = expertShareOwner != null
        pendingExpertRecipe = candidate
    }
    var pendingVectorShare by mutableStateOf<NativeVectorShare?>(null)
    var activeVectorShare by mutableStateOf<NativeVectorShare?>(null)
    var libraryLinkRevision by mutableIntStateOf(0)
    val attemptedVectorShares = mutableSetOf<NativeVectorShareKey>()
    val publishedVectorShares = mutableSetOf<NativeVectorShareKey>()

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
        activeVectorShare = null
        failed = false
    }
}

internal class NativeVectorShare(val profile: SavedPointer, val uid: String?) {
    var started by mutableStateOf(false)
}

internal data class NativeVectorShareKey(val uid: String, val sourceId: String)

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
