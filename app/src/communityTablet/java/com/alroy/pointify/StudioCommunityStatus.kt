package com.alroy.pointify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.PublicationStatus
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberExactExpertStudioReceipt(
    state: NativeHostState,
    profile: SavedPointer
): Boolean {
    val context = LocalContext.current
    val owner = state.owner
    val uid = owner?.expertSubmissionOwner()
    if (profile.design.imageId == null || owner == null || uid == null) return false
    val valid by key(owner, uid, profile, state.studioShares.phase(uid, profile)) {
        produceState(false) {
            value = try {
                val revision = expertLocalRevision(state, profile)
                withContext(Dispatchers.IO) {
                    readExpertStudioLink(context, uid, profile.id, revision) != null
                } && state.owner === owner && owner.ownsExpertSlot(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }
    return valid
}

@Composable
internal fun editorExpertCommunityState(
    state: NativeHostState,
    profile: SavedPointer,
    exactSavedDesign: Boolean
): StudioEditorCommunityState? {
    if (!exactSavedDesign || !state.firestoreExpertVisibilityEnabled ||
        !rememberExactExpertStudioReceipt(state, profile)
    ) return null
    val owner = state.owner ?: return null
    val uid = owner.expertSubmissionOwner() ?: return null
    return ExpertEditorVisibilityState(state, profile, owner, uid)
}

@Composable
private fun ExpertEditorVisibilityState(
    state: NativeHostState,
    profile: SavedPointer,
    owner: FirebaseCommunityHostSession,
    uid: String
): StudioEditorCommunityState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val online = rememberValidatedNetwork(context)
    val phase = state.studioShares.phase(uid, profile)
    var reload by remember(owner, uid, profile) { mutableStateOf(0) }
    var busy by remember(owner, uid, profile) { mutableStateOf(false) }
    val result by produceState<StudioStatusCheck?>(null, owner, uid, profile, online, reload, phase) {
        value = null
        value = if (!online) {
            StudioStatusCheck(R.string.studio_community_status_unavailable)
        } else {
            try {
                val reviewed = readFirestoreExpertStudioStatus(context, state, uid, profile)
                reviewed?.let { StudioStatusCheck(it.label, it) }
                    ?: StudioStatusCheck(R.string.studio_community_not_verified)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                StudioStatusCheck(R.string.studio_community_status_unavailable)
            }
        }
    }
    if (busy || phase == StudioSharePhase.Publishing) {
        return StudioEditorCommunityState(R.string.studio_community_checking)
    }
    val checked = result ?: return StudioEditorCommunityState(R.string.studio_community_checking)
    val reviewed = checked.expert ?: return StudioEditorCommunityState(checked.label, action = { reload++ })
    return StudioEditorCommunityState(
        checked.label,
        action = {
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        updateExpertStudioVisibility(context, state, reviewed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The next authenticated read decides the status; never guess success.
                    } finally {
                        reload++
                        busy = false
                    }
                }
            }
        },
        actionLabel = if (reviewed.hidden) {
            R.string.studio_community_restore_action
        } else {
            R.string.studio_community_hide_action
        }
    )
}

@Composable
internal fun StudioCommunityStatus(
    state: NativeHostState,
    profile: SavedPointer,
    hasExpertReceipt: Boolean
) {
    val uid = state.owner?.expertSubmissionOwner() ?: return
    val pending = rememberPendingStudioCancellation(state, profile)
    val review = LocalEditorCommunityIconContext.current.reviewExpert
    val hasExpertAction = hasExpertReceipt || pending || review != null
    if (!canRequestStudioStatus(state, profile, hasExpertAction, uid)) return
    key(state.owner, uid, profile) { StudioCommunityStatusControl(state, profile, uid) }
}

private fun canRequestStudioStatus(
    state: NativeHostState,
    profile: SavedPointer,
    hasExpertReceipt: Boolean,
    uid: String
): Boolean {
    val expertAvailable = state.firestoreExpertVisibilityEnabled ||
        state.recipePublicationOrigin != null
    val alreadyStarted = state.studioShares.phase(uid, profile) != null
    return profile.canPublishFromStudio || (expertAvailable && (hasExpertReceipt || alreadyStarted))
}

@Composable
private fun StudioCommunityStatusControl(
    state: NativeHostState,
    profile: SavedPointer,
    uid: String
) {
    val context = LocalContext.current
    val owner = state.owner
    val scope = rememberCoroutineScope()
    val owned = state.controllers?.ownPublications
    val ownedState = owned?.state?.collectAsState()?.value
    var checking by remember(owner, uid, profile, owned, ownedState) { mutableStateOf(false) }
    var checked by remember(owner, uid, profile, owned, ownedState) {
        mutableStateOf<StudioStatusCheck?>(null)
    }
    var unavailable by remember(owner, uid, profile, owned, ownedState) { mutableStateOf(false) }
    val active = state.studioShares.phase(uid, profile)
    val community = LocalEditorCommunityIconContext.current
    val shared = community.exactAction
    val label = if (active != StudioSharePhase.Publishing && shared != null &&
        profile.design.imageId != null
    ) {
        shared.label
    } else {
        studioStatusLabel(active, checking, unavailable, checked?.label, community.label)
    }
    val readStatus: () -> Unit = {
        if (!checking) {
            checking = true
            checked = null
            unavailable = false
            scope.launch {
                try {
                    checked = readStudioStatus(context, state, uid, profile)
                        ?: StudioStatusCheck(R.string.studio_community_not_verified)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unavailable = true
                } finally {
                    checking = false
                }
            }
        }
    }
    val reviewed = checked?.expert
    if (active == StudioSharePhase.Publishing) {
        val cancel = activeShareCancellation(state, owner, uid, profile)
        CommunityPublicationIcon(label, R.string.ui_cancel, cancel)
    } else if (shared == null && !checking && reviewed != null) {
        key(state.owner, reviewed.uid, reviewed.profile) {
            ExpertEditAction(state, reviewed, label) { changed ->
                checked = changed?.let { StudioStatusCheck(it.label, it) }
                unavailable = changed == null
            }
        }
    } else {
        EditorCommunityStatusAction(label, community, readStatus)
    }
}

private fun studioStatusLabel(
    phase: StudioSharePhase?,
    checking: Boolean,
    unavailable: Boolean,
    checkedLabel: Int?,
    fallback: Int?
): Int = when {
    phase == StudioSharePhase.Publishing -> phase.label
    checking -> R.string.studio_community_checking
    unavailable -> R.string.studio_community_status_unavailable
    else -> checkedLabel ?: phase?.label ?: fallback ?: R.string.studio_community_status
}

private fun activeShareCancellation(
    state: NativeHostState,
    owner: FirebaseCommunityHostSession?,
    uid: String,
    profile: SavedPointer
): (() -> Unit)? {
    val cancel = state.studioShares.cancelBeforeWrite(uid, profile) ?: return null
    return { if (state.owner === owner && owner?.ownsExpertSlot(uid) == true) cancel() }
}

@Composable
private fun EditorCommunityStatusAction(
    label: Int,
    community: EditorCommunityIconContext,
    readStatus: () -> Unit
) {
    val publish = community.publish.takeIf { label == R.string.studio_community_not_on_server }
    val explicit = community.exactAction?.takeIf {
        it.label == label && it.actionLabel != null && it.action != null
    }
    val review = community.reviewExpert.takeIf { label == R.string.studio_community_status }
    when {
        publish != null -> CommunityPublicationIcon(
            label,
            R.string.studio_community_publish_action,
            publish
        )
        explicit != null -> ConfirmedCommunityActionIcon(
            label,
            requireNotNull(explicit.actionLabel),
            explicit.action
        )
        review != null -> CommunityPublicationIcon(
            label,
            R.string.library_community_publish,
            review
        )
        else -> CommunityPublicationIcon(label, readStatus)
    }
}

private data class StudioStatusCheck(val label: Int, val expert: ExpertStudioVisibility? = null)

@Composable
private fun ExpertEditAction(
    state: NativeHostState,
    reviewed: ExpertStudioVisibility,
    label: Int,
    onChange: (ExpertStudioVisibility?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(reviewed) { mutableStateOf(false) }
    val actionLabel = if (reviewed.hidden) {
        R.string.studio_community_restore_action
    } else {
        R.string.studio_community_hide_action
    }
    val update: () -> Unit = {
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    onChange(updateExpertStudioVisibility(context, state, reviewed))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    onChange(null)
                } finally {
                    busy = false
                }
            }
        }
    }
    ConfirmedCommunityActionIcon(label, actionLabel, update.takeUnless { busy })
}

@Composable
internal fun ConfirmedCommunityActionIcon(label: Int, actionLabel: Int, action: (() -> Unit)?) {
    var confirm by remember(label, actionLabel) { mutableStateOf(false) }
    CommunityPublicationIcon(label, actionLabel, action?.let { { confirm = true } })
    if (confirm && action != null) {
        CommunityEditorConfirmDialog(actionLabel, onDismiss = { confirm = false }, onConfirm = {
            confirm = false
            action()
        })
    }
}

private suspend fun readStudioStatus(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer
): StudioStatusCheck? {
    val link = withContext(Dispatchers.IO) {
        readLinks(context, uid, listOf(profile), state.bridge)[profile.id]
    }
    return if (link != null) {
        finishPersistedRegularCancellation(context, state, uid, profile, link)
        readLinkedStudioStatus(state, uid, profile, link)?.let { StudioStatusCheck(it) }
    } else if (profile.canPublishFromStudio) {
        // A missing local link is not an authoritative absence from the server.
        null
    } else {
        readExpertStudioUsingGate(
            enabled = state.firestoreExpertVisibilityEnabled,
            established = {
                readExpertStudioStatus(context, state, uid, profile)?.let { StudioStatusCheck(it) }
            },
            direct = {
                readFirestoreExpertStudioStatus(context, state, uid, profile)?.let {
                    StudioStatusCheck(it.label, it)
                }
            }
        )
    }
}

private suspend fun readLinkedStudioStatus(
    state: NativeHostState,
    uid: String,
    profile: SavedPointer,
    link: LocalPublicationLink
): Int? {
    val owner = state.owner
    val publications = state.controllers?.ownPublications ?: return null
    val row = publications.readForLocalLink(link.id)
    return when {
        state.owner !== owner || owner?.ownsExpertSlot(uid) != true -> null
        row == null -> R.string.studio_community_not_on_server
        else -> when (link.statusOf(row, state.bridge.reviewStudioVector(profile)?.id.orEmpty())) {
            PublicationStatus.DRAFT -> R.string.studio_community_on_server
            PublicationStatus.PUBLISHED -> R.string.library_community_published
            PublicationStatus.HIDDEN -> R.string.library_community_hidden
            null -> null
        }
    }
}
