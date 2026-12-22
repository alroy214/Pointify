package com.alroy.pointify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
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
            CommunityPublicationIcon(R.string.studio_community_not_published)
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
internal fun CommunityPublicationIcon(
    label: Int,
    onCheck: (() -> Unit)? = null
) {
    val busy = label == R.string.studio_community_checking ||
        label == R.string.library_community_publishing
    if (onCheck != null) {
        IconButton(
            onClick = onCheck,
            enabled = !busy,
            modifier = Modifier.testTag("studio-community-status")
        ) { CommunityPublicationGlyph(label, busy) }
    } else {
        Box(
            Modifier.size(40.dp).testTag("studio-community-status"),
            contentAlignment = Alignment.Center
        ) { CommunityPublicationGlyph(label, busy) }
    }
}

@Composable
private fun CommunityPublicationGlyph(label: Int, busy: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tint = when (label) {
        R.string.library_community_published -> colors.primary
        R.string.library_community_share_retry,
        R.string.library_community_share_failed,
        R.string.studio_community_status_unavailable -> colors.error
        R.string.library_community_share_verify,
        R.string.studio_community_not_verified -> colors.tertiary
        else -> colors.onSurfaceVariant
    }
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 1.dp)
        }
        Icon(
            painterResource(StudioGlyph.Community.drawable),
            contentDescription = stringResource(label),
            modifier = Modifier.size(StudioDimensions.ActionIcon),
            tint = tint
        )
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
