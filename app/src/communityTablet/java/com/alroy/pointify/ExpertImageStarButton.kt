package com.alroy.pointify

import android.util.LruCache
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertImageStarState
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

internal class VisibleExpertStarState {
    var status by mutableStateOf<ExpertImageStarState?>(null)
    var busy by mutableStateOf(true)
    var latestHint by mutableStateOf<ExpertImageStarState?>(null)

    suspend fun read(item: ExpertGuestRecipe, stars: FirebaseExpertImageStars) {
        busy = true
        try {
            status = stars.read(item)
        } finally {
            busy = false
        }
    }
}

private const val EXPERT_STAR_CACHE_SIZE = 16

/** Scoped to one gallery source and one exact authenticated gateway instance. */
internal class ExpertStarSnapshots {
    private var owner: FirebaseExpertImageStars? = null
    private val cache = LruCache<ExpertGuestRecipe, VisibleExpertStarState>(EXPERT_STAR_CACHE_SIZE)

    fun stateFor(
        item: ExpertGuestRecipe,
        stars: FirebaseExpertImageStars?
    ): VisibleExpertStarState {
        if (owner !== stars) {
            cache.evictAll()
            owner = stars
        }
        if (stars == null) return VisibleExpertStarState()
        return cache.get(item) ?: VisibleExpertStarState().also { cache.put(item, it) }
    }
}

@Composable
private fun ObserveExpertStarHints(
    item: ExpertGuestRecipe,
    stars: FirebaseExpertImageStars?,
    visible: Boolean,
    state: VisibleExpertStarState
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(item, stars, lifecycle, visible) {
        if (stars == null || !visible) {
            if (state.status == null) state.busy = false
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                if (state.status == null) state.read(item, stars)
                stars.observeHints(item).collect { hint ->
                    state.latestHint = hint
                    if (!state.busy && hint != state.status) state.read(item, stars)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.status = null
                state.busy = false
            }
        }
    }
}

private suspend fun commitExpertStar(
    item: ExpertGuestRecipe,
    gateway: FirebaseExpertImageStars,
    shown: ExpertImageStarState,
    state: VisibleExpertStarState
) {
    val beforeHint = state.latestHint
    try {
        val committed = gateway.set(item, !shown.starred)
        state.status = committed
        // A hint arriving during the write is not authoritative. Re-read once if needed.
        if (state.latestHint != beforeHint && state.latestHint != committed) {
            try {
                state.status = gateway.read(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the acknowledged transaction.
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        state.status = null
    } finally {
        state.busy = false
    }
}

@Composable
internal fun ExpertImageStarButton(
    item: ExpertGuestRecipe,
    stars: FirebaseExpertImageStars?,
    visible: Boolean = true,
    snapshots: ExpertStarSnapshots? = null
) {
    val scope = rememberCoroutineScope()
    val state = remember(item, stars, snapshots) {
        snapshots?.stateFor(item, stars) ?: VisibleExpertStarState()
    }
    ObserveExpertStarHints(item, stars, visible, state)
    val shown = state.status
    val busy = state.busy
    val label = when {
        busy -> stringResource(R.string.expert_image_star_checking)
        shown == null -> stringResource(R.string.expert_image_star_unavailable)
        shown.starred -> stringResource(R.string.expert_image_star_selected, shown.count)
        else -> stringResource(R.string.expert_image_star_count, shown.count)
    }
    val canToggle = shown != null && stars != null && !busy && visible
    TextButton(
        enabled = canToggle,
        modifier = Modifier.semantics {
            selected = shown?.starred == true
            contentDescription = label
        },
        onClick = {
            if (canToggle) {
                state.busy = true
                scope.launch {
                    commitExpertStar(item, requireNotNull(stars), requireNotNull(shown), state)
                }
            }
        }
    ) {
        ExpertImageStarContent(shown, busy, canToggle)
    }
}

@Composable
private fun ExpertImageStarContent(shown: ExpertImageStarState?, busy: Boolean, enabled: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StarGlyph(shown?.starred == true, busy, enabled)
            if (shown != null) Text(shown.count.toString())
        }
        CommunityActionCaption(R.string.community_card_star_label)
    }
}
