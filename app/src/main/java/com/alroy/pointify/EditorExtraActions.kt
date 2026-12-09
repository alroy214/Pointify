package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorExtraActions(
    enabled: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    undo: () -> Unit,
    redo: () -> Unit,
    share: () -> Unit
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
        TextButton(
            onClick = share,
            enabled = enabled,
            modifier = Modifier.testTag("editor-share-image")
        ) {
            ActionGlyph(StudioGlyph.Image)
            Text(stringResource(R.string.editor_share_image))
        }
    }
}
