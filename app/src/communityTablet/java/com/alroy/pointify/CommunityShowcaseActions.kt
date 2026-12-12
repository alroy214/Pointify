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
import com.alroy.pointify.community.CommunityFailure
import com.alroy.pointify.community.CommunityUiState
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
