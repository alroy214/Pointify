package com.alroy.pointify

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.PublicationStatus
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
    val valid by key(owner, uid, profile) {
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
internal fun StudioCommunityStatus(
    state: NativeHostState,
    profile: SavedPointer,
    hasExpertReceipt: Boolean
) {
    val uid = state.owner?.expertSubmissionOwner() ?: return
    if (!canRequestStudioStatus(state, profile, hasExpertReceipt)) return
    StudioCommunityStatusControl(state, profile, uid)
}

private fun canRequestStudioStatus(
    state: NativeHostState,
    profile: SavedPointer,
    hasExpertReceipt: Boolean
): Boolean {
    val direct = state.firestoreExpertVisibilityEnabled
    val established = state.recipePublicationOrigin != null
    return profile.canPublishFromStudio || (hasExpertReceipt && (direct || established))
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
    val label = when {
        checking -> R.string.studio_community_checking
        active == StudioSharePhase.Publishing -> R.string.library_community_publishing
        checked != null -> checked?.label ?: R.string.studio_community_status
        else -> R.string.studio_community_status
    }
    val issue = statusIssue(state.localShareSaveFailed, unavailable, active)
    Column {
        TextButton(
            enabled = !checking,
            modifier = Modifier.testTag("studio-community-status"),
            onClick = {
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
                        checked = null
                        unavailable = true
                    } finally {
                        checking = false
                    }
                }
            }
        ) { Text(stringResource(label)) }
        StudioExpertVisibilityButton(state, checked?.expert) { changed ->
            checked = changed?.let { StudioStatusCheck(it.label, it) }
            unavailable = false
        }
        issue?.let { Text(stringResource(it), style = MaterialTheme.typography.labelSmall) }
    }
}

private data class StudioStatusCheck(val label: Int, val expert: ExpertStudioVisibility? = null)

@Composable
private fun StudioExpertVisibilityButton(
    state: NativeHostState,
    reviewed: ExpertStudioVisibility?,
    onChange: (ExpertStudioVisibility?) -> Unit
) {
    if (reviewed != null) {
        key(state.owner, reviewed.uid, reviewed.profile) {
            ExpertEditAction(state, reviewed, onChange)
        }
    }
}

@Composable
private fun ExpertEditAction(
    state: NativeHostState,
    reviewed: ExpertStudioVisibility,
    onChange: (ExpertStudioVisibility?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(reviewed) { mutableStateOf(false) }
    val actionLabel = if (reviewed.hidden) {
        R.string.expert_individual_republish
    } else {
        R.string.expert_individual_hide
    }
    TextButton(
        enabled = !busy,
        modifier = Modifier.testTag("studio-expert-visibility"),
        onClick = {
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
    ) { Text(stringResource(actionLabel)) }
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
        readLinkedStudioStatus(state, uid, profile, link)?.let { StudioStatusCheck(it) }
    } else if (profile.canPublishFromStudio) {
        val reviewed = state.bridge.reviewStudioVector(profile) ?: return null
        if (reviewed.id.isEmpty()) {
            null
        } else {
            StudioStatusCheck(R.string.studio_community_not_published)
        }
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
    val row = state.controllers?.ownPublications?.readForLocalLink(link.id)
    val validOwner = state.owner === owner && owner?.ownsExpertSlot(uid) == true
    if (row == null || !validOwner) return null
    return when (link.statusOf(row, state.bridge.reviewStudioVector(profile)?.id.orEmpty())) {
        PublicationStatus.DRAFT -> R.string.studio_community_not_published
        PublicationStatus.PUBLISHED -> R.string.library_community_published
        PublicationStatus.HIDDEN -> R.string.library_community_hidden
        null -> null
    }
}

private fun statusIssue(
    localFailure: Boolean,
    unavailable: Boolean,
    active: StudioSharePhase?
): Int? = when {
    localFailure -> R.string.studio_share_local_error
    active == StudioSharePhase.Retry || active == StudioSharePhase.Verify -> active?.label
    unavailable -> R.string.studio_community_status_unavailable
    else -> null
}
