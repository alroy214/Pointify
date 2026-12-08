package com.alroy.pointify

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal class NativeHostState(val store: StudioStore, images: LocalImages) {
    val favorites = NativeCommunityFavorites(store, images)
    val bridge = NativeCommunityStudioBridge(store, images) { candidate = it }
    var owner by mutableStateOf<FirebaseCommunityHostSession?>(null)
    var controllers by mutableStateOf<CommunityHostControllers?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var failed by mutableStateOf(false)

    fun clearGallery() {
        controllers = null
        candidate = null
        failed = false
    }
}

internal val LocalNativeCommunityHost = compositionLocalOf<NativeHostState?> { null }

/** Keep one opt-in session for Home and Community; close it with the Studio. */
@Composable
internal fun CommunityStudioScope(
    communityVisible: Boolean,
    store: StudioStore,
    images: LocalImages,
    content: @Composable () -> Unit
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val config = remember(context) { loadPreviewCommunityConfig(context) }
    val state = remember(store, images) { NativeHostState(store, images) }
    var optedIn by remember { mutableStateOf(false) }
    LaunchedEffect(communityVisible) {
        if (communityVisible) optedIn = true
    }
    if (optedIn && activity != null && config != null) {
        DisposableEffect(activity, config, state) {
            state.owner = runCatching {
                FirebaseCommunityHostSession(
                    activity,
                    config.firebase,
                    config.webClientId,
                    state::clearGallery
                )
            }.getOrNull()
            state.failed = state.owner == null
            onDispose {
                state.owner?.close()
                state.owner = null
                state.clearGallery()
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.owner?.closeGallery()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    CompositionLocalProvider(
        LocalNativeCommunityHost provides state.takeIf { config != null && activity != null },
        content = content
    )
}

@Composable
internal fun NativeCommunityHost(state: NativeHostState, onExit: () -> Unit) {
    DisposableEffect(state) {
        onDispose { state.candidate = null }
    }
    NativeCommunityHostContent(state, state.bridge, onExit)
    state.candidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { state.candidate = null },
            title = { Text(candidate.title) },
            text = { LocalCandidateImage(candidate) },
            confirmButton = {
                TextButton(onClick = { state.candidate = null }) {
                    Text(stringResource(R.string.ui_done))
                }
            }
        )
    }
}

@Composable
private fun NativeCommunityHostContent(
    state: NativeHostState,
    bridge: NativeCommunityStudioBridge,
    onExit: () -> Unit
) {
    Surface(Modifier.fillMaxSize()) {
        val owner = state.owner
        if (owner == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state.failed) {
                    TextButton(onClick = onExit) {
                        Text(stringResource(R.string.community_host_unavailable))
                    }
                } else {
                    CircularProgressIndicator()
                }
            }
        } else {
            CommunityHostRoute(
                account = owner.account,
                googleAvailable = owner.googleAvailable,
                session = state.controllers,
                onOpenGallery = {
                    state.failed = false
                    state.controllers = runCatching { owner.openGallery(bridge) }.getOrNull()
                    state.failed = state.controllers == null
                },
                onExit = onExit,
                preview = { design, modifier -> CommunityCatalogPreview(design, modifier) },
                openFailed = state.failed
            )
        }
    }
}
