package com.alroy.pointify.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** Presentation only; the authenticated host owns and closes both controllers. */
@Composable
fun CommunityTransferRoute(
    gallery: CommunityViewModel,
    transfer: CommunityTransferController,
    onExit: () -> Unit,
    onReportDesign: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onReportComment: (String, String) -> Unit = { _, _ -> },
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    onViewCreator: ((String) -> Unit)? = null,
    onMyDesigns: (() -> Unit)? = null,
    galleryFooter: (@Composable () -> Unit)? = null,
    allowPublish: Boolean = true,
    designActions: (@Composable (GalleryDesign) -> Unit)? = null,
    useStudioBack: Boolean = false,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)? = null,
    detailShare: (@Composable (GalleryDesign) -> Unit)? = null,
    motionCatalog: (@Composable (CommunityMotion) -> Unit)? = null,
    publicationMotion: CommunityMotion? = null,
) {
    val state by transfer.state.collectAsState()
    val screen by gallery.state.collectAsState()
    BackHandler(enabled = useStudioBack && screen.screen != CommunityScreen.GALLERY) {
        if (!state.busy && state.reviewRequired == null) gallery.back()
    }
    CommunityScreenHost(
        controller = gallery,
        onChooseSource = transfer::chooseSource,
        onPublish = transfer::preparePublication,
        onReportDesign = onReportDesign,
        preview = preview,
        modifier = modifier,
        publishing = state.busy || state.reviewRequired != null,
        onViewCreator = onViewCreator,
        onMyDesigns = onMyDesigns,
        galleryFooter = galleryFooter,
        allowPublish = allowPublish,
        designActions = designActions,
        showInlineBack = !useStudioBack,
        detailFavorite = detailFavorite,
        detailShare = detailShare,
        motionCatalog = motionCatalog,
        publicationMotion = publicationMotion,
    )
    when {
        state.busy -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.community_transfer_working)) },
            text = { CircularProgressIndicator() },
            confirmButton = {},
        )
        state.reviewRequired != null -> PublicationReviewDialog(state, transfer, onExit)
        state.choosingSource -> SourcePickerDialog(state.sources, transfer)
        state.reviewedRequest != null -> SlotPickerDialog(state.freeSlots, transfer)
        state.failure != null -> TransferFailureDialog(requireNotNull(state.failure), transfer)
    }
}

@Composable
private fun SourcePickerDialog(
    sources: List<LocalPublicationSource>,
    transfer: CommunityTransferController,
) {
    AlertDialog(
        onDismissRequest = transfer::cancelSelection,
        title = { Text(stringResource(R.string.community_choose_design)) },
        text = {
            if (sources.isEmpty()) Text(stringResource(R.string.community_no_local_sources))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                items(sources, key = { it.id }) { source ->
                    TextButton(onClick = { transfer.selectSource(source.id) }) { Text(source.title) }
                }
            }
        },
        confirmButton = { TextButton(onClick = transfer::cancelSelection) {
            Text(stringResource(R.string.community_cancel))
        } },
    )
}

@Composable
private fun SlotPickerDialog(slots: List<Int>, transfer: CommunityTransferController) {
    AlertDialog(
        onDismissRequest = transfer::cancelSelection,
        title = { Text(stringResource(R.string.community_choose_slot)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.community_slot_notice))
                if (slots.isEmpty()) Text(stringResource(R.string.community_no_free_slots))
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(slots) { slot ->
                        TextButton(onClick = { transfer.confirmPublication(slot) }) {
                            Text(stringResource(R.string.community_publish_slot, slot))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = transfer::cancelSelection) {
            Text(stringResource(R.string.community_cancel))
        } },
    )
}

@Composable
private fun PublicationReviewDialog(
    state: CommunityTransferUi,
    transfer: CommunityTransferController,
    onExit: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.community_review_required)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.community_review_notice))
                state.failure?.let { Text(stringResource(it.messageResource())) }
                state.publications?.let { publications ->
                    if (publications.isEmpty()) Text(stringResource(R.string.community_no_publications))
                    else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                        items(publications.sortedBy { it.slot }, key = { it.id }) { item ->
                            Text(stringResource(R.string.community_review_item, item.slot, item.title,
                                stringResource(item.status.statusResource())))
                        }
                    }
                }
                TextButton(onClick = transfer::refreshPublications) {
                    Text(stringResource(R.string.community_refresh))
                }
            }
        },
        confirmButton = { TextButton(onClick = transfer::acknowledgeReview,
            enabled = state.publications != null && state.failure == null) {
            Text(stringResource(R.string.community_review_acknowledge))
        } },
        dismissButton = { TextButton(onClick = onExit) { Text(stringResource(R.string.community_leave)) } },
    )
}

@Composable
private fun TransferFailureDialog(failure: CommunityFailure, transfer: CommunityTransferController) {
    AlertDialog(
        onDismissRequest = transfer::dismissFailure,
        text = { Text(stringResource(failure.messageResource())) },
        confirmButton = { TextButton(onClick = transfer::dismissFailure) {
            Text(stringResource(R.string.community_cancel))
        } },
    )
}

private fun CommunityFailure.messageResource(): Int = when (this) {
    CommunityFailure.CONNECTION -> R.string.community_error_connection
    CommunityFailure.ACCESS -> R.string.community_error_access
    CommunityFailure.CAPACITY -> R.string.community_error_capacity
    CommunityFailure.IMAGE_NOT_ALLOWED -> R.string.community_error_image_not_allowed
    CommunityFailure.EXPERT_PUBLICATION_UNAVAILABLE -> R.string.community_expert_publication_unavailable
    CommunityFailure.UNKNOWN -> R.string.community_action_failed
}

private fun PublicationStatus.statusResource(): Int = when (this) {
    PublicationStatus.DRAFT -> R.string.community_status_draft
    PublicationStatus.PUBLISHED -> R.string.community_status_published
    PublicationStatus.HIDDEN -> R.string.community_status_hidden
}
