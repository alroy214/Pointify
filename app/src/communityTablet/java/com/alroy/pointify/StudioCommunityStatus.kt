package com.alroy.pointify

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
internal fun StudioCommunityStatus(state: NativeHostState, profile: SavedPointer?) {
    val context = LocalContext.current
    val owner = state.owner
    val uid = owner?.expertSubmissionOwner()
    val scope = rememberCoroutineScope()
    val owned = state.controllers?.ownPublications
    val ownedState = owned?.state?.collectAsState()?.value
    var checking by remember(owner, uid, profile, owned, ownedState) { mutableStateOf(false) }
    var checked by remember(owner, uid, profile, owned, ownedState) { mutableStateOf<Int?>(null) }
    var unavailable by remember(owner, uid, profile, owned, ownedState) { mutableStateOf(false) }
    val active = profile?.let { state.studioShares.phase(uid, it) }
    val label = when {
        checking -> R.string.studio_community_checking
        active == StudioSharePhase.Publishing -> R.string.library_community_publishing
        checked != null -> checked ?: R.string.studio_community_status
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
                        unavailable = checked == null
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
        issue?.let { Text(stringResource(it), style = MaterialTheme.typography.labelSmall) }
    }
}

private suspend fun readStudioStatus(
    context: Context,
    state: NativeHostState,
    uid: String?,
    profile: SavedPointer?
): Int? {
    if (uid == null || profile == null) return null
    val link = withContext(Dispatchers.IO) {
        readLinks(context, uid, listOf(profile), state.bridge)[profile.id]
    }
    return if (link != null) {
        readLinkedStudioStatus(state, uid, profile, link)
    } else {
        readExpertStudioStatus(context, state, uid, profile)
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
