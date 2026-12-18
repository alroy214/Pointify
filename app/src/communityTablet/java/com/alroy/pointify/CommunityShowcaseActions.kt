package com.alroy.pointify

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityCursorActions
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityUiState
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@Composable
internal fun ShowcaseActions(
    design: GalleryDesign,
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    inGallery: Boolean = false,
    share: (@Composable () -> Unit)? = null
) {
    val available = if (inGallery) {
        ui?.gallery?.loadState == GalleryLoadState.Ready && !ui.gallery.refreshing
    } else {
        ui?.homeFailure == null && ui?.gallery?.refreshing != true
    }
    CommunityCursorActions(
        favorite = {
            CommunityFavoriteAction(design, host, available, useVisibleVector = inGallery)
        },
        share = share
    ) {
        ShowcaseStar(design, controller, ui, available, inGallery)
    }
}

internal val LocalFavoriteTrace = staticCompositionLocalOf<((String) -> Unit)?> { null }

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
    var writing by remember(design.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val trace = LocalFavoriteTrace.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FavoriteSaveButton(
            id = design.id,
            favorite = favorite,
            pending = pending,
            enabled = local != null && pending == null && !writing && (available || isSaved)
        ) { selected ->
            trace?.invoke("request=$selected favorite=$favorite pending=$pending writing=$writing")
            if (pending == null && !writing && selected != favorite) {
                writing = true
                pending = selected
                failed = false
                scope.launch {
                    try {
                        val committed = host.favorites.setFavorite(design.id, selected) {
                            saveableVector(design).takeIf { useVisibleVector }
                                ?: requireNotNull(
                                    host.controllers
                                ).transfer.downloadForFavorite(design.id)
                        }
                        trace?.invoke("store committed=$committed")
                        check(committed == selected) {
                            "Local favorite did not retain the requested state"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        trace?.invoke("store write failed")
                        failed = true
                    } finally {
                        pending = null
                        writing = false
                    }
                }
            }
        }
        if (failed) FavoriteSaveError()
    }
}

@Composable
private fun ObserveFavoritePressTrace(
    interaction: MutableInteractionSource,
    trace: ((String) -> Unit)?
) {
    if (trace != null) {
        LaunchedEffect(interaction, trace) {
            interaction.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> trace("recognized press")
                    is PressInteraction.Release -> trace("recognized release")
                    is PressInteraction.Cancel -> trace("recognized cancel")
                    else -> Unit
                }
            }
        }
    }
    val fill = temporaryHeartFill(favorite, pending, interaction)
}

@Composable
internal fun FavoriteSaveButton(
    id: String,
    favorite: Boolean,
    pending: Boolean?,
    enabled: Boolean,
    onRequestFavorite: (Boolean) -> Unit
) {
    val action = stringResource(
        if (favorite) R.string.community_home_unfavorite else R.string.community_home_favorite
    )
    val label = stringResource(
        when {
            pending != null -> R.string.community_favorite_in_progress
            favorite -> R.string.community_favorite_saved
            else -> R.string.community_favorite_save
        }
    )
    val interaction = remember { MutableInteractionSource() }
    val trace = LocalFavoriteTrace.current
    ObserveFavoritePressTrace(interaction, trace)
    val colors = MaterialTheme.colorScheme
    val tint = if (enabled || pending != null) colors.primary else colors.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Checkbox,
                onClickLabel = action,
                onLongClickLabel = action,
                onLongClick = {
                    trace?.invoke("hold callback")
                    onRequestFavorite(!favorite)
                },
                onClick = {
                    trace?.invoke("tap callback")
                    onRequestFavorite(!favorite)
                }
            )
            .testTag("community-card-heart-$id")
            .semantics {
                contentDescription = action
                stateDescription = label
                toggleableState = ToggleableState(favorite)
            }
    ) {
        FavoriteSaveGlyph(favorite, tint, fill)
        Text(
            label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

// The 20px vector ends at y=17. Stop below the lobes until the favorite is committed.
private const val HEART_BOTTOM_FRACTION = .85f
private const val HEART_PENDING_FILL_RANGE = .48f
private const val HEART_PENDING_TRANSITION_MS = 120

@Composable
private fun temporaryHeartFill(
    favorite: Boolean,
    pending: Boolean?,
    interaction: MutableInteractionSource
): Float {
    val pressed by interaction.collectIsPressedAsState()
    val wasFavoriteAtPress = remember(pressed) { favorite }
    val holding = pressed && !wasFavoriteAtPress && pending == null
    val saving = pending == true
    val holdMillis = LocalViewConfiguration.current.longPressTimeoutMillis.toInt()
    val progress by animateFloatAsState(
        targetValue = if (!favorite && (holding || saving)) 1f else 0f,
        animationSpec = tween(
            when {
                favorite || (!holding && !saving) -> 0
                saving -> HEART_PENDING_TRANSITION_MS
                else -> holdMillis
            }
        ),
        label = "favorite fill"
    )
    return if (!favorite && (holding || saving)) progress else 0f
}

@Composable
private fun FavoriteSaveGlyph(favorite: Boolean, tint: Color, fill: Float) {
    val colors = MaterialTheme.colorScheme
    val outline = if (favorite) R.drawable.ic_community_heart_filled else R.drawable.ic_action_heart
    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
        if (fill > 0f && !favorite) {
            Icon(
                painterResource(R.drawable.ic_community_heart_filled),
                contentDescription = null,
                modifier = Modifier.size(18.dp).drawWithContent {
                    val top =
                        size.height * (HEART_BOTTOM_FRACTION - HEART_PENDING_FILL_RANGE * fill)
                    this.clipRect(top = top) { this@drawWithContent.drawContent() }
                },
                tint = colors.primary
            )
        }
        Icon(
            painterResource(outline),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = tint
        )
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

private const val STAR_PRESS_SCALE = .92f
private const val STAR_SAVED_SCALE = 1.15f
private const val STAR_POP_DURATION_MS = 120
private const val STAR_SETTLE_DURATION_MS = 160

@Composable
private fun ShowcaseStar(
    design: GalleryDesign,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    available: Boolean,
    inGallery: Boolean
) {
    val starred = ui?.homeStars?.get(design.id) == true
    val pending = design.id in ui?.homeStarBusy.orEmpty()
    val failed = design.id in ui?.homeStarFailures.orEmpty()
    val stamp = ui?.homeStarCommits?.get(design.id) ?: 0
    LaunchedEffect(controller, design.id, starred, available, inGallery) {
        if (available) controller.ensureCardStar(design.id, inGallery)
    }
    val toggle = {
        if (inGallery) {
            controller.toggleGalleryStar(
                design.id
            )
        } else {
            controller.toggleHomeStar(design.id)
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        StarButton(
            design,
            starred,
            pending,
            stamp,
            enabled = controller.canInteract && available,
            toggle = toggle
        )
        if (failed) {
            Text(
                stringResource(R.string.community_card_star_failed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun StarButton(
    design: GalleryDesign,
    starred: Boolean,
    pending: Boolean,
    stamp: Int,
    enabled: Boolean,
    toggle: () -> Unit
) {
    val label = stringResource(
        if (starred) R.string.community_card_remove_star else R.string.community_card_add_star
    )
    val stateLabel = stringResource(
        when {
            pending -> R.string.community_card_star_saving
            starred -> R.string.community_card_star_saved
            else -> R.string.community_card_star_not_selected
        }
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        if (pressed) STAR_PRESS_SCALE else 1f,
        label = "star press"
    )
    val savedScale = confirmedStarScale(design.id, stamp, starred)
    TextButton(
        onClick = toggle,
        enabled = enabled && !pending,
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 2.dp),
        modifier = Modifier.testTag("community-card-star-${design.id}").semantics {
            contentDescription = label
            stateDescription = stateLabel
        }
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.sizeIn(minHeight = 30.dp).graphicsLayer {
                    scaleX = pressScale * savedScale
                    scaleY = scaleX
                }
            ) {
                StarGlyph(starred, pending, enabled)
                Text(design.rating.toString())
            }
            CommunityActionCaption(R.string.community_card_star_label)
        }
    }
}

@Composable
private fun confirmedStarScale(id: String, stamp: Int, starred: Boolean): Float {
    val scale = remember(id) { Animatable(1f) }
    var seenStamp by remember(id) { mutableStateOf(stamp) }
    LaunchedEffect(stamp) {
        if (seenStamp != stamp) {
            seenStamp = stamp
            if (starred) {
                scale.animateTo(STAR_SAVED_SCALE, tween(STAR_POP_DURATION_MS))
                scale.animateTo(1f, tween(STAR_SETTLE_DURATION_MS))
            }
        }
    }
    return scale.value
}

@Composable
private fun StarGlyph(starred: Boolean, pending: Boolean, enabled: Boolean) {
    if (pending) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        return
    }
    val image = if (starred) {
        R.drawable.ic_community_star_filled
    } else {
        R.drawable.ic_community_star_outline
    }
    val colors = MaterialTheme.colorScheme
    val glow = if (starred) colors.primary.copy(alpha = .12f) else Color.Transparent
    Icon(
        painterResource(image),
        contentDescription = null,
        modifier = Modifier.size(22.dp).background(glow, CircleShape).padding(1.dp),
        tint = if (starred || enabled) colors.primary else colors.onSurfaceVariant
    )
}
