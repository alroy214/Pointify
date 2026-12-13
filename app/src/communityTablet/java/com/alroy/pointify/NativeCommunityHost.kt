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
import com.alroy.pointify.community.CommunityOwnDesignBadge
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.HttpsExpertPublicCatalogSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.ExpertRecipeQueueAction
import com.alroy.pointify.designer.LocalExpertCommunityReview
import com.alroy.pointify.designer.LocalExpertRecipeQueue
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
    MountRecipeDispatch(state, owner)
    CompositionLocalProvider(
        LocalNativeCommunityHost provides state.takeIf { config != null && activity != null },
        LocalExpertCommunityReview provides state.expertShelf,
        LocalExpertRecipeQueue provides rememberRecipeQueue(config, owner, account?.status, state),
        content = content
    )
}

@Composable
private fun rememberRecipeQueue(
    config: PreviewCommunityConfig?,
    owner: FirebaseCommunityHostSession?,
    accountStatus: com.alroy.pointify.community.CommunityAccountStatus?,
    state: NativeHostState
): ExpertRecipeQueueAction? = remember(config, owner, accountStatus, state) {
    if (config?.expertRecipeQueueEnabled != true || owner?.canSubmitExpertRecipe() != true) {
        null
    } else {
        ExpertRecipeQueueAction { recipe, animated ->
            owner.submitExpertRecipe(ExpertRecipeSubmission(recipe.tokens(), recipe.seed, animated))
                .also { state.lastExpertSlot = it }.slot
        }
    }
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
                openFailed = state.failed,
                showAccountEntry = false,
                expertPublisher = { MountRecipeReview(state, owner) },
                expertGuestCatalog = {
                    state.recipePublicationOrigin?.let {
                        ExpertGuestGallery(it, state.guestExpertRevision)
                    }
                },
                designActions = { design ->
                    state.controllers?.gallery?.let { gallery ->
                        val ui by gallery.state.collectAsState()
                        if (owner.verifiedViewerOwns(design.creatorId)) CommunityOwnDesignBadge()
                        ShowcaseActions(design, state, gallery, ui)
                    }
                }
            )
        }
    }
}

@Composable
private fun MountRecipeReview(state: NativeHostState, owner: FirebaseCommunityHostSession) {
    val slot = state.lastExpertSlot ?: return
    val origin = state.recipePublicationOrigin ?: return
    val account by owner.account.state.collectAsState()
    val client = remember(owner, origin, account.status) { owner.recipePublicationClient(origin) }
    if (client != null && owner.ownsExpertSlot(slot.ownerUid)) {
        RemoteExpertRecipePanel(client, slot) { state.guestExpertRevision += 1 }
    }
}

/** Attempt once after the immutable Firestore receipt; never hide a submitted slot on failure. */
@Composable
private fun MountRecipeDispatch(state: NativeHostState, owner: FirebaseCommunityHostSession?) {
    val slot = state.lastExpertSlot ?: return
    val origin = state.recipePublicationOrigin ?: return
    LaunchedEffect(owner, origin, slot) {
        if (owner?.ownsExpertSlot(slot.ownerUid) == true) {
            try {
                owner.recipePublicationClient(origin)?.dispatch(slot.slot, slot.ownerUid)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Review refresh can safely retry this same slot.
            }
        }
    }
}
