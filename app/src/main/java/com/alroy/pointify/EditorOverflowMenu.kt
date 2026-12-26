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
import androidx.compose.ui.semantics.dismiss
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
    click: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Text(
                stringResource(label),
                color = if (destructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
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
    shareImage: () -> Unit,
    shareToCommunity: (() -> Unit)? = null,
    @StringRes communityBlocker: Int? = null,
    @StringRes communityStatus: Int? = null,
    @StringRes communityActionLabel: Int? = null,
    @StringRes secondaryCommunityActionLabel: Int? = null,
    secondaryCommunityAction: (() -> Unit)? = null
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
            "editor-share-image"
        ) {
            close()
            shareImage()
        }
        if (profile != null) {
            EditorMenuItem(
                R.string.editor_share_design,
                StudioGlyph.Share.drawable,
                "editor-share"
            ) {
                close()
                actions.share(profile)
            }
        }
        if (shareToCommunity != null || communityBlocker != null || communityStatus != null) {
            DropdownMenuItem(
                text = {
                    EditorCommunityMenuText(
                        shareToCommunity != null,
                        communityStatus,
                        communityBlocker,
                        communityActionLabel
                    )
                },
                onClick = {
                    close()
                    shareToCommunity?.invoke()
                },
                enabled = shareToCommunity != null,
                leadingIcon = { ActionGlyph(StudioGlyph.Community) },
                modifier = Modifier.testTag("publish-saved-design")
            )
        }
        SecondaryCommunityMenuItem(secondaryCommunityActionLabel, secondaryCommunityAction, close)
    }
}

/** A disabled status row must never look like a new publication action. */
@Composable
private fun EditorCommunityMenuText(
    canShare: Boolean,
    status: Int?,
    blocker: Int?,
    actionLabel: Int?
) {
    val statusOnly = !canShare && status != null
    val description = when (val label = status ?: blocker) {
        R.string.library_community_share_verify -> if (statusOnly) {
            R.string.editor_community_status_unknown
        } else {
            R.string.editor_community_hint_unknown
        }
        R.string.studio_community_not_verified -> if (statusOnly) {
            R.string.editor_community_status_unknown
        } else {
            label
        }
        else -> label
    }
    Column {
        val title = if (statusOnly) {
            requireNotNull(description)
        } else {
            actionLabel ?: R.string.editor_share_to_community
        }
        Text(stringResource(title))
        if (!statusOnly && description != null) {
            Text(stringResource(description), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SecondaryCommunityMenuItem(label: Int?, action: (() -> Unit)?, close: () -> Unit) {
    if (action != null && label != null) {
        EditorMenuItem(label, StudioGlyph.Community.drawable, "editor-secondary-community-action") {
            close()
            action()
        }
    }
}

@Composable
internal fun EditorExportMenu(
    profile: SavedPointer?,
    actions: DesignActions,
    exportImage: () -> Unit,
    exportAnimation: (() -> Unit)? = null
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
            "editor-export-image"
        ) {
            close()
            exportImage()
        }
        if (exportAnimation != null) {
            EditorMenuItem(
                R.string.editor_export_animation,
                StudioGlyph.Image.drawable,
                "editor-export-animation"
            ) {
                close()
                exportAnimation()
            }
        }
        if (profile != null) {
            EditorMenuItem(
                R.string.editor_export_design,
                StudioGlyph.Export.drawable,
                "editor-export"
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
    val dismissMenu = { open = false }
    Box {
        EditorToolButton(
            label = stringResource(label),
            glyph = glyph,
            enabled = enabled,
            onClick = { open = true },
            modifier = Modifier.testTag(tag),
            menu = true
        )
        DropdownMenu(
            expanded = open && enabled,
            onDismissRequest = dismissMenu,
            modifier = Modifier.testTag("$tag-popup").semantics {
                dismiss {
                    dismissMenu()
                    true
                }
            }
        ) {
            items(dismissMenu)
        }
    }
}
