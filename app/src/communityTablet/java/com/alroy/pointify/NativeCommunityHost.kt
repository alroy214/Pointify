package com.alroy.pointify

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.community.CommunityGallerySkeleton
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.CommunityOwnDesignBadge
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryLoadState
import com.alroy.pointify.community.LocalCommunityCursorTrial
import com.alroy.pointify.community.LocalCommunityMotionPreview
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.HttpsExpertPublicCatalogSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.LocalExpertDraftPublication
import com.alroy.pointify.designer.LocalStageCommunityExpertRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalNativeCommunityHost = compositionLocalOf<NativeHostState?> { null }
private val LocalNativeExpertGuestFeed = compositionLocalOf<ExpertGuestFeed?> { null }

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
            config?.takeIf { it.expertMediaEnabled }?.let { ExpertCommunityShelf() },
            config?.expertPublicationOrigin?.takeIf { config.expertRecipeQueueEnabled },
            firestoreExpertVisibilityEnabled = config?.firestoreExpertVisibilityEnabled == true,
            firestoreExpertImagePagingEnabled = config?.firestoreExpertImagePagingEnabled == true
        )
    }
    MountNativeCommunitySession(activity, config, state)
    MountCommunityAccountSession(state)
    val expertFeed = rememberCommunitySessionFeed(state)
    MountCommunityForegroundReconciliation(state, expertFeed)
    val canShareRecipe = config?.expertRecipeQueueEnabled == true &&
        state.recipePublicationOrigin != null && state.owner != null
    ProvideCommunityStudioLocals(
        state,
        expertFeed,
        available = config != null && activity != null,
        canShareRecipe = canShareRecipe,
        content = content
    )
}

@Composable
private fun MountCommunityAccountSession(state: NativeHostState) {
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
private fun rememberCommunitySessionFeed(state: NativeHostState): ExpertGuestFeed {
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

private const val COMMUNITY_RECONCILE_INTERVAL_MS = 120_000L
private const val COMMUNITY_RECONCILE_TIMEOUT_MS = 25_000L

@Composable
private fun MountCommunityForegroundReconciliation(
    state: NativeHostState,
    expertFeed: ExpertGuestFeed
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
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
private fun ProvideCommunityStudioLocals(
    state: NativeHostState,
    expertFeed: ExpertGuestFeed,
    available: Boolean,
    canShareRecipe: Boolean,
    content: @Composable () -> Unit
) {
    val savedState by state.store.states.collectAsStateWithLifecycle(initialValue = null)
    val savedProfiles = savedState?.saved.orEmpty()
    val libraryLabels = linkedLibraryLabels(state, savedProfiles)
    val currentProfiles = savedProfiles.associateBy { it.id }
    val recipeShare = if (canShareRecipe) state::openExpertShare else null
    CompositionLocalProvider(
        LocalNativeCommunityHost provides state.takeIf { available },
        LocalNativeExpertGuestFeed provides expertFeed,
        LocalBeginStudioVectorShare provides state::beginVectorShare,
        LocalRetryStudioPublication provides state::retryPublication,
        LocalStudioExpertReceipt provides
            { profile -> rememberExactExpertStudioReceipt(state, profile) },
        LocalStudioCommunityStatus provides
            { profile, expert -> StudioCommunityStatus(state, profile, expert) },
        LocalStudioEditorCommunityState provides { profile, exact ->
            editorVectorCommunityState(state, profile, exact)
                ?: editorExpertCommunityState(state, profile, exact)
        },
        LocalPublishedLibraryResolver provides { profiles ->
            val controller = state.controllers?.ownPublications
            DisposableEffect(controller) {
                state.librarySurfaceVisible = true
                controller?.setLibraryVisible(true)
                onDispose {
                    state.librarySurfaceVisible = false
                    controller?.setLibraryVisible(false)
                }
            }
            val exactIds = profiles.filter { currentProfiles[it.id] == it }.map { it.id }.toSet()
            libraryLabels.filterKeys { it in exactIds }
        },
        LocalExpertDraftPublication provides state::draftPublication,
        LocalStageCommunityExpertRecipe provides recipeShare,
        content = {
            PreviewStudioBackupTree(state.images, content)
            MountOwnerStudioShares(state)
        }
    )
}

@Composable
private fun MountOwnerStudioShares(state: NativeHostState) {
    val owner = state.owner ?: return
    if (!owner.deletionInProcess.collectAsStateWithLifecycle().value) {
        MountBackgroundStudioShares(state, owner)
    }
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
                    regularPublicationOrigin = config.regularPublicationOrigin,
                    enableRegularDurableWake = config.regularDurableWakeEnabled,
                    enableOwnerExpertCatalog = config.ownerExpertCatalogEnabled,
                    ownerExpertReadOrigin = config.ownerExpertReadOrigin,
                    enablePublicExpertAvatar = config.publicExpertAvatarEnabled,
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
            if (state.failed) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = onExit) {
                        Text(stringResource(R.string.community_host_unavailable))
                    }
                }
            } else {
                CommunityGallerySkeleton()
            }
        } else {
            val deletionInProcess by owner.deletionInProcess.collectAsStateWithLifecycle()
            if (deletionInProcess) {
                NativePendingDeletionPanel(owner, onExit)
                return@Surface
            }
            Column(Modifier.fillMaxSize()) {
                val feed = LocalNativeExpertGuestFeed.current ?: return@Column
                val account by owner.account.state.collectAsStateWithLifecycle()
                val uid = owner.expertSubmissionOwner()
                val stars =
                    remember(owner, uid, account.status) { uid?.let(owner::expertImageStars) }
                CommunityHostRoute(
                    account = owner.account,
                    googleAvailable = owner.googleAvailable,
                    session = state.controllers,
                    onOpenGallery = state::openGallery,
                    onExit = onExit,
                    useStudioBack = true,
                    preview = { design, modifier ->
                        MixedCommunityCatalogPreview(owner, design, modifier)
                    },
                    modifier = Modifier.weight(1f),
                    openFailed = state.failed,
                    showAccountEntry = false,
                    motionCatalog = { motion ->
                        ExpertGuestGallery(feed, state.guestExpertRevision, motion, stars)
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
    val needsConfirmation by owner.deletionNeedsReauthentication.collectAsStateWithLifecycle()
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
    if (design.expertMime != null) return
    val gallery = state.controllers?.gallery ?: return
    val ui by gallery.state.collectAsStateWithLifecycle()
    if (owner.verifiedViewerOwns(design.creatorId)) CommunityOwnDesignBadge()
    ShowcaseActions(design, state, gallery, ui, inGallery = true) {
        CommunityPublicVectorShare(design, state, enabled = !ui.gallery.refreshing)
    }
}

@Composable
private fun NativeCommunityDetailFavorite(state: NativeHostState, design: GalleryDesign) {
    val gallery = state.controllers?.gallery ?: return
    val ui by gallery.state.collectAsStateWithLifecycle()
    CommunityFavoriteAction(
        design,
        state,
        ui.gallery.loadState == GalleryLoadState.Ready && !ui.gallery.refreshing,
        useVisibleVector = true
    )
}
