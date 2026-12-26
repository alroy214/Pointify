package com.alroy.pointify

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

@Composable
internal fun ExpertImageStarButton(
    item: ExpertGuestRecipe,
    stars: FirebaseExpertImageStars?,
    visible: Boolean = true
) {
    val scope = rememberCoroutineScope()
    var status by remember(item, stars) { mutableStateOf<ExpertImageStarState?>(null) }
    var busy by remember(item, stars) { mutableStateOf(true) }
    var latestHint by remember(item, stars) { mutableStateOf<ExpertImageStarState?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(item, stars, lifecycle, visible) {
        if (stars == null || !visible) {
            if (status == null) busy = false
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                if (status == null) {
                    busy = true
                    try { status = stars.read(item) } finally { busy = false }
                }
                stars.observeHints(item).collect { hint ->
                    latestHint = hint
                    if (!busy && hint != status) {
                        busy = true
                        try { status = stars.read(item) } finally { busy = false }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                status = null
                busy = false
            }
        }
    }
    val shown = status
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
                busy = true
                scope.launch {
                    try {
                        val beforeHint = latestHint
                        val gateway = requireNotNull(stars)
                        val committed = gateway.set(item, !requireNotNull(shown).starred)
                        status = committed
                        // A hint arriving during the write is not authoritative. Re-read once if needed.
                        if (latestHint != beforeHint && latestHint != committed) {
                            try { status = gateway.read(item) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* Keep the acknowledged transaction. */ }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        status = null
                    } finally {
                        busy = false
                    }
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
