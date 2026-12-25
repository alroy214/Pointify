package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.PublicationOutcome
import com.alroy.pointify.community.PublicationStatus
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.RegularReplacementResponse
import com.alroy.pointify.core.SavedPointer
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    val phase = state.studioShares.phase(uid, profile)
    val revision = state.libraryLinkRevision
    val unavailable = EditorVectorServerState(R.string.studio_community_status_unavailable)
    val (loaded, refresh) = rememberEditorStatusLookup(
        owner,
        uid,
        profile.id,
        online,
        unavailable,
        own,
        profile,
        exactSavedDesign,
        revision,
        phase
    ) {
        if (own == null) {
            unavailable
        } else {
            try {
                val stored = withContext(Dispatchers.IO) {
                    readStoredPublicationLink(context, uid, profile.id)
                }
                val known = (stored as? StoredPublicationLink.Known)?.link
                val found = known?.let { own.readForLocalLink(it.id) }
                check(state.owner === owner && owner.ownsExpertSlot(uid))
                val source = state.bridge.reviewStudioVector(profile)
                val current =
                    vectorEditorPublication(stored, found, source?.id.orEmpty(), exactSavedDesign)
                val approvedLink = known?.takeIf { exactSavedDesign }
                val target = if (approvedLink != null && found != null && source != null) {
                    updateTarget(owner, uid, approvedLink, found, current, source.id)
                } else {
                    null
                }
                val visibility = if (approvedLink != null && found != null && source != null) {
                    visibilityTarget(approvedLink, found, source.id)
                } else {
                    null
                }
                EditorVectorServerState(current.label(), target, visibility)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                EditorVectorServerState(R.string.studio_community_status_unavailable)
            }
        }
    }
    return editorVectorButton(state, profile, owner, uid, phase, loaded, refresh)
}

/** A status read belongs to the composed editor, not Activity resume or network return. */
@Composable
internal fun <T : Any> rememberEditorStatusLookup(
    owner: Any,
    uid: String,
    profileId: String,
    online: Boolean,
    unavailable: T,
    vararg identity: Any?,
    read: suspend () -> T
): Pair<T?, () -> Unit> {
    var reload by remember(owner, uid, profileId) { mutableIntStateOf(0) }
    var disconnected by remember(owner, uid, profileId) { mutableIntStateOf(0) }
    LaunchedEffect(owner, uid, profileId, online) {
        // Invalidate and cancel an old read on actual disconnect, without a request.
        // Restoration of connectivity does not turn into an automatic refresh.
        if (!online) disconnected++
    }
    val loaded by key(owner, uid, profileId, reload, disconnected, *identity) {
        produceState<T?>(null) {
            value = if (online) read() else unavailable
        }
    }
    val refresh: () -> Unit = { reload++ }
    return (if (online) loaded else unavailable) to refresh
}

private data class EditorReplacementTarget(
    val slot: Int,
    val link: LocalPublicationLink,
    val revision: String,
    val localSource: String
)

private data class EditorVectorServerState(
    val label: Int,
    val update: EditorReplacementTarget? = null,
    val visibility: EditorVisibilityTarget? = null
)

private data class EditorVisibilityTarget(
    val link: LocalPublicationLink,
    val revision: String,
    val localSource: String,
    val restore: Boolean
)

private fun visibilityTarget(
    link: LocalPublicationLink,
    row: OwnPublication,
    source: String
): EditorVisibilityTarget? {
    val revision = row.sourceRevision
    val status = link.statusOf(row, link.revision)
    val eligible = status == PublicationStatus.PUBLISHED ||
        (status == PublicationStatus.HIDDEN && row.canRestore)
    return if (revision != null && eligible && row.thumbnail != null) {
        EditorVisibilityTarget(link, revision, source, status == PublicationStatus.HIDDEN)
    } else {
        null
    }
}

private suspend fun updateEditorVisibility(
    state: NativeHostState,
    profile: SavedPointer,
    owner: FirebaseCommunityHostSession,
    uid: String,
    target: EditorVisibilityTarget
): Int {
    check(state.owner === owner && owner.ownsExpertSlot(uid))
    val source = checkNotNull(state.bridge.reviewStudioVector(profile))
    check(source.id == target.localSource)
    val generation = checkNotNull(owner.shareOwnerGeneration(uid))
    val own = checkNotNull(state.controllers?.ownPublications)
    val row = own.changeExactLocalVisibility(
        target.link.id,
        target.link.incarnation,
        generation,
        target.revision,
        target.restore
    )
    check(state.owner === owner && owner.shareOwnerGeneration(uid) == generation)
    state.libraryLinkRevision++
    state.controllers?.gallery?.refresh()
    return vectorEditorPublication(
        StoredPublicationLink.Known(target.link),
        row,
        source.id,
        true
    ).label()
}

private suspend fun updateTarget(
    owner: FirebaseCommunityHostSession,
    uid: String,
    link: LocalPublicationLink,
    row: OwnPublication,
    status: VectorEditorPublication,
    source: String
): EditorReplacementTarget? {
    val previous = row.sourceRevision?.takeIf {
        status == VectorEditorPublication.PublishedWithLocalEdits &&
            row.status == PublicationStatus.PUBLISHED
    } ?: return null
    val checked = owner.regularReplacementClient(
        uid
    )?.regularReplacementRevision(row.slot, link.incarnation, uid)
    return if (checked != null && Instant.parse(checked) == Instant.parse(previous)) {
        EditorReplacementTarget(row.slot, link, checked, source)
    } else {
        null
    }
}

private class EditorMutationState {
    var busy by mutableStateOf(false)
        private set
    private var feedback by mutableStateOf<Pair<SavedPointer, Int>?>(null)

    fun feedbackFor(profile: SavedPointer): Int? = feedback?.takeIf { it.first == profile }?.second

    fun clear() {
        feedback = null
    }

    fun run(scope: CoroutineScope, profile: SavedPointer, mutate: suspend () -> Int) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                feedback = profile to mutate()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                feedback = profile to R.string.studio_community_status_unavailable
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun editorVectorButton(
    state: NativeHostState,
    profile: SavedPointer,
    owner: FirebaseCommunityHostSession,
    uid: String,
    phase: StudioSharePhase?,
    loaded: EditorVectorServerState?,
    refresh: () -> Unit
): StudioEditorCommunityState {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val target = loaded?.update
    val visibility = loaded?.visibility
    val mutation = remember(owner, uid, profile.id) { EditorMutationState() }
    val feedback = mutation.feedbackFor(profile)
    val send: () -> Unit = {
        if (target != null) {
            mutation.run(scope, profile) {
                replaceEditorVector(context, state, profile, owner, uid, target).also { refresh() }
            }
        }
    }
    val changeVisibility: () -> Unit = {
        if (visibility != null) {
            mutation.run(scope, profile) {
                updateEditorVisibility(state, profile, owner, uid, visibility).also { refresh() }
            }
        }
    }
    val readStatus: () -> Unit = {
        mutation.clear()
        refresh()
    }
    return vectorEditorActionState(
        feedback,
        mutation.busy || phase == StudioSharePhase.Publishing,
        loaded,
        EditorActionHandlers(send, changeVisibility, readStatus)
    )
}

private data class EditorActionHandlers(
    val send: () -> Unit,
    val changeVisibility: () -> Unit,
    val readStatus: () -> Unit
)

private fun vectorEditorActionState(
    feedback: Int?,
    busy: Boolean,
    loaded: EditorVectorServerState?,
    handlers: EditorActionHandlers
): StudioEditorCommunityState {
    val current = feedback ?: loaded?.label
    val ready = feedback == null || feedback == loaded?.label
    val target = loaded?.update
    val visibility = loaded?.visibility
    val visibilityLabel = if (visibility?.restore == true) {
        R.string.studio_community_restore_action
    } else {
        R.string.studio_community_hide_action
    }
    val visibilityReady = visibility != null && ready
    return when {
        busy ->
            StudioEditorCommunityState(R.string.library_community_publishing)
        current == null -> StudioEditorCommunityState(R.string.studio_community_checking)
        current == R.string.studio_community_not_on_server ->
            StudioEditorCommunityState(current, allowNew = true)
        target != null && ready -> StudioEditorCommunityState(
            current,
            action = handlers.send,
            actionLabel = R.string.studio_community_update_action,
            secondaryAction = handlers.changeVisibility.takeIf { visibilityReady },
            secondaryActionLabel = visibilityLabel.takeIf { visibilityReady }
        )
        visibilityReady -> StudioEditorCommunityState(
            current,
            action = handlers.changeVisibility,
            actionLabel = visibilityLabel
        )
        else -> StudioEditorCommunityState(
            current,
            action = handlers.readStatus,
            actionLabel = R.string.studio_community_check_status
        )
    }
}

private suspend fun replaceEditorVector(
    context: android.content.Context,
    state: NativeHostState,
    profile: SavedPointer,
    owner: FirebaseCommunityHostSession,
    uid: String,
    target: EditorReplacementTarget
): Int {
    check(state.owner === owner && owner.ownsExpertSlot(uid))
    val source = checkNotNull(state.bridge.reviewStudioVector(profile))
    check(source.id == target.localSource)
    val vector = state.bridge.resolveReviewedSource(source.id)
    check(!vector.hasCustomImage && vector.expertMedia == null)
    val request = MessageDigest.getInstance("SHA-256")
        .digest(
            (
                "pointify-editor-regular-update-v1\\n" + target.link.id + "\\n" + target.revision +
                    "\\n" + source.id
                ).encodeToByteArray()
        ).joinToString("") { "%02x".format(it) }
    val status = checkNotNull(owner.regularReplacementClient(uid)).replaceRegularPointer(
        target.slot,
        target.link.incarnation,
        target.revision,
        request,
        vector.pointer,
        uid
    )
    check(state.owner === owner && owner.ownsExpertSlot(uid))
    if (status in
        setOf(RegularReplacementResponse.Updated, RegularReplacementResponse.GalleryPending)
    ) {
        savePublishedLibraryLink(
            context,
            uid,
            profile.id,
            source.id,
            PublicationOutcome.Published(target.link.id, target.link.incarnation)
        )
        state.libraryLinkRevision++
        state.controllers?.ownPublications?.publicationsChanged()
        state.controllers?.gallery?.refresh()
    }
    return when (status) {
        RegularReplacementResponse.Updated -> R.string.library_community_published
        RegularReplacementResponse.GalleryPending -> R.string.studio_community_update_pending
        RegularReplacementResponse.Conflict -> R.string.studio_community_update_conflict
        RegularReplacementResponse.Retry, RegularReplacementResponse.Unavailable ->
            R.string.studio_community_status_unavailable
    }
}

private fun VectorEditorPublication.label(): Int = when (this) {
    VectorEditorPublication.NotPublished -> R.string.studio_community_not_on_server
    VectorEditorPublication.Published -> R.string.library_community_published
    VectorEditorPublication.Hidden -> R.string.library_community_hidden
    VectorEditorPublication.PublishedWithLocalEdits ->
        R.string.studio_community_published_local_edits
    VectorEditorPublication.HiddenWithLocalEdits -> R.string.studio_community_hidden_local_edits
    VectorEditorPublication.NeedsVerification -> R.string.studio_community_not_verified
}
