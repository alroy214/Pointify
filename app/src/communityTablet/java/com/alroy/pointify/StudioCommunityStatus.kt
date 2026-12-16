package com.alroy.pointify

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    var checking by remember(uid, profile) { mutableStateOf(false) }
    var checked by remember(uid, profile) { mutableStateOf<Int?>(null) }
    var unavailable by remember(uid, profile) { mutableStateOf(false) }
    val active = profile?.let { state.studioShares.phase(uid, it) }
    val label = when {
        checking -> R.string.studio_community_checking
        active == StudioSharePhase.Publishing -> R.string.library_community_publishing
        checked != null -> checked ?: R.string.studio_community_status
        else -> R.string.studio_community_status
    }
    Column {
        TextButton(
            enabled = !checking,
            modifier = Modifier.testTag("studio-community-status"),
            onClick = {
                checking = true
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
        if (unavailable || state.localShareSaveFailed) {
            val message = if (state.localShareSaveFailed) {
                R.string.studio_share_local_error
            } else {
                R.string.studio_community_status_unavailable
            }
            Text(stringResource(message), style = MaterialTheme.typography.labelSmall)
        }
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
    return if (link == null) {
        when (state.studioShares.phase(uid, profile)) {
            StudioSharePhase.Publishing -> R.string.library_community_publishing
            StudioSharePhase.Published -> R.string.library_community_published
            else -> null
        }
    } else {
        readLinkedStudioStatus(state, uid, profile, link)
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
