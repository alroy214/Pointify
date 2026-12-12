package com.alroy.pointify

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityAccountEntry
import com.alroy.pointify.community.CommunityFailure
import com.alroy.pointify.community.CommunityUiState
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val CARD_ENTRANCE_DURATION_MS = 220
private const val CARD_START_ALPHA = .72f
private const val CARD_START_SCALE = .97f
private const val CARD_SCALE_RANGE = .03f
private const val SHOWCASE_LIMIT = 8
private const val SKELETON_COUNT = 3
private const val SHIMMER_DURATION_MS = 1300
private const val SHIMMER_SPAN = 400f

/** Real catalog content only. No background Firebase initialization or fake designs. */
@Composable
internal fun CommunityHomeShowcase(open: () -> Unit) {
    val host = LocalNativeCommunityHost.current
    val controller = host?.controllers?.gallery
    val ui = if (controller != null) controller.state.collectAsState().value else null
    LaunchedEffect(controller, ui?.gallery?.loadState, ui?.gallery?.refreshing, ui?.loadingMore) {
        controller?.ensureHomeLoaded()
    }
    Card(
        modifier = Modifier.fillMaxWidth().testTag("stage-Community"),
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            Modifier.padding(StudioDimensions.PanelPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ShowcaseHeader(open)
            host?.owner?.let { owner ->
                CommunityAccountEntry(
                    owner.account,
                    owner.googleAvailable,
                    Modifier.align(Alignment.End)
                )
            }
            ShowcaseBody(host, controller, ui, open)
        }
    }
}

@Composable
private fun ShowcaseHeader(open: () -> Unit) {
    val title = stringResource(R.string.community_host_title)
    val expand = stringResource(R.string.a11y_expand_section, title)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = open, modifier = Modifier.semantics { contentDescription = expand }) {
            Text(stringResource(R.string.community_home_open))
        }
    }
}

@Composable
private fun ShowcaseBody(
    host: NativeHostState?,
    controller: CommunityViewModel?,
    ui: CommunityUiState?,
    open: () -> Unit
) {
    when {
        host == null -> ShowcaseNotice(R.string.community_home_guest)
        host.failed -> ShowcaseNotice(R.string.community_home_unavailable)
        controller == null || ui == null -> ShowcaseSkeleton()
        else -> ShowcaseLoadedBody(host, controller, ui, open)
    }
}

@Composable
private fun ShowcaseLoadedBody(
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState,
    open: () -> Unit
) {
    val ignored = ui.gallery.filter.ignoredCreators
    val designs = ui.homeCatalog?.filterNot { it.creatorId in ignored }?.take(SHOWCASE_LIMIT)
    val failure = ui.homeFailure ?: ui.gallery.failure
    val hasPublicCache = !designs.isNullOrEmpty() && ui.publicCatalog
    when {
        failure != null && !hasPublicCache -> ShowcaseNotice(
            if (failure == CommunityFailure.CONNECTION) {
                R.string.community_home_offline
            } else {
                R.string.community_home_unavailable
            }
        )
        !designs.isNullOrEmpty() -> ShowcaseCatalog(designs, host, controller, ui, failure, open)
        designs != null -> ShowcaseNotice(R.string.community_home_empty, open)
        ui.homeLoading || ui.gallery.loadState == GalleryLoadState.Loading -> ShowcaseSkeleton()
        else -> ShowcaseNotice(R.string.community_home_guest)
    }
}

@Composable
private fun ShowcaseCatalog(
    designs: List<GalleryDesign>,
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    failure: CommunityFailure?,
    open: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (failure == CommunityFailure.CONNECTION) {
            ShowcaseNotice(R.string.community_home_cached)
        } else if (!controller.canInteract) {
            ShowcaseNotice(R.string.community_home_guest_browse)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(designs, key = { it.id }) { design ->
                ShowcaseDesign(design, host, controller, ui, open)
            }
        }
    }
}

@Composable
private fun ShowcaseNotice(message: Int, open: (() -> Unit)? = null) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painterResource(R.drawable.ic_action_nav_community),
                contentDescription = null,
                modifier = Modifier.size(if (open != null) 40.dp else 24.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = if (open != null) {
                        MaterialTheme.typography.titleMedium
                    } else {
                        MaterialTheme.typography.bodyMedium
                    }
                )
                if (open != null) {
                    Text(
                        stringResource(R.string.community_home_empty_message),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FilledTonalButton(onClick = open) {
                        Text(stringResource(R.string.community_home_open))
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowcaseDesign(
    design: GalleryDesign,
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    open: () -> Unit
) {
    val entrance = remember(design.id) { Animatable(CARD_START_ALPHA) }
    LaunchedEffect(design.id) { entrance.animateTo(1f, tween(CARD_ENTRANCE_DURATION_MS)) }
    Card(
        onClick = {
            controller.selectFromHome(design.id)
            open()
        },
        modifier = Modifier.width(144.dp).graphicsLayer {
            alpha = entrance.value
            scaleX = CARD_START_SCALE + CARD_SCALE_RANGE * entrance.value
            scaleY = scaleX
        },
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CommunityCatalogPreview(
                design,
                Modifier.fillMaxWidth().height(96.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        MaterialTheme.shapes.medium
                    )
            )
            Text(
                design.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall
            )
            if (design.creatorName.isNotBlank()) {
                Text(
                    design.creatorName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            ShowcaseActions(design, host, controller, ui)
        }
    }
}

@Composable
private fun ShowcaseSkeleton() {
    val transition = rememberInfiniteTransition(label = "Community skeleton")
    val phase by transition.animateFloat(
        initialValue = -SHIMMER_SPAN,
        targetValue = SHIMMER_SPAN,
        animationSpec = infiniteRepeatable(
            tween(SHIMMER_DURATION_MS, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "Community shimmer"
    )
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    val brush = Brush.linearGradient(
        listOf(base, highlight, base),
        start = Offset(phase, 0f),
        end = Offset(phase + SHIMMER_SPAN, SHIMMER_SPAN)
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(SKELETON_COUNT) {
            Card(modifier = Modifier.width(144.dp), shape = MaterialTheme.shapes.large) {
                Column(
                    Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SkeletonBar(Modifier.fillMaxWidth().height(96.dp), brush)
                    SkeletonBar(Modifier.width(96.dp).height(20.dp), brush)
                    SkeletonBar(Modifier.width(72.dp).height(16.dp), brush)
                    SkeletonBar(Modifier.width(48.dp).height(16.dp), brush)
                }
            }
        }
    }
}

@Composable
private fun SkeletonBar(modifier: Modifier, brush: Brush) {
    Box(modifier.clip(MaterialTheme.shapes.medium).background(brush))
}

@Composable
internal fun ShowcaseActions(
    design: GalleryDesign,
    host: NativeHostState,
    controller: CommunityViewModel,
    ui: CommunityUiState?
) {
    val localId = remember(design.id) { communityLocalId(design.id) }
    val local by host.store.states.collectAsState(initial = null)
    val favorite = localId in local?.favorites.orEmpty()
    var busy by remember(design.id) { mutableStateOf(false) }
    var failed by remember(design.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        ShowcaseStar(design, controller, ui, Modifier.weight(1f))
        IconButton(
            enabled = local != null && !busy &&
                (ui?.homeFailure == null || local?.saved?.any { it.id == localId } == true),
            onClick = {
                scope.launch {
                    busy = true
                    failed = false
                    try {
                        host.favorites.toggle(design.id) {
                            requireNotNull(host.controllers).transfer.downloadForFavorite(design.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }
        ) {
            Icon(
                painterResource(R.drawable.ic_action_heart),
                contentDescription = stringResource(
                    if (favorite) {
                        R.string.community_home_unfavorite
                    } else {
                        R.string.community_home_favorite
                    }
                ),
                tint = if (favorite) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
    if (failed) {
        Text(
            stringResource(R.string.community_home_save_failed),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun ShowcaseStar(
    design: GalleryDesign,
    controller: CommunityViewModel,
    ui: CommunityUiState?,
    modifier: Modifier
) {
    LaunchedEffect(controller, design.id, ui?.homeStars?.containsKey(design.id), ui?.homeFailure) {
        controller.ensureCardStar(design.id)
    }
    TextButton(
        onClick = { controller.toggleHomeStar(design.id) },
        enabled = controller.canInteract && ui?.homeFailure == null &&
            design.id !in ui?.homeStarBusy.orEmpty(),
        modifier = modifier
    ) {
        Text(
            stringResource(R.string.community_home_rating, design.rating),
            color = if (ui?.homeStars?.get(design.id) == true) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}
