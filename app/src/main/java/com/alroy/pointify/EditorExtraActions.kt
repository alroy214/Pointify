package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun EditorHistoryActions(
    enabled: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    undo: () -> Unit,
    redo: () -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconButton(
            onClick = undo,
            enabled = enabled && canUndo,
            modifier = Modifier.testTag("editor-undo")
        ) {
            Icon(
                painterResource(R.drawable.ic_action_undo),
                contentDescription = stringResource(R.string.editor_undo)
            )
        }
        IconButton(
            onClick = redo,
            enabled = enabled && canRedo,
            modifier = Modifier.testTag("editor-redo")
        ) {
            Icon(
                painterResource(R.drawable.ic_action_redo),
                contentDescription = stringResource(R.string.editor_redo)
            )
        }
    }
}
