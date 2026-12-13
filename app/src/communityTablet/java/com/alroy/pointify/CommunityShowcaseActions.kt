package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityUiState
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ShowcaseActions(
    design: GalleryDesign,
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    inGallery: Boolean = false
) {
    val available = if (inGallery) {
        ui?.gallery?.loadState == GalleryLoadState.Ready && !ui.gallery.refreshing
    } else {
        ui?.homeFailure == null && ui?.gallery?.refreshing != true
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ShowcaseStar(design, controller, ui, Modifier.weight(1f), available, inGallery)
        CommunityFavoriteAction(design, host, available, useVisibleVector = inGallery)
    }
}

/** A private local save, separate from the public account’s star. */
@Composable
internal fun CommunityFavoriteAction(
    design: GalleryDesign,
    host: NativeHostState,
    available: Boolean,
    useVisibleVector: Boolean = false
) {
    val localId = remember(design.id) { communityLocalId(design.id) }
    val local by host.store.states.collectAsState(initial = null)
    val isSaved = local?.saved?.any { it.id == localId } == true
    val favorite = localId in local?.favorites.orEmpty()
    var pending by remember(design.id) { mutableStateOf<Boolean?>(null) }
    var failed by remember(design.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(favorite, pending) {
        if (favorite == pending) pending = null
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconToggleButton(
            checked = pending ?: favorite,
            enabled = local != null && pending == null && (available || isSaved),
            onCheckedChange = { selected ->
                if (pending == null) {
                    pending = selected
                    failed = false
                    scope.launch {
                        try {
                            host.favorites.setFavorite(design.id, selected) {
                                saveableVector(design).takeIf { useVisibleVector }
                                    ?: requireNotNull(
                                        host.controllers
                                    ).transfer.downloadForFavorite(design.id)
                            }
                        } catch (e: CancellationException) {
                            pending = null
                            throw e
                        } catch (_: Exception) {
                            pending = null
                            failed = true
                        }
                    }
                }
            },
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            modifier = Modifier.testTag("community-card-heart-${design.id}")
        ) {
            Icon(
                painterResource(R.drawable.ic_action_heart),
                contentDescription = stringResource(
                    if (pending ?: favorite) {
                        R.string.community_home_unfavorite
                    } else {
                        R.string.community_home_favorite
                    }
                )
            )
        }
        if (failed) FavoriteSaveError()
    }
}

@Composable
private fun FavoriteSaveError() {
    Text(
        stringResource(R.string.community_home_save_failed),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

private fun saveableVector(design: GalleryDesign): DownloadedDesign? {
    val pointer = design.pointer
    if (pointer == null || design.hasImage || design.expertMime != null) return null
    return DownloadedDesign(
        design.id,
        design.title,
        design.creatorId,
        CommunityDesignPayload(pointer, null)
    )
}

@Composable
private fun ShowcaseStar(
    design: GalleryDesign,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    modifier: Modifier,
    available: Boolean,
    inGallery: Boolean
) {
    val starred = ui?.homeStars?.get(design.id) == true
    LaunchedEffect(controller, design.id, starred, available, inGallery) {
        if (available) controller.ensureCardStar(design.id, inGallery)
    }
    val label = stringResource(
        if (starred) R.string.community_card_remove_star else R.string.community_card_add_star
    )
    TextButton(
        onClick = {
            if (inGallery) {
                controller.toggleGalleryStar(
                    design.id
                )
            } else {
                controller.toggleHomeStar(design.id)
            }
        },
        enabled = controller.canInteract && available && design.id !in ui?.homeStarBusy.orEmpty(),
        modifier = modifier.testTag("community-card-star-${design.id}").semantics {
            contentDescription = label
        }
    ) {
        Text(
            stringResource(R.string.community_home_rating, design.rating),
            color = if (starred) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}
