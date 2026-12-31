package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun MountCommunityAccountSession(state: NativeHostState) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val owner = state.owner
    val account = owner?.account?.state?.collectAsStateWithLifecycle()?.value
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    MountCommunityHostLifecycle(lifecycle, lifecycleState, state)
    LaunchedEffect(
        owner,
        account?.status,
        account?.busy,
        state.controllers,
        lifecycleState
    ) {
        val accountReady = account != null && !account.busy
        val hostReady = state.controllers == null && !state.failed &&
            lifecycleState.isAtLeast(Lifecycle.State.STARTED)
        if (owner != null && accountReady && hostReady) {
            state.openGallery()
        }
    }
}

@Composable
internal fun rememberCommunitySessionFeed(state: NativeHostState): ExpertGuestFeed {
    // Keep the public feed and its exact-record cache with the Studio, not the tab.
    // Identity changes replace controllers and discard the previous feed.
    return key(state.controllers) {
        rememberExpertGuestFeed(
            state.recipePublicationOrigin,
            state.firestoreExpertVisibilityEnabled,
            state.firestoreExpertImagePagingEnabled
        )
    }
}

private const val COMMUNITY_RECONCILE_INTERVAL_MS = CREATOR_PROOF_FRESH_MS
private const val COMMUNITY_RECONCILE_TIMEOUT_MS = 25_000L

@Composable
internal fun MountCommunityForegroundReconciliation(
    state: NativeHostState,
    expertFeed: ExpertGuestFeed
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, expertFeed) {
        expertFeed.setCreatorForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> expertFeed.setCreatorForeground(true)
                Lifecycle.Event.ON_STOP -> expertFeed.setCreatorForeground(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            expertFeed.setCreatorForeground(false)
        }
    }
    // Only one delayed, bounded foreground pass. Resume never triggers an immediate reload.
    val networkValidated = rememberValidatedNetwork(LocalContext.current)
    LaunchedEffect(lifecycle, state, expertFeed, networkValidated) {
        if (!networkValidated) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(COMMUNITY_RECONCILE_INTERVAL_MS)
                if (state.owner?.deletionInProcess?.value != false) continue
                withTimeoutOrNull(COMMUNITY_RECONCILE_TIMEOUT_MS) {
                    val active = state.controllers
                    active?.gallery?.reconcileVisible()
                    if (state.controllers === active) active?.ownPublications?.reconcileVisible()
                    if (state.controllers === active) expertFeed.reconcileVisible()
                }
            }
        }
    }
}

@Composable
private fun MountCommunityHostLifecycle(
    lifecycle: Lifecycle,
    lifecycleState: Lifecycle.State,
    state: NativeHostState
) {
    val owner = state.owner
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                state.owner?.setAccountVisibilityForeground(false)
                // Identity changes and final disposal still close the entire session.
                // A transient background transition is not a logout.
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(owner, lifecycleState) {
        owner?.setAccountVisibilityForeground(lifecycleState.isAtLeast(Lifecycle.State.STARTED))
    }
}
