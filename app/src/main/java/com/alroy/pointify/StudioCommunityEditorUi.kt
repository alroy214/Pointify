package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.designer.ExpertEditorPublication
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe

@Composable
internal fun libraryCommunityStatus(profile: SavedPointer?): Int? =
    profile?.let { LocalPublishedLibraryResolver.current?.invoke(listOf(it))?.get(it.id) }

@Composable
internal fun StudioEditorHistory(
    profile: SavedPointer?,
    hasExpertReceipt: Boolean,
    editor: StudioEditorState,
    idle: Boolean,
    community: EditorCommunityIconContext,
    savedImported: Boolean = false
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val ownedStatus = LocalStudioCommunityStatus.current
        val eligible = profile?.canPublishFromStudio == true ||
            hasExpertReceipt || community.label != null
        if (profile != null) {
            when {
                savedImported -> DisabledImportedCommunityIcon()
                eligible && ownedStatus != null -> {
                    CompositionLocalProvider(LocalEditorCommunityIconContext provides community) {
                        ownedStatus(profile, hasExpertReceipt)
                    }
                }
                eligible -> CommunityPublicationIcon(R.string.studio_community_status)
            }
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

@Composable
private fun DisabledImportedCommunityIcon() {
    IconButton(
        onClick = {},
        enabled = false,
        modifier = Modifier.size(48.dp).testTag("studio-community-status")
    ) {
        Icon(
            painterResource(StudioGlyph.Community.drawable),
            contentDescription = stringResource(R.string.editor_community_imported_unavailable),
            modifier = Modifier.size(StudioDimensions.ActionIcon)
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
internal fun CommunityPublicationIcon(label: Int, onCheck: (() -> Unit)? = null) =
    CommunityPublicationIcon(label, null, onCheck)

@Composable
internal fun CommunityPublicationIcon(label: Int, actionLabel: Int?, onAction: (() -> Unit)?) {
    val state = communityIconState(label)
    val action = communityHintAction(state, actionLabel, onAction)
    val hintActionLabel = when (state) {
        CommunityIconState.Uploading -> R.string.editor_community_hint_cancel_upload
        else -> actionLabel ?: R.string.studio_community_check_status
    }
    val stateLabel = stringResource(communityHintLabel(state, label))
    var expanded by remember(label, actionLabel, action != null) { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.size(48.dp).testTag("studio-community-status").semantics {
                stateDescription = stateLabel
            }
        ) { CommunityPublicationGlyph(state, R.string.studio_community_status) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                stateLabel,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("studio-community-hint"),
                style = MaterialTheme.typography.labelMedium
            )
            if (action != null) {
                DropdownMenuItem(
                    text = {
                        Text(stringResource(hintActionLabel))
                    },
                    onClick = {
                        expanded = false
                        action()
                    },
                    modifier = Modifier.testTag("studio-community-hint-action")
                )
            }
            if (state == CommunityIconState.Uploading) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_community_hint_continue_upload)) },
                    onClick = { expanded = false },
                    modifier = Modifier.testTag("studio-community-hint-continue")
                )
            }
        }
    }
}

private fun communityHintLabel(state: CommunityIconState, label: Int): Int = when (state) {
    CommunityIconState.Checking -> R.string.editor_community_hint_checking
    CommunityIconState.NotOnServer -> R.string.editor_community_hint_not_published
    CommunityIconState.OnServer -> when (label) {
        R.string.library_community_published,
        R.string.studio_community_on_server -> R.string.editor_community_hint_published
        else -> label
    }
    CommunityIconState.Uploading -> R.string.editor_community_hint_uploading
    CommunityIconState.Unverified -> R.string.editor_community_status_unknown
}

private fun communityHintAction(
    state: CommunityIconState,
    actionLabel: Int?,
    onAction: (() -> Unit)?
): (() -> Unit)? = when (state) {
    CommunityIconState.Checking -> null
    CommunityIconState.Uploading -> onAction.takeIf { actionLabel == R.string.ui_cancel }
    CommunityIconState.Unverified -> onAction.takeIf {
        actionLabel == null || actionLabel == R.string.studio_community_check_status
    }
    else -> onAction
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
                color = colors.onSurfaceVariant.copy(alpha = .55f),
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
