package com.alroy.pointify

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.HttpsExpertPublicCatalogSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe
import kotlinx.coroutines.CancellationException

internal val LocalNativeCommunityHost = compositionLocalOf<NativeHostState?> { null }

/** Keep one opt-in session for Home and Community; close it with the Studio. */
@Composable
internal fun CommunityStudioScope(
    store: StudioStore,
    images: LocalImages,
    content: @Composable () -> Unit
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val config = remember(context) { loadPreviewCommunityConfig(context) }
    val state = remember(store, images, config) {
        NativeHostState(
            store,
            images,
            if (config?.expertMediaEnabled ==
                true
            ) {
                ExpertCommunityShelf()
            } else {
                null
            },
            config?.expertPublicationOrigin?.takeIf { config.expertRecipeQueueEnabled }
        )
    }
    MountNativeCommunitySession(activity, config, state)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.owner?.closeGallery()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val owner = state.owner
    val account = owner?.account?.state?.collectAsState()?.value
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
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
            state.controllers = runCatching { owner.openGallery(state.bridge) }.getOrNull()
            state.failed = state.controllers == null
        }
    }
    CompositionLocalProvider(
        LocalNativeCommunityHost provides state.takeIf { config != null && activity != null },
        LocalStageCommunityExpertRecipe provides (
            if (config?.expertRecipeQueueEnabled == true && state.recipePublicationOrigin != null) {
                { candidate -> state.pendingExpertRecipe = candidate }
            } else {
                null
            }
            ),
        content = content
    )
}

@Composable
private fun MountNativeCommunitySession(
    activity: android.app.Activity?,
    config: PreviewCommunityConfig?,
    state: NativeHostState
) {
    // This source set exists only in the explicitly installed Community Preview.
    if (activity != null && config != null) {
        DisposableEffect(activity, config, state) {
            state.owner = runCatching {
                FirebaseCommunityHostSession(
                    activity,
                    config.firebase,
                    config.webClientId,
                    enableCloudBackup = config.backupEnabled,
                    expertCatalogSource = config.expertCatalogEndpoint
                        ?.takeIf { config.expertMediaEnabled }
                        ?.let(::HttpsExpertPublicCatalogSource),
                    sparkAssetIds = config.sparkExpertAssetIds.takeIf {
                        config.expertMediaEnabled
                    }.orEmpty(),
                    onSessionInvalidated = state::clearGallery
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
            Column(Modifier.fillMaxSize()) {
                MountExpertCommunityPublication(state, owner)
                val feed = rememberExpertGuestFeed(state.recipePublicationOrigin)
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
                    modifier = Modifier.weight(1f),
                    openFailed = state.failed,
                    motionCatalog = { motion ->
                        ExpertGuestGallery(feed, state.guestExpertRevision, motion)
                    },
                    publicationMotion = state.pendingExpertRecipe?.let {
                        if (it.animated) CommunityMotion.ANIMATED else CommunityMotion.IMAGES
                    },
                    designActions = { design ->
                        state.controllers?.gallery?.let { gallery ->
                            val ui by gallery.state.collectAsState()
                            ShowcaseActions(design, state, gallery, ui)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun MountExpertCommunityPublication(
    state: NativeHostState,
    owner: FirebaseCommunityHostSession
) {
    val candidate = state.pendingExpertRecipe
    val origin = state.recipePublicationOrigin ?: return
    val account by owner.account.state.collectAsState()
    val client = remember(owner, origin, account.status) { owner.recipePublicationClient(origin) }
    if (candidate != null) {
        ExpertCommunityStart(
            candidate = candidate,
            allowed = client != null && owner.canSubmitExpertRecipe(),
            onCancel = { state.pendingExpertRecipe = null }
        ) { approved ->
            check(state.pendingExpertRecipe === approved)
            val publisher = requireNotNull(client)
            val recipe = approved.recipe
            val slot = owner.submitExpertRecipe(
                ExpertRecipeSubmission(recipe.tokens(), recipe.seed, approved.animated)
            )
            state.lastExpertSlot = slot
            try {
                publisher.dispatch(slot.slot, slot.ownerUid)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The immutable receipt remains available to review or resume in Community.
            } finally {
                if (state.pendingExpertRecipe === approved) state.pendingExpertRecipe = null
            }
        }
    } else {
        val slot = state.lastExpertSlot
        if (slot != null && client != null && owner.ownsExpertSlot(slot.ownerUid)) {
            RemoteExpertRecipePanel(client, slot) { state.guestExpertRevision += 1 }
        }
    }
}
