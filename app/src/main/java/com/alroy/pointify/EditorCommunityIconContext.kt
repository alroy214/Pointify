package com.alroy.pointify

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerImageSource
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.isGeneratedImageLabel
import com.alroy.pointify.core.source
import com.alroy.pointify.designer.ExpertEditorPublication
import com.alroy.pointify.designer.rehydrateSavedExpertPublication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class EditorCommunityIconContext(
    val label: Int? = null,
    val publish: (() -> Unit)? = null,
    val exactAction: StudioEditorCommunityState? = null,
    val reviewExpert: (() -> Unit)? = null
)

internal fun savedExpertShareReview(
    exactSaved: SavedPointer?,
    expertShare: (() -> Unit)?,
    hasReceipt: Boolean,
    knownStatus: Int?
): (() -> Unit)? = expertShare.takeIf {
    exactSaved?.design?.imageId != null && !hasReceipt && knownStatus == null
}

@Composable
internal fun rememberRetainedExpertPublication(
    profile: SavedPointer?,
    images: LocalImages
): ExpertEditorPublication? {
    val candidate by produceState<ExpertEditorPublication?>(null, profile, images) {
        value = null
        if (profile?.design?.expertRecipe != null) {
            value = withContext(Dispatchers.IO) { rehydrateSavedExpertPublication(profile, images) }
        }
    }
    return candidate?.takeIf { it.candidate.savedSource == profile }
}

@Composable
internal fun editorExpertReview(
    profile: SavedPointer?,
    draft: PointerDesign,
    images: LocalImages,
    hasReceipt: Boolean,
    status: Int?,
    uncommitted: ExpertEditorPublication?
): Pair<Boolean, ExpertShareActions> {
    val retained = rememberRetainedExpertPublication(profile, images)
    val generated = retained != null ||
        isGeneratedImageLabel(images.source(draft.imageId), hasReceipt)
    val candidate = if (profile != null) retained else uncommitted
    return generated to expertActions(candidate, draft, profile, hasReceipt, status)
}

internal data class ExpertShareActions(val share: (() -> Unit)?, val review: (() -> Unit)?)

@Composable
internal fun expertActions(
    publication: ExpertEditorPublication?,
    draft: PointerDesign,
    exactSaved: SavedPointer?,
    hasReceipt: Boolean,
    status: Int?
): ExpertShareActions {
    val share = expertEditorShare(publication, draft)
    return ExpertShareActions(share, savedExpertShareReview(exactSaved, share, hasReceipt, status))
}

@Composable
internal fun editorVectorAction(
    profile: SavedPointer?,
    exact: Boolean
): StudioEditorCommunityState? = profile?.let {
    LocalStudioEditorCommunityState.current?.invoke(it, exact)
}

internal val LocalEditorCommunityIconContext = compositionLocalOf { EditorCommunityIconContext() }
internal fun studioStatusHistory(
    profile: SavedPointer?,
    expertReceipt: Boolean,
    community: EditorCommunityIconContext,
    editor: StudioEditorState,
    idle: Boolean,
    images: LocalImages
): @Composable () -> Unit = {
    val imported = images.source(profile?.design?.imageId) == PointerImageSource.Imported &&
        community.reviewExpert == null && community.publish == null && !expertReceipt
    StudioEditorHistory(
        profile,
        expertReceipt,
        editor,
        idle,
        community,
        savedImported = imported
    )
}

internal data class CommunityHintSnapshot(
    val label: Int,
    val uploading: Boolean,
    val capturedAction: (() -> Unit)?
) {
    fun stillRelevant(currentLabel: Int, acknowledged: Boolean): Boolean =
        currentLabel == label || (uploading && capturedAction != null && acknowledged)
}

@Composable
internal fun CommunityStatusHintMenu(
    snapshot: CommunityHintSnapshot,
    stateLabel: String,
    actionLabel: Int?,
    currentAction: (() -> Unit)?,
    secondaryLabel: Int? = null,
    secondaryAction: (() -> Unit)? = null,
    dismiss: () -> Unit
) {
    // The backend callback is bound to one attempt and rechecks owner and receipt on invoke.
    val action = if (snapshot.uploading) snapshot.capturedAction else currentAction
    val hintActionLabel = if (snapshot.uploading) {
        R.string.editor_community_hint_cancel_upload
    } else {
        actionLabel ?: R.string.studio_community_check_status
    }
    DropdownMenu(expanded = true, onDismissRequest = dismiss) {
        Text(
            if (snapshot.uploading && action != null) {
                stringResource(R.string.editor_community_cancel_upload_title)
            } else {
                stateLabel
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("studio-community-hint"),
            style = MaterialTheme.typography.labelMedium
        )
        if (action != null) {
            DropdownMenuItem(
                text = { Text(stringResource(hintActionLabel)) },
                onClick = {
                    dismiss()
                    action()
                },
                modifier = Modifier.testTag("studio-community-hint-action")
            )
        }
        if (!snapshot.uploading && secondaryAction != null && secondaryLabel != null) {
            DropdownMenuItem(
                text = { Text(stringResource(secondaryLabel)) },
                onClick = {
                    dismiss()
                    secondaryAction()
                },
                modifier = Modifier.testTag("studio-community-hint-secondary")
            )
        }
        if (snapshot.uploading) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_community_hint_continue_upload)) },
                onClick = dismiss,
                modifier = Modifier.testTag("studio-community-hint-continue")
            )
        }
    }
}
