package com.alroy.pointify

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import com.alroy.pointify.core.SavedPointer

@Composable
internal fun libraryCommunityStatus(profile: SavedPointer?): Int? =
    profile?.let { LocalPublishedLibraryResolver.current?.invoke(listOf(it))?.get(it.id) }

@Composable
internal fun StudioEditorHistory(
    profile: SavedPointer?,
    hasExpertReceipt: Boolean,
    editor: StudioEditorState,
    idle: Boolean
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (profile != null && (profile.canPublishFromStudio || hasExpertReceipt)) {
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
