package com.alroy.pointify.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun OwnPublicationsPanel(
    controller: OwnPublicationsController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)? = null,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.community_back)) }
        OwnPublicationsSection(controller, onPublish = null, preview = preview)
    }
}

@Composable
internal fun OwnPublicationsSection(
    controller: OwnPublicationsController,
    onPublish: (() -> Unit)?,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)? = null,
    onDiscoverMyShapes: (() -> Unit)? = null,
) {
    DisposableEffect(controller) {
        controller.setProfileVisible(true)
        onDispose { controller.setProfileVisible(false) }
    }
    val state by controller.state.collectAsStateWithLifecycle()
    var pending by remember(controller) { mutableStateOf<OwnPublication?>(null) }
    var detailId by remember(controller) { mutableStateOf<String?>(null) }
    LaunchedEffect(controller) { controller.ensureLoaded() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.community_my_designs),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (onPublish != null && state.items.isNotEmpty()) {
                    FilledTonalButton(onClick = onPublish, enabled = !state.busy) {
                        Text(stringResource(R.string.community_publish_title))
                    }
                }
            }
            if (onDiscoverMyShapes != null) {
                TextButton(
                    onClick = onDiscoverMyShapes,
                    modifier = Modifier.testTag("community-discover-my-shapes"),
                ) { Text(stringResource(R.string.community_discover_my_shapes)) }
            }
            when {
                state.failure != null -> CommunityStatusCard(
                    stringResource(R.string.community_load_failed),
                    stringResource(R.string.community_action_failed),
                    controller::refresh,
                )
                !state.loaded -> Box(
                    Modifier.fillMaxWidth().height(80.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.large)
                )
                state.items.isEmpty() && !controller.expertCatalogExpected ->
                    OwnDesignsEmpty(onPublish, enabled = !state.busy)
                state.items.isEmpty() -> Text(stringResource(R.string.community_own_regular_empty))
            }
            if (state.items.isNotEmpty()) {
                OwnDesignsGrid(
                    state.items, preview, canHide = !state.busy,
                    onOpen = { detailId = it.id },
                    onHide = { pending = it },
                )
            }
            OwnExpertPublicationsSection(
                controller.expertCatalog, preview, controller.expertCatalogExpected,
            )
        }
    }
    if (pending == null) detailId?.let { id ->
        val item = state.items.singleOrNull { it.id == id }
        if (item == null) {
            // A failed server refresh invalidates the previous status and available actions.
            AlertDialog(
                onDismissRequest = { detailId = null },
                title = { Text(stringResource(R.string.community_load_failed)) },
                text = { Text(stringResource(R.string.community_action_failed)) },
                confirmButton = {
                    TextButton(onClick = { detailId = null }) { Text(stringResource(R.string.community_close)) }
                },
            )
        } else {
            OwnDesignDetail(
                item, preview, state.busy, state.publishingId == id,
                onClose = { detailId = null },
                onPublish = { revision -> controller.publish(id, revision) },
                onVisibility = { pending = item },
                galleryDelivery = state.galleryDelivery?.takeIf { it.id == item.id && it.incarnation == item.incarnation }?.status,
                onRecoverGallery = if (controller.canRecoverGallery(item)) {
                    { controller.recoverGallery(item.id, checkNotNull(item.incarnation)) }
                } else null,
            )
        }
    }
    pending?.let { item ->
        val restore = item.status == PublicationStatus.HIDDEN && item.canRestore
        val action = if (restore) R.string.community_restore_design else R.string.community_hide_design
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(action)) },
            text = {
                Text(stringResource(if (restore) R.string.community_restore_design_confirmation else R.string.community_hide_confirmation))
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    if (restore) controller.restore(item.id) else controller.hide(item.id)
                }) {
                    Text(stringResource(action))
                }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.community_cancel)) }
            },
        )
    }
}

@Composable
private fun OwnDesignDetail(
    item: OwnPublication,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    busy: Boolean,
    publishing: Boolean,
    onClose: () -> Unit,
    onPublish: (String) -> Unit,
    onVisibility: () -> Unit,
    galleryDelivery: OwnGalleryDelivery? = null,
    onRecoverGallery: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("community-own-design-detail"),
        title = { Text(item.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OwnDesignThumbnail(item, preview)
                Text(stringResource(when {
                    publishing -> R.string.community_own_detail_publishing
                    item.status == PublicationStatus.DRAFT -> R.string.community_own_detail_not_published
                    item.status == PublicationStatus.PUBLISHED -> R.string.community_status_published
                    else -> R.string.community_status_hidden
                }))
                if (onRecoverGallery != null) {
                    galleryDelivery?.let { result ->
                        Text(stringResource(when (result) {
                            OwnGalleryDelivery.Accepted -> R.string.community_gallery_wake_accepted
                            OwnGalleryDelivery.Pending -> R.string.community_gallery_wake_pending
                            OwnGalleryDelivery.Unknown -> R.string.community_gallery_wake_unknown
                        }), style = MaterialTheme.typography.bodySmall)
                    }
                    if (galleryDelivery != OwnGalleryDelivery.Accepted) {
                        TextButton(onClick = onRecoverGallery, enabled = !busy,
                            modifier = Modifier.testTag("community-recover-gallery")) {
                            Text(stringResource(R.string.community_retry_gallery_sync))
                        }
                    }
                }
            }
        },
        confirmButton = {
            val revision = item.draftPublishRevision
            when {
                item.status == PublicationStatus.DRAFT && revision != null ->
                    TextButton(enabled = !busy, onClick = { onPublish(revision) }) {
                        Text(stringResource(R.string.community_own_detail_publish))
                    }
                item.status == PublicationStatus.PUBLISHED ->
                    TextButton(enabled = !busy, onClick = onVisibility) {
                        Text(stringResource(R.string.community_hide_design))
                    }
                item.status == PublicationStatus.HIDDEN && item.canRestore ->
                    TextButton(enabled = !busy, onClick = onVisibility) {
                        Text(stringResource(R.string.community_restore_design))
                    }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.community_close)) } },
    )
}

@Composable
private fun OwnDesignsEmpty(onPublish: (() -> Unit)?, enabled: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Image(
            painterResource(R.drawable.ic_community_empty_designs),
            contentDescription = null,
            modifier = Modifier.size(64.dp),
        )
        Text(
            stringResource(R.string.community_own_empty_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.community_own_empty_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onPublish != null) {
            Button(onClick = onPublish, enabled = enabled,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()) {
                Text(stringResource(R.string.community_publish_title))
            }
        }
    }
}

@Composable
private fun OwnDesignsGrid(
    items: List<OwnPublication>,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    canHide: Boolean,
    onOpen: (OwnPublication) -> Unit,
    onHide: (OwnPublication) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 460.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { item ->
                        key(item.id) {
                            OwnDesignTile(
                                item, preview, canHide, { onHide(item) },
                                Modifier.weight(1f).clickable { onOpen(item) }
                                    .testTag("community-own-design-${item.id}"),
                            )
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun OwnDesignTile(
    item: OwnPublication,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    canHide: Boolean,
    onHide: () -> Unit,
    modifier: Modifier,
) {
    Card(
        modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OwnDesignThumbnail(item, preview)
            Column(
                Modifier.weight(1f).padding(start = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    item.title, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val status = when (item.status) {
                    PublicationStatus.DRAFT -> R.string.community_status_draft
                    PublicationStatus.PUBLISHED -> R.string.community_status_published
                    PublicationStatus.HIDDEN -> R.string.community_status_hidden
                }
                Text(
                    stringResource(status),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (item.status == PublicationStatus.PUBLISHED) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (item.status != PublicationStatus.HIDDEN || item.canRestore) OwnDesignOverflow(item, canHide, onHide)
        }
    }
}

@Composable
private fun OwnDesignThumbnail(
    item: OwnPublication,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
) {
    Surface(
        modifier = Modifier.size(64.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        val pointer = item.thumbnail
        if (pointer != null && preview != null) {
            // Rendered inside the owner-only profile, never used as a public catalog entry.
            preview(
                GalleryDesign(item.id, "owner", "", item.title, "", CommunityCategory.OTHER, 0, pointer),
                Modifier.size(64.dp),
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_community_empty_designs),
                    contentDescription = stringResource(R.string.community_own_preview_unavailable),
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun OwnDesignOverflow(item: OwnPublication, enabled: Boolean, onHide: () -> Unit) {
    var open by remember(item.id) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(
                painterResource(R.drawable.ic_community_more),
                contentDescription = stringResource(R.string.community_own_design_actions, item.title),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    val action = if (item.canRestore) R.string.community_restore_design else R.string.community_hide_design
                    Text(stringResource(action))
                },
                onClick = { open = false; onHide() },
            )
        }
    }
}
