package com.alroy.pointify

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun editorExpertCommunityState(
    state: NativeHostState,
    profile: SavedPointer,
    exactSavedDesign: Boolean
): StudioEditorCommunityState? {
    val owner = state.owner
    val uid = owner?.expertSubmissionOwner()
    val eligible = exactSavedDesign && state.firestoreExpertVisibilityEnabled &&
        rememberExactExpertStudioReceipt(state, profile)
    return if (owner != null && uid != null && eligible) {
        ExpertEditorVisibilityState(state, profile, owner, uid)
    } else {
        null
    }
}

private data class ExpertEditorCheck(val label: Int, val expert: ExpertStudioVisibility? = null)

private suspend fun readExpertEditorCheck(
    context: Context,
    state: NativeHostState,
    uid: String,
    profile: SavedPointer
): ExpertEditorCheck = try {
    val reviewed = readFirestoreExpertStudioStatus(context, state, uid, profile)
    reviewed?.let { ExpertEditorCheck(it.label, it) }
        ?: ExpertEditorCheck(R.string.studio_community_not_verified)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    ExpertEditorCheck(R.string.studio_community_status_unavailable)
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
    val result by produceState<ExpertEditorCheck?>(
        null,
        owner,
        uid,
        profile,
        online,
        reload,
        phase
    ) {
        value = null
        value = if (online) {
            readExpertEditorCheck(context, state, uid, profile)
        } else {
            ExpertEditorCheck(R.string.studio_community_status_unavailable)
        }
    }
    val checked = result
    val reviewed = checked?.expert
    return when {
        busy || phase == StudioSharePhase.Publishing || checked == null ->
            StudioEditorCommunityState(R.string.studio_community_checking)
        reviewed == null -> StudioEditorCommunityState(checked.label, action = { reload++ })
        else -> expertVisibilityAction(reviewed) {
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        updateExpertStudioVisibility(context, state, reviewed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Authoritative read below determines actual status, not the failed write.
                    } finally {
                        reload++
                        busy = false
                    }
                }
            }
        }
    }
}

private fun expertVisibilityAction(
    reviewed: ExpertStudioVisibility,
    update: () -> Unit
): StudioEditorCommunityState = StudioEditorCommunityState(
    reviewed.label,
    action = update,
    actionLabel = if (reviewed.hidden) {
        R.string.studio_community_restore_action
    } else {
        R.string.studio_community_hide_action
    }
)
