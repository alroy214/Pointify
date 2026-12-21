package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun editorVectorCommunityState(
    state: NativeHostState,
    profile: SavedPointer,
    exactSavedDesign: Boolean
): StudioEditorCommunityState? {
    val owner = state.owner
    val uid = owner?.expertSubmissionOwner()
    return if (!profile.canPublishFromStudio || owner == null || uid == null) {
        null
    } else {
        val account by owner.account.state.collectAsState()
        if (account.busy) {
            StudioEditorCommunityState(R.string.studio_community_checking)
        } else {
            editableVectorCommunityState(state, profile, exactSavedDesign, owner, uid)
        }
    }
}

@Composable
private fun editableVectorCommunityState(
    state: NativeHostState,
    profile: SavedPointer,
    exactSavedDesign: Boolean,
    owner: FirebaseCommunityHostSession,
    uid: String
): StudioEditorCommunityState {
    val context = LocalContext.current
    val online = rememberValidatedNetwork(context)
    val own = state.controllers?.ownPublications
    var reload by remember(owner, uid, profile.id) { mutableIntStateOf(0) }
    val phase = state.studioShares.phase(uid, profile)
    val linkRevision = state.libraryLinkRevision
    val label by produceState<Int?>(
        null, owner, uid, own, profile, exactSavedDesign, online, reload, linkRevision, phase
    ) {
        value = null
        if (!online || own == null) {
            value = R.string.studio_community_status_unavailable
            return@produceState
        }
        value = try {
            val stored = withContext(Dispatchers.IO) {
                readStoredPublicationLink(context, uid, profile.id)
            }
            val found = (stored as? StoredPublicationLink.Known)?.let {
                own.readForLocalLink(it.link.id)
            }
            check(state.owner === owner && owner.ownsExpertSlot(uid))
            val source = state.bridge.reviewStudioVector(profile)
            vectorEditorPublication(stored, found, source?.id.orEmpty(), exactSavedDesign).label()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            R.string.studio_community_status_unavailable
        }
    }
    val current = label
    return when {
        phase == StudioSharePhase.Publishing ->
            StudioEditorCommunityState(R.string.library_community_publishing)
        current == null -> StudioEditorCommunityState(R.string.studio_community_checking)
        current == R.string.studio_community_not_published ->
            StudioEditorCommunityState(current, allowNew = true)
        else -> StudioEditorCommunityState(current, action = { reload++ })
    }
}

private fun VectorEditorPublication.label(): Int = when (this) {
    VectorEditorPublication.NotPublished -> R.string.studio_community_not_published
    VectorEditorPublication.Published -> R.string.library_community_published
    VectorEditorPublication.Hidden -> R.string.library_community_hidden
    VectorEditorPublication.PublishedWithLocalEdits ->
        R.string.studio_community_published_local_edits
    VectorEditorPublication.HiddenWithLocalEdits -> R.string.studio_community_hidden_local_edits
    VectorEditorPublication.NeedsVerification -> R.string.studio_community_not_verified
}
