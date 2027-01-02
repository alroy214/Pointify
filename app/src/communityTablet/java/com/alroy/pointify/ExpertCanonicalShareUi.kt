package com.alroy.pointify

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal suspend fun exactActiveCanonicalExpertShare(
    record: ExpertGuestRecipe,
    activeProjection: () -> String?,
    lookup: suspend () -> CanonicalExpertShareProof?
): CanonicalExpertShareProof? {
    val validRecord =
        record.mime == "image/png" && shareDigest.matches(record.id) &&
            shareDigest.matches(record.digest)
    val source = if (validRecord) activeProjection()?.takeIf(shareDigest::matches) else null
    source ?: return null
    currentCoroutineContext().ensureActive()
    val proof = lookup()
    currentCoroutineContext().ensureActive()
    return proof?.takeIf {
        activeProjection() == source &&
            it.creator.matches(record.id, record.digest)
    }
}

internal data class CanonicalShareUiState(
    val record: ExpertGuestRecipe,
    val creator: ExpertSourceCreator?,
    val visible: Boolean,
    val projection: String?,
    val expected: CanonicalExpertShareProof?
)

internal fun shouldDispatchCanonicalShare(
    tapped: CanonicalShareUiState,
    current: CanonicalShareUiState,
    fresh: CanonicalExpertShareProof?,
    activeProjection: String?
): Boolean {
    val sameWitness = fresh != null && fresh == current.expected && current.creator == fresh.creator
    val currentRecord = fresh?.creator?.matches(current.record.id, current.record.digest) == true
    val currentSource = current.projection != null && current.projection == activeProjection
    val sameUi = tapped == current && current.visible
    return sameUi && sameWitness && currentRecord && currentSource
}

@Composable
internal fun rememberCanonicalExpertShare(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertSourceCreator?,
    visible: Boolean,
    dispatch: (Context, String) -> Unit = ::launchCanonicalExpertShare
): (() -> Unit)? {
    // Do not even inspect cache/projection or enter produceState without the opt-in.
    if (!thumbnails.canonicalShareEnabled) return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val projection = thumbnails.canonicalShareProjection(record)
    val proof = rememberCanonicalShareProof(thumbnails, record, creator, visible, projection)
    var busy by remember(thumbnails, record, projection) { mutableStateOf(false) }
    var rejected by remember(thumbnails, record, proof) { mutableStateOf(false) }
    val expected = proof?.takeIf {
        val matching = it.first == projection && it.second.creator == creator
        visible && matching && !rejected
    }?.second
    val tapped = CanonicalShareUiState(record, creator, visible, projection, expected)
    val latest by rememberUpdatedState(tapped)
    val latestThumbnails by rememberUpdatedState(thumbnails)
    return if (expected == null) {
        null
    } else {
        {
            if (!busy && latest == tapped && latestThumbnails === thumbnails) {
                busy = true
                scope.launch {
                    try {
                        val fresh = guestRead {
                            thumbnails.canonicalShare(record, expected.creator, refresh = true)
                        }.getOrNull()
                        currentCoroutineContext().ensureActive()
                        val sameSource = latestThumbnails === thumbnails
                        val currentProjection = latestThumbnails.canonicalShareProjection(
                            latest.record
                        )
                        if (sameSource &&
                            shouldDispatchCanonicalShare(tapped, latest, fresh, currentProjection)
                        ) {
                            dispatch(context, expected.pageUrl)
                        } else if (sameSource && latest == tapped) {
                            rejected = true
                            Toast.makeText(
                                context,
                                R.string.expert_v2_media_unavailable,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }
}

private fun launchCanonicalExpertShare(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(intent, null))
}

@Composable
private fun rememberCanonicalShareProof(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertSourceCreator?,
    visible: Boolean,
    projection: String?
): Pair<String, CanonicalExpertShareProof>? {
    val cached = remember(thumbnails, record, creator, visible, projection) {
        if (visible && creator != null && projection != null) {
            thumbnails.cachedCanonicalShare(record, creator)?.let { projection to it }
        } else {
            null
        }
    }
    val proof by produceState<Pair<String, CanonicalExpertShareProof>?>(
        cached,
        thumbnails,
        record,
        creator,
        visible,
        projection
    ) {
        value = cached
        val needsProof = cached == null && visible
        if (needsProof && creator != null && projection != null) {
            value = guestRead { thumbnails.canonicalShare(record, creator) }.getOrNull()
                ?.takeIf { it.creator == creator }?.let { projection to it }
        }
    }
    return proof
}

private fun showWebsiteShareUnavailable(context: Context) {
    Toast.makeText(context, R.string.community_share_current_failed, Toast.LENGTH_SHORT).show()
}

@Composable
internal fun rememberWebsiteExpertShare(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    visible: Boolean,
    dispatch: (Context, String) -> Unit = ::launchCanonicalExpertShare,
    unavailable: (Context) -> Unit = ::showWebsiteShareUnavailable
): (() -> Unit)? {
    if (record.mime != "image/png") return null
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val latestVisible by rememberUpdatedState(visible)
    val latestSource by rememberUpdatedState(thumbnails)
    val alive = remember(thumbnails, record) { AtomicBoolean(false) }
    DisposableEffect(alive) {
        alive.set(true)
        onDispose { alive.set(false) }
    }
    var busy by remember(thumbnails, record) { mutableStateOf(false) }

    fun currentUi(): Boolean =
        alive.get() && latestVisible && latestSource === thumbnails &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // The button is always present for PNG cards. Acquire an exact candidate on tap,
    // not during layout or creator lookup. Only the subsequent Firestore read proves it.
    return share@{
        if (busy || !currentUi()) return@share
        val expected = thumbnails.websiteShareWitness(record) ?: run {
            unavailable(context)
            return@share
        }
        busy = true
        scope.launch {
            try {
                val link = guestRead { thumbnails.websiteShareLink(record, expected) }.getOrNull()
                currentCoroutineContext().ensureActive()
                if (!currentUi()) return@launch
                val same = thumbnails.websiteShareWitness(record) == expected
                if (same && link != null && link == websiteExpertShareUrl(expected)) {
                    dispatch(context, link)
                } else {
                    unavailable(context)
                }
            } finally {
                busy = false
            }
        }
    }
}
