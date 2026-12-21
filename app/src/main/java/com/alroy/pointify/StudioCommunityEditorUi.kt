package com.alroy.pointify

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
    useLegacyCommunityStatus: Boolean = true
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val eligible = profile?.canPublishFromStudio == true || hasExpertReceipt
        if (useLegacyCommunityStatus && profile != null && eligible) {
            LocalStudioCommunityStatus.current?.invoke(profile, hasExpertReceipt)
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
