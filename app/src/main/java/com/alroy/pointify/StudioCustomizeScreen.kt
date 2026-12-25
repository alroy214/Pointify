package com.alroy.pointify
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerImageSource
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.designer.AiDesignerEntry

@Composable
internal fun StudioCustomizeScreen(
    draft: PointerDesign,
    images: LocalImages,
    wide: Boolean,
    anchor: (DetailAnchor) -> Modifier,
    profile: SavedPointer?,
    hasSavedDesign: Boolean,
    actions: DesignActions,
    canApply: Boolean,
    previewSeconds: Int,
    reset: () -> Unit,
    edit: (PointerDesign) -> Unit,
    save: () -> Unit,
    saveNew: () -> Unit,
    apply: () -> Unit,
    preview: () -> Unit,
    cancelPreview: () -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    historyActions: @Composable () -> Unit = {},
    shareImage: () -> Unit,
    exportImage: () -> Unit,
    exportAnimation: (() -> Unit)? = null,
    publishDraft: (() -> Unit)? = null,
    communityBlocker: Int? = null,
    communityStatus: Int? = null,
    vectorCommunityState: StudioEditorCommunityState? = null,
    verifiedGenerated: Boolean = false,
    displayScaling: @Composable () -> Unit
) {
    StudioCustomizeHeader(reset)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DesignSaveActions(hasSavedDesign, actions.enabled, save, saveNew, canApply, apply) {
            EditorOverflowMenu(profile, hasSavedDesign, actions, saveNew)
        }
        EditorFileActions(
            actions.enabled,
            importImage,
            importDesign,
            aiDesigner = { AiDesignerEntry(images, actions.enabled, edit) },
            shareMenu = {
                EditorCommunityShareMenu(
                    profile,
                    actions,
                    shareImage,
                    draft,
                    publishDraft,
                    communityBlocker,
                    communityStatus,
                    vectorCommunityState
                )
            },
            exportMenu = { EditorExportMenu(profile, actions, exportImage, exportAnimation) }
        )
    }
    val tryAction: @Composable () -> Unit = {
        EditorPreviewActions(canApply, preview, previewSeconds, cancelPreview)
    }
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                StudioCustomizeHero(draft, images, verifiedGenerated, historyActions, tryAction)
                Precision(draft, images, edit, anchor(DetailAnchor.Precision))
                displayScaling()
            }
            Column(Modifier.weight(1f)) {
                EditorControls(draft, edit, anchor(DetailAnchor.Shape))
            }
        }
    } else {
        StudioCustomizeHero(draft, images, verifiedGenerated, historyActions, tryAction)
        EditorControls(draft, edit, anchor(DetailAnchor.Shape))
        Precision(draft, images, edit, anchor(DetailAnchor.Precision))
        displayScaling()
    }
}

@Composable
private fun StudioCustomizeHero(
    draft: PointerDesign,
    images: LocalImages,
    verifiedGenerated: Boolean,
    historyActions: @Composable () -> Unit,
    tryAction: @Composable () -> Unit
) {
    Hero(
        draft,
        images,
        false,
        verifiedGenerated = verifiedGenerated,
        headerActions = historyActions,
        tryAction = tryAction
    )
}

@Composable
private fun StudioCustomizeHeader(reset: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SectionTitle(
                stringResource(R.string.ui_pointer_studio),
                stringResource(R.string.ui_make_it_yours),
                stringResource(R.string.ui_fine_tune_the_shape_color_and_precision)
            )
        }
        ResetButton(stringResource(R.string.ui_design), reset)
    }
}

@Composable
internal fun EditorCommunityShareMenu(
    profile: SavedPointer?,
    actions: DesignActions,
    shareImage: () -> Unit,
    draft: PointerDesign,
    publishDraft: (() -> Unit)?,
    communityBlocker: Int?,
    communityStatus: Int?,
    vectorCommunityState: StudioEditorCommunityState?
) {
    val action = communityShareAction(
        vectorCommunityState,
        communityStatus,
        publishDraft,
        profile,
        draft,
        actions
    )
    val label = vectorCommunityState?.actionLabel
    val secondary = vectorCommunityState?.secondaryAction
    val secondaryLabel = vectorCommunityState?.secondaryActionLabel
    var confirm by remember(profile, communityStatus, label, secondaryLabel) {
        mutableStateOf<Int?>(null)
    }
    val menuAction = action?.let {
        if (communityActionRequiresConfirmation(label)) {
            { confirm = label }
        } else {
            it
        }
    }
    EditorShareMenu(
        profile,
        actions,
        shareImage,
        menuAction,
        communityBlocker,
        communityStatus,
        label,
        secondaryLabel,
        secondary?.let { { confirm = secondaryLabel } }
    )
    val selectedLabel = confirm
    val selected = if (selectedLabel == label) action else secondary
    if (selectedLabel != null && selected != null) {
        CommunityEditorConfirmDialog(
            selectedLabel,
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                selected()
            }
        )
    }
}

internal fun communityActionRequiresConfirmation(label: Int?): Boolean =
    label == R.string.studio_community_hide_action ||
        label == R.string.studio_community_restore_action ||
        label == R.string.studio_community_update_action

@Composable
internal fun CommunityEditorConfirmDialog(
    label: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (label == R.string.studio_community_hide_action) {
                        R.string.editor_community_hide_confirm_title
                    } else {
                        label
                    }
                )
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("studio-community-confirm")
            ) {
                Text(stringResource(label))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("studio-community-dismiss")
            ) {
                Text(stringResource(R.string.ui_cancel))
            }
        }
    )
}

private fun communityShareAction(
    vector: StudioEditorCommunityState?,
    communityStatus: Int?,
    publishDraft: (() -> Unit)?,
    profile: SavedPointer?,
    draft: PointerDesign,
    actions: DesignActions
): (() -> Unit)? = when {
    vector?.action != null -> vector.action
    vector?.allowNew == false || (vector == null && communityStatus != null) -> null
    else -> publishDraft ?: profile?.takeIf { it.design == draft }?.let(actions::publishAction)
}

internal fun communityShareBlocker(
    hasShareAction: Boolean,
    hasSavedAction: Boolean,
    hasImage: Boolean,
    localAuthoring: Boolean,
    imageSource: PointerImageSource? = null
): Int? {
    if (!COMMUNITY_TABLET_ENABLED) return null
    return when {
        hasShareAction || hasSavedAction -> null
        hasImage && imageSource == PointerImageSource.Imported ->
            R.string.editor_community_imported_unavailable
        hasImage && imageSource == PointerImageSource.Generated ->
            R.string.editor_community_generated_unavailable
        hasImage -> R.string.editor_community_raster_unavailable
        !localAuthoring -> R.string.editor_community_original_required
        else -> R.string.editor_community_account_unavailable
    }
}
