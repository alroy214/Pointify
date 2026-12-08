package com.alroy.pointify

import android.graphics.BitmapFactory
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.StudioStore
import kotlinx.coroutines.CancellationException

/** Only compiled into the explicit Community integration Preview. */
internal val communityEntry: (@Composable (StudioStore, LocalImages) -> Unit)? =
    { store, images -> CommunityEntryPanel(store, images) }

internal val communityPage: (@Composable (StudioStore, LocalImages, () -> Unit) -> Unit)? =
    { store, images, exit -> CommunityPage(store, images, exit) }

@Composable
private fun CommunityPage(store: StudioStore, images: LocalImages, exit: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val config = remember(context) { loadPreviewCommunityConfig(context) }
    if (config != null && activity != null) {
        NativeCommunityHost(activity, config, store, images, exit)
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.community_host_closed))
        }
    }
}

@Composable
private fun CommunityEntryPanel(store: StudioStore, images: LocalImages) {
    var open by remember { mutableStateOf(false) }
    Panel(stringResource(R.string.community_host_title)) {
        Text(stringResource(R.string.community_host_local_notice))
        TextButton(
            onClick = { open = true },
            modifier = Modifier.testTag("community-offline-open")
        ) {
            Text(stringResource(R.string.community_host_local_review))
        }
    }
    if (open) {
        CommunityLocalReview(store, images) { open = false }
    }
}

private class LocalReviewState {
    var sources by mutableStateOf<List<LocalPublicationSource>>(emptyList())
    var selected by mutableStateOf<LocalPublicationSource?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var failed by mutableStateOf(false)
    var loading by mutableStateOf(true)
}

@Composable
private fun CommunityLocalReview(store: StudioStore, images: LocalImages, close: () -> Unit) {
    val state = remember { LocalReviewState() }
    val bridge = remember(store, images) {
        NativeCommunityStudioBridge(store, images) { state.candidate = it }
    }
    LaunchedEffect(bridge) {
        try {
            state.sources = bridge.listSources()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.failed = true
        } finally {
            state.loading = false
        }
    }
    LaunchedEffect(bridge, state.selected) {
        val source = state.selected ?: return@LaunchedEffect
        state.candidate = null
        state.failed = false
        state.loading = true
        try {
            val payload = bridge.resolveReviewedSource(source.id)
            // Explicit offline round-trip of the reviewed local source.
            // No remote identity, upload, account, or pointer command.
            bridge.openValidatedPreview(
                DownloadedDesign(source.id, source.title, "local-review", payload)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state.failed = true
        } finally {
            state.loading = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.community_host_local_review)) },
        text = { LocalReviewContent(state) },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.ui_done)) }
        }
    )
}

@Composable
private fun LocalReviewContent(state: LocalReviewState) {
    Column(verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)) {
        Text(stringResource(R.string.community_host_local_notice))
        if (state.loading) Text(stringResource(R.string.ui_working))
        if (state.failed) Text(stringResource(R.string.community_host_review_failed))
        if (!state.loading && state.sources.isEmpty() && !state.failed) {
            Text(stringResource(R.string.community_host_no_designs))
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
            items(state.sources, key = { it.id }) { source ->
                TextButton(
                    onClick = { state.selected = source },
                    enabled = !state.loading && state.selected != source
                ) {
                    Text(source.title)
                }
            }
        }
        state.candidate?.let { LocalCandidateImage(it) }
    }
}

@Composable
internal fun LocalCandidateImage(candidate: NativeCommunityPreview) {
    val rendered = remember(candidate) {
        val bytes = candidate.imageCopy()
        val bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        try {
            val design = candidate.design.copy(imageId = bitmap?.let { "local-preview" })
            PointerRenderer.render(design, PointerLimits.PREVIEW_DENSITY, bitmap).bitmap
        } finally {
            bitmap?.recycle()
        }
    }
    DisposableEffect(rendered) {
        onDispose { rendered.recycle() }
    }
    Image(
        bitmap = rendered.asImageBitmap(),
        contentDescription = candidate.title,
        modifier = Modifier.size(96.dp).testTag("community-local-preview")
    )
}
