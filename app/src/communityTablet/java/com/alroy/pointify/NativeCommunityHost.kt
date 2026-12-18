package com.alroy.pointify

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.CommunityOwnDesignBadge
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import com.alroy.pointify.community.LocalCommunityCursorTrial
import com.alroy.pointify.community.LocalCommunityMotionPreview
import com.alroy.pointify.community.firebase.ExpertRecipeSubmission
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.HttpsExpertPublicCatalogSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    val owner = state.owner
    val account = owner?.account?.state?.collectAsState()?.value
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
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
    val canShareRecipe = config?.expertRecipeQueueEnabled == true &&
        state.recipePublicationOrigin != null && owner != null
    val recipeShare = if (canShareRecipe) state::openExpertShare else null
    CompositionLocalProvider(
        LocalNativeCommunityHost provides state.takeIf { config != null && activity != null },
        LocalBeginStudioVectorShare provides state::beginVectorShare,
        LocalPublishedLibraryResolver provides { profiles -> linkedLibraryLabels(state, profiles) },
        LocalStageCommunityExpertRecipe provides recipeShare,
        content = {
            PreviewStudioBackupTree(images, content)
            state.owner?.let { owner ->
                if (!owner.deletionInProcess.collectAsState().value) {
                    MountExpertCommunityPublication(state, owner)
                    MountExplicitVectorShare(state, owner)
                }
            }
        }
    )
}

@Composable
private fun PreviewStudioBackupTree(images: LocalImages, content: @Composable () -> Unit) {
    PreviewCloudBackup {
        val connected = LocalNamedCursorCloudGateway.current != null &&
            rememberValidatedNetwork(LocalContext.current)
        NamedCursorSyncHost(images, online = connected) {
            PrivateCursorAutomaticRestore(content)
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
                state.owner?.closeGallery()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(owner, lifecycleState) {
        owner?.setAccountVisibilityForeground(lifecycleState.isAtLeast(Lifecycle.State.STARTED))
    }
}

@Composable
private fun MountNativeCommunitySession(
    activity: android.app.Activity?,
    config: PreviewCommunityConfig?,
    state: NativeHostState
) {
    // This source set exists only in the explicitly installed Community Preview.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reconciliation = rememberCoroutineScope()
    if (activity != null && config != null) {
        DisposableEffect(activity, config, state, lifecycle) {
            val previewApplication = activity.application as? PointifyCommunityPreviewApplication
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
                    nativeSparkApplication = previewApplication?.nativeSparkErasure,
                    onSessionInvalidated = state::clearGallery
                )
            }.getOrNull()
            state.failed = state.owner == null
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    reconciliation.launch { state.owner?.reconcileAcceptedDeletion() }
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                state.owner?.close()
                state.owner = null
                state.clearGallery()
            }
        }
    }
}

@Composable
internal fun NativeCommunityHost(state: NativeHostState, onExit: () -> Unit) {
    CompositionLocalProvider(
        LocalCommunityCursorTrial provides {
            rememberCommunityCursorTrial(it)
        },
        LocalCommunityMotionPreview provides { item, preview ->
            CommunityVectorMotionPreview(item, preview)
        }
    ) {
        NativeCommunityHostContent(state, onExit)
    }
}

@Composable
private fun NativeCommunityHostContent(state: NativeHostState, onExit: () -> Unit) {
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
            val deletionInProcess by owner.deletionInProcess.collectAsState()
            if (deletionInProcess) {
                NativePendingDeletionPanel(owner, onExit)
                return@Surface
            }
            Column(Modifier.fillMaxSize()) {
                val feed = rememberExpertGuestFeed(state.recipePublicationOrigin)
                CommunityHostRoute(
                    account = owner.account,
                    googleAvailable = owner.googleAvailable,
                    session = state.controllers,
                    onOpenGallery = state::openGallery,
                    onExit = onExit,
                    useStudioBack = true,
                    preview = { design, modifier -> CommunityCatalogPreview(design, modifier) },
                    modifier = Modifier.weight(1f),
                    openFailed = state.failed,
                    showAccountEntry = false,
                    motionCatalog = { motion ->
                        ExpertGuestGallery(feed, state.guestExpertRevision, motion)
                    },
                    designActions = { design -> NativeCommunityCardActions(owner, state, design) },
                    detailFavorite = { design -> NativeCommunityDetailFavorite(state, design) },
                    detailShare = { design -> CommunityPublicVectorShare(design, state) }
                )
            }
        }
    }
}

@Composable
internal fun NativePendingDeletionPanel(owner: FirebaseCommunityHostSession, onExit: () -> Unit) {
    val needsConfirmation by owner.deletionNeedsReauthentication.collectAsState()
    val askPassword = needsConfirmation && owner.pendingDeletionRequiresPassword()
    val scope = rememberCoroutineScope()
    var password by remember(owner, needsConfirmation) { mutableStateOf("") }
    var busy by remember(owner) { mutableStateOf(false) }
    var failed by remember(owner) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.community_host_deletion_in_process))
            if (needsConfirmation) {
                Text(stringResource(R.string.community_host_deletion_reauth))
                if (askPassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        enabled = !busy,
                        label = { Text(stringResource(R.string.community_host_deletion_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
                TextButton(
                    enabled = !busy && (!askPassword || password.isNotEmpty()),
                    onClick = {
                        val submitted = password.takeIf { askPassword }
                        password = ""
                        busy = true
                        failed = false
                        scope.launch {
                            try {
                                failed = !owner.resumePendingDeletion(submitted)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.community_host_deletion_resume))
                }
                if (failed) Text(stringResource(R.string.community_host_deletion_reauth_failed))
            }
            TextButton(onClick = onExit, enabled = !busy) {
                Text(stringResource(R.string.community_host_back_to_studio))
            }
        }
    }
}

@Composable
private fun NativeCommunityCardActions(
    owner: FirebaseCommunityHostSession,
    state: NativeHostState,
    design: GalleryDesign
) {
    val gallery = state.controllers?.gallery ?: return
    val ui by gallery.state.collectAsState()
    if (owner.verifiedViewerOwns(design.creatorId)) CommunityOwnDesignBadge()
    ShowcaseActions(design, state, gallery, ui, inGallery = true) {
        CommunityPublicVectorShare(design, state, enabled = !ui.gallery.refreshing)
    }
}

@Composable
private fun NativeCommunityDetailFavorite(state: NativeHostState, design: GalleryDesign) {
    val gallery = state.controllers?.gallery ?: return
    val ui by gallery.state.collectAsState()
    CommunityFavoriteAction(
        design,
        state,
        ui.gallery.loadState == GalleryLoadState.Ready && !ui.gallery.refreshing,
        useVisibleVector = true
    )
}

@Composable
private fun MountExpertCommunityPublication(
    state: NativeHostState,
    owner: FirebaseCommunityHostSession
) {
    val candidate = state.pendingExpertRecipe?.takeIf { it.publishRequested } ?: return
    val origin = state.recipePublicationOrigin ?: return
    val account by owner.account.state.collectAsState()
    val expectedOwner = state.expertShareOwner
    val client =
        remember(owner, origin, account.status, expectedOwner) {
            owner.recipePublicationClient(origin)
        }
    ExplicitDesignShareDialog(
        request = candidate,
        allowed = client != null && expectedOwner != null && owner.ownsExpertSlot(expectedOwner),
        startPending = state.expertShareStartPending,
        onStarted = { state.expertShareStartPending = false },
        onClose = {
            if (state.pendingExpertRecipe === candidate) {
                state.pendingExpertRecipe = null
                state.expertShareStartPending = false
                state.expertShareOwner = null
            }
        }
    ) {
        check(
            state.pendingExpertRecipe === candidate && expectedOwner != null &&
                owner.ownsExpertSlot(expectedOwner)
        )
        val publisher = requireNotNull(client)
        state.bridge.saveOwnExpertRecipe(candidate)
        val slot = owner.submitExpertRecipe(
            ExpertRecipeSubmission(
                candidate.recipe.tokens(),
                candidate.recipe.seed,
                animated = false
            ),
            expectedOwner = expectedOwner
        )
        val retained = state.lastExpertReceipt?.takeIf {
            it.slot == slot &&
                it.recipe?.recipe == candidate.recipe
        }
        val submission =
            retained ?: NativeExpertReceipt(slot, candidate).also { state.lastExpertReceipt = it }
        publishExactExpertReceipt(
            publisher,
            submission,
            checkNotNull(candidate.localSource).previewBytes()
        )
        state.guestExpertRevision += 1
    }
}

@Composable
private fun MountExplicitVectorShare(state: NativeHostState, owner: FirebaseCommunityHostSession) {
    val context = LocalContext.current
    val request = state.pendingVectorShare ?: return
    val uid = request.uid
    ExplicitDesignShareDialog(
        request = request,
        allowed = uid != null && owner.ownsExpertSlot(uid),
        startPending = !request.started,
        retryAllowed = false,
        onStarted = { request.started = true },
        onClose = { if (state.pendingVectorShare === request) state.pendingVectorShare = null }
    ) {
        checkNotNull(uid)
        check(state.pendingVectorShare === request && owner.ownsExpertSlot(uid))
        val source = checkNotNull(state.bridge.reviewStudioVector(request.profile))
        check(owner.ownsExpertSlot(uid))
        val key = NativeVectorShareKey(uid, source.id)
        if (key !in state.publishedVectorShares) {
            val transfer = checkNotNull(state.controllers).transfer
            check(state.attemptedVectorShares.add(key)) { "Verify the previous Community share" }
            state.activeVectorShare = request
            try {
                val published = transfer.publishExplicitOwnedShape(source)
                state.publishedVectorShares.add(key)
                if (owner.ownsExpertSlot(uid) && published.incarnation != null) {
                    savePublishedLibraryLink(context, uid, request.profile.id, source.id, published)
                    state.libraryLinkRevision += 1
                }
            } finally {
                if (state.activeVectorShare === request) state.activeVectorShare = null
            }
        }
    }
}
