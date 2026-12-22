package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.designer.ExpertEditorPublication
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe

internal val LocalEditorCommunityLabel = compositionLocalOf<Int?> { null }

@Composable
internal fun libraryCommunityStatus(profile: SavedPointer?): Int? =
    profile?.let { LocalPublishedLibraryResolver.current?.invoke(listOf(it))?.get(it.id) }

@Composable
internal fun StudioEditorHistory(
    profile: SavedPointer?,
    hasExpertReceipt: Boolean,
    editor: StudioEditorState,
    idle: Boolean,
    knownCommunityStatus: Int?,
    hasNewShareAction: Boolean
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val ownedStatus = LocalStudioCommunityStatus.current
        val eligible = profile?.canPublishFromStudio == true ||
            hasExpertReceipt || knownCommunityStatus != null
        if (profile != null && eligible && ownedStatus != null) {
            CompositionLocalProvider(LocalEditorCommunityLabel provides knownCommunityStatus) {
                ownedStatus(profile, hasExpertReceipt)
            }
        } else if (hasNewShareAction) {
            CommunityPublicationIcon(R.string.studio_community_status)
        }
        EditorHistoryActions(
            enabled = idle,
            canUndo = editor.history.canUndo,
            canRedo = editor.history.canRedo,
            undo = editor::undo,
            redo = editor::redo
        )
    }
}

private enum class CommunityIconState { Checking, NotOnServer, OnServer, Uploading, Unverified }

private fun communityIconState(label: Int): CommunityIconState = when (label) {
    R.string.studio_community_checking -> CommunityIconState.Checking
    R.string.studio_community_on_server,
    R.string.library_community_published,
    R.string.library_community_hidden,
    R.string.studio_community_published_local_edits,
    R.string.studio_community_hidden_local_edits,
    R.string.studio_community_update_pending -> CommunityIconState.OnServer
    R.string.library_community_publishing -> CommunityIconState.Uploading
    R.string.studio_community_not_on_server -> CommunityIconState.NotOnServer
    else -> CommunityIconState.Unverified
}

@Composable
internal fun CommunityPublicationIcon(label: Int, onCheck: (() -> Unit)? = null) {
    val state = communityIconState(label)
    val accessibleLabel = when (state) {
        CommunityIconState.Checking -> R.string.studio_community_status_checking
        CommunityIconState.NotOnServer -> R.string.studio_community_not_on_server
        CommunityIconState.OnServer -> R.string.studio_community_on_server
        CommunityIconState.Uploading -> R.string.studio_community_status_uploading
        CommunityIconState.Unverified -> if (onCheck != null) {
            R.string.studio_community_check_status
        } else {
            R.string.studio_community_status
        }
    }
    if (onCheck != null) {
        IconButton(
            onClick = onCheck,
            enabled = state != CommunityIconState.Checking && state != CommunityIconState.Uploading,
            modifier = Modifier.testTag("studio-community-status")
        ) { CommunityPublicationGlyph(state, accessibleLabel) }
    } else {
        Box(
            Modifier.size(40.dp).testTag("studio-community-status"),
            contentAlignment = Alignment.Center
        ) { CommunityPublicationGlyph(state, accessibleLabel) }
    }
}

@Composable
private fun CommunityPublicationGlyph(state: CommunityIconState, label: Int) {
    val colors = MaterialTheme.colorScheme
    val tint = if (state == CommunityIconState.OnServer) colors.primary else colors.onSurfaceVariant
    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
        Icon(
            painterResource(StudioGlyph.Community.drawable),
            contentDescription = stringResource(label),
            modifier = Modifier.size(StudioDimensions.ActionIcon),
            tint = tint
        )
        when (state) {
            CommunityIconState.Checking -> CircularProgressIndicator(
                Modifier.align(Alignment.BottomEnd).size(12.dp)
                    .testTag("studio-community-checking"),
                color = colors.tertiary,
                strokeWidth = 1.dp
            )
            CommunityIconState.OnServer -> Box(
                modifier = Modifier.align(Alignment.BottomEnd).size(13.dp)
                    .background(colors.primary, CircleShape)
                    .testTag("studio-community-on-server"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(StudioGlyph.Apply.drawable),
                    contentDescription = null,
                    modifier = Modifier.size(9.dp),
                    tint = colors.onPrimary
                )
            }
            CommunityIconState.Uploading -> CircularProgressIndicator(
                Modifier.size(30.dp).testTag("studio-community-uploading"),
                strokeWidth = 1.dp
            )
            CommunityIconState.NotOnServer -> Box(
                Modifier.align(Alignment.BottomEnd).size(11.dp)
                    .background(colors.surface, CircleShape)
                    .border(1.dp, colors.onSurfaceVariant, CircleShape)
                    .testTag("studio-community-not-on-server")
            )
            CommunityIconState.Unverified -> Unit
        }
    }
}

@Composable
internal fun hasEditorExpertReceipt(profile: SavedPointer?): Boolean =
    profile?.let { LocalStudioExpertReceipt.current?.invoke(it) } == true

@Composable
internal fun expertEditorShare(
    publication: ExpertEditorPublication?,
    draft: PointerDesign
): (() -> Unit)? {
    val stage = LocalStageCommunityExpertRecipe.current
    val generated = publication?.takeIf { it.design == draft }?.candidate
    return if (generated != null && stage != null) {
        { stage(generated.copy(publishRequested = true)) }
    } else {
        null
    }
}
