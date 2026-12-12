package com.alroy.pointify

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.SavedPointer

@Composable
internal fun EditorOverflowMenu(
    profile: SavedPointer?,
    hasSavedDesign: Boolean,
    actions: DesignActions,
    saveNew: () -> Unit
) {
    if (!hasSavedDesign && profile == null) return
    var open by remember(profile?.id, actions.enabled) { mutableStateOf(false) }
    Box {
        EditorOverflowTrigger(actions.enabled) {
            open = true
        }
        DropdownMenu(expanded = open && actions.enabled, onDismissRequest = { open = false }) {
            if (hasSavedDesign) {
                EditorMenuItem(
                    R.string.ui_save_as_new,
                    R.drawable.ic_action_save_new,
                    "save-new-design"
                ) {
                    open = false
                    saveNew()
                }
            }
            if (profile != null) {
                EditorMenuItem(
                    R.string.ui_remove,
                    StudioGlyph.Remove.drawable,
                    "editor-remove",
                    destructive = true
                ) {
                    open = false
                    actions.remove(profile)
                }
            }
        }
    }
}

@Composable
private fun EditorOverflowTrigger(enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(R.string.editor_design_actions)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(12.dp),
        shape = editorActionShape,
        border = BorderStroke(1.dp, colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.surfaceContainerLow,
            contentColor = colors.onSurface
        ),
        modifier = Modifier.testTag("editor-overflow").semantics {
            contentDescription = description
        }
    ) {
        StudioVectorIcon(R.drawable.ic_action_overflow, StudioDimensions.ActionIcon)
    }
}

@Composable
private fun EditorMenuItem(
    @StringRes label: Int,
    @DrawableRes icon: Int,
    tag: String,
    destructive: Boolean = false,
    @StringRes detail: Int? = null,
    click: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(
                    stringResource(label),
                    color = if (destructive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                if (detail != null) {
                    Text(
                        stringResource(detail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        leadingIcon = { StudioVectorIcon(icon, StudioDimensions.ActionIcon) },
        modifier = Modifier.testTag(tag),
        onClick = click
    )
}

@Composable
internal fun EditorShareMenu(
    profile: SavedPointer?,
    actions: DesignActions,
    shareImage: () -> Unit
) {
    EditorTransferMenu(
        R.string.ui_share,
        StudioGlyph.Share,
        "editor-share-menu",
        actions.enabled,
        profile?.id
    ) { close ->
        EditorMenuItem(
            R.string.editor_share_image,
            StudioGlyph.Image.drawable,
            "editor-share-image",
            detail = R.string.editor_transfer_current_preview
        ) {
            close()
            shareImage()
        }
        if (profile != null) {
            EditorMenuItem(
                R.string.editor_share_design,
                StudioGlyph.Share.drawable,
                "editor-share",
                detail = R.string.editor_transfer_last_saved
            ) {
                close()
                actions.share(profile)
            }
        }
    }
}

@Composable
internal fun EditorExportMenu(
    profile: SavedPointer?,
    actions: DesignActions,
    exportImage: () -> Unit
) {
    EditorTransferMenu(
        R.string.ui_export,
        StudioGlyph.Export,
        "editor-export-menu",
        actions.enabled,
        profile?.id
    ) { close ->
        EditorMenuItem(
            R.string.editor_download_image,
            StudioGlyph.Image.drawable,
            "editor-export-image",
            detail = R.string.editor_transfer_png_destination
        ) {
            close()
            exportImage()
        }
        if (profile != null) {
            EditorMenuItem(
                R.string.editor_export_design,
                StudioGlyph.Export.drawable,
                "editor-export",
                detail = R.string.editor_transfer_last_saved
            ) {
                close()
                actions.export(profile)
            }
        }
    }
}

@Composable
private fun EditorTransferMenu(
    @StringRes label: Int,
    glyph: StudioGlyph,
    tag: String,
    enabled: Boolean,
    profileId: String?,
    items: @Composable (() -> Unit) -> Unit
) {
    var open by remember(enabled, profileId) { mutableStateOf(false) }
    Box {
        EditorToolButton(
            label = stringResource(label),
            glyph = glyph,
            enabled = enabled,
            onClick = { open = true },
            modifier = Modifier.testTag(tag),
            menu = true
        )
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            items { open = false }
        }
    }
}
