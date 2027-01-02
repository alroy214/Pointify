package com.alroy.pointify.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One controller bundle per account or signed-out session. */
data class CommunityHostControllers(
    val gallery: CommunityViewModel,
    val transfer: CommunityTransferController,
    val ownPublications: OwnPublicationsController,
    val moderation: CommunityModerationController,
    val profile: CommunityProfileController? = null
)

/** Explicitly entering the Community detail page is the opt-in to reading the catalog. */
@Composable
fun CommunityHostRoute(
    account: CommunityAccountController,
    googleAvailable: Boolean,
    session: CommunityHostControllers?,
    onOpenGallery: () -> Unit,
    onExit: () -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    openFailed: Boolean = false,
    designActions: (@Composable (GalleryDesign) -> Unit)? = null,
    expertPublisher: (@Composable () -> Unit)? = null,
    useStudioBack: Boolean = false,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)? = null,
    detailShare: (@Composable (GalleryDesign) -> Unit)? = null,
    motionCatalog: (@Composable (CommunityMotion) -> Unit)? = null,
    publicationMotion: CommunityMotion? = null,
    showAccountEntry: Boolean = true,
) {
    val state by account.state.collectAsStateWithLifecycle()
    // No background access: this effect is scoped to the explicitly opened tab.
    // Never repeatedly retry a failed open; the user can retry deliberately.
    LaunchedEffect(account, state.status, state.busy, session) {
        if (!state.busy && session == null && !openFailed) onOpenGallery()
    }
    var profileOpen by remember(account) { mutableStateOf(false) }
    val canOpenProfile = showAccountEntry && state.status == CommunityAccountStatus.VERIFIED
    val showingProfile = profileOpen && canOpenProfile
    val backFromProfile: () -> Unit = {
        val profile = session?.profile
        when {
            profile?.state?.value?.sources != null -> profile.closePicker()
            profile?.state?.value?.editing == true -> profile.cancelEdit()
            else -> profileOpen = false
        }
    }
    BackHandler(enabled = showingProfile, onBack = backFromProfile)

    key(session) {
        val galleryState = rememberSaveableStateHolder()
        Column(modifier.fillMaxSize().padding(top = 4.dp)) {
            if (showingProfile) {
                CommunityProfilePage(
                    session = session?.takeIf { it.gallery.canInteract },
                    account = state,
                    preview = preview,
                    onPublish = {
                        profileOpen = false
                        session?.gallery?.openPublish()
                    },
                    onSignOut = {
                        profileOpen = false
                        account.signOut()
                    },
                )
            } else {
                if (canOpenProfile) {
                    CommunityProfileEntry(
                        profile = session?.profile,
                        preview = preview,
                        enabled = !state.busy,
                        onOpen = { profileOpen = true },
                        modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp),
                    )
                } else if (showAccountEntry) {
                    CommunityAccountEntry(account, googleAvailable, Modifier.align(Alignment.End))
                }
                if (session != null && !state.busy && !openFailed &&
                    state.status == CommunityAccountStatus.VERIFIED && session.gallery.canInteract
                ) {
                    val galleryUi by session.gallery.state.collectAsStateWithLifecycle()
                    if (galleryUi.screen == CommunityScreen.GALLERY) {
                        androidx.compose.material3.TextButton(
                            onClick = session.moderation::openHiddenCreators,
                            modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp)
                                .testTag("community-gallery-hidden-creators"),
                        ) { Text(stringResource(R.string.community_hidden_creators)) }
                    }
                }
                when {
                    session != null -> galleryState.SaveableStateProvider("discover") {
                        CommunityGalleryRoute(
                            session,
                            onExit,
                            preview,
                            Modifier.weight(1f),
                            designActions,
                            expertPublisher,
                            useStudioBack,
                            detailFavorite,
                            detailShare,
                            motionCatalog,
                            publicationMotion,
                        )
                    }
                    openFailed -> {
                        Column(
                            Modifier.weight(1f).fillMaxWidth()
                                .verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CommunityStatusCard(
                                stringResource(R.string.community_load_failed),
                                stringResource(R.string.community_action_failed),
                                onOpenGallery
                            )
                        }
                    }
                    else -> {
                        CommunityGallerySkeleton(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CommunityGalleryRoute(
    session: CommunityHostControllers,
    onExit: () -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier,
    designActions: (@Composable (GalleryDesign) -> Unit)?,
    expertPublisher: (@Composable () -> Unit)?,
    useStudioBack: Boolean,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)?,
    detailShare: (@Composable (GalleryDesign) -> Unit)?,
    motionCatalog: (@Composable (CommunityMotion) -> Unit)?,
    publicationMotion: CommunityMotion?,
) {
    val canInteract = session.gallery.canInteract
    val ui by session.gallery.state.collectAsStateWithLifecycle()
    CommunityTransferRoute(
        gallery = session.gallery,
        transfer = session.transfer,
        onExit = onExit,
        onReportDesign = { session.moderation.chooseReport(ReportTarget(it)) },
        preview = preview,
        modifier = modifier,
        onViewCreator = if (canInteract) session.moderation::openCreator else null,
        allowPublish = canInteract,
        designActions = designActions,
        useStudioBack = useStudioBack,
        detailFavorite = detailFavorite,
        detailShare = detailShare,
        motionCatalog = motionCatalog,
        publicationMotion = publicationMotion,
        galleryFooter = {
            if (ui.collection == CatalogCollection.EXPERT) {
                if (canInteract) expertPublisher?.invoke()
            }
        }
    )
    CommunityModerationDialogs(session.moderation, preview, detailFavorite, detailShare)
}

@Composable
private fun CommunityProfileEntry(
    profile: CommunityProfileController?,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    enabled: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier,
) {
    val profileState = profile?.state?.collectAsStateWithLifecycle()?.value
    val savedAvatar = profileState?.saved?.avatar
    val label = stringResource(R.string.community_my_profile)
    IconButton(
        onClick = onOpen,
        enabled = enabled,
        modifier = modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        CommunityAvatarIcon(
            savedAvatar ?: CommunityAvatar(),
            preview,
            Modifier.size(36.dp).clearAndSetSemantics { },
        )
    }
}

@Composable
private fun CommunityProfilePage(
    session: CommunityHostControllers?,
    account: CommunityAccountUi,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    onPublish: (() -> Unit)?,
    onSignOut: () -> Unit,
    settingsLabel: String? = null,
    onSettings: () -> Unit = {},
    privacy: CommunityAccountPrivacyGateway? = null,
    embedded: Boolean = false,
    retryProfile: (() -> Unit)? = null,
    expandableDesigns: Boolean = false,
    accountBackup: (@Composable () -> Unit)? = null,
    onDiscoverMyShapes: (() -> Unit)? = null,
) {
    val compact = !embedded && expandableDesigns
    val profile = session?.profile
    val container = if (embedded) Modifier.fillMaxWidth() else Modifier.fillMaxSize()
    val body = if (embedded) Modifier.fillMaxWidth() else {
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
    }
    Box(container, contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).then(body).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
        ) {
            if (!embedded && (!compact || profile == null)) {
                Text(stringResource(R.string.community_my_profile), style = MaterialTheme.typography.headlineSmall)
            }
            if (embedded || profile != null) {
                Card(
                    modifier = Modifier.fillMaxWidth().testTag("community-account-profile-card"),
                    shape = MaterialTheme.shapes.extraLarge,
                    border = if (embedded || compact) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        Modifier.padding(if (compact) 12.dp else 16.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp),
                    ) {
                        if (embedded || compact) {
                            Text(
                                stringResource(R.string.community_my_profile),
                                style = MaterialTheme.typography.headlineSmall,
                            )
                        }
                        profile?.let { CommunityProfilePanel(it, preview) }
                    }
                }
            }
            AccountActionGroup(compact && session != null, "community-account-community-actions") {
                if (session != null) {
                    if (expandableDesigns) {
                        ExpandableAccountDesigns(session.ownPublications, preview, onDiscoverMyShapes)
                    } else {
                        OwnPublicationsSection(session.ownPublications, onPublish, preview, onDiscoverMyShapes)
                    }
                } else {
                    Text(stringResource(R.string.community_load_failed))
                    if (retryProfile != null) {
                        OutlinedButton(onClick = retryProfile) {
                            Text(stringResource(R.string.community_retry))
                        }
                    }
                }
                if (session != null) {
                    if (compact) {
                        AccountActionRow(
                            stringResource(R.string.community_hidden_creators),
                            session.moderation::openHiddenCreators,
                            Modifier.testTag("community-hidden-creators"),
                        )
                    } else {
                        OutlinedButton(
                            onClick = session.moderation::openHiddenCreators,
                            modifier = Modifier.fillMaxWidth().testTag("community-hidden-creators"),
                        ) { Text(stringResource(R.string.community_hidden_creators)) }
                    }
                    CommunityModerationDialogs(session.moderation, preview)
                }
            }
            if (!embedded) accountBackup?.invoke()
            AccountActionGroup(compact, "community-account-management-actions") {
                if (settingsLabel != null) {
                    if (compact) {
                        AccountActionRow(settingsLabel, onSettings, Modifier.testTag("community-account-settings"))
                    } else {
                        OutlinedButton(
                            onClick = onSettings,
                            modifier = Modifier.testTag("community-account-settings"),
                        ) { Text(settingsLabel) }
                    }
                }
                if (privacy != null) androidx.compose.runtime.key(privacy) {
                    CommunityAccountPrivacyPanel(privacy, compact)
                }
                if (account.failed) {
                    Text(stringResource(R.string.community_account_failed), color = MaterialTheme.colorScheme.error)
                }
                if (compact) {
                    AccountActionRow(stringResource(R.string.community_sign_out), onSignOut, enabled = !account.busy)
                } else {
                    OutlinedButton(onClick = onSignOut, enabled = !account.busy) {
                        Text(stringResource(R.string.community_sign_out))
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountActionGroup(compact: Boolean, tag: String, content: @Composable () -> Unit) {
    if (compact) {
        Card(
            modifier = Modifier.fillMaxWidth().testTag(tag),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) { content() }
        }
    } else {
        content()
    }
}

@Composable
internal fun AccountActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth()) {
        Text(label, Modifier.fillMaxWidth())
    }
}

@Composable
private fun ExpandableAccountDesigns(
    controller: OwnPublicationsController,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    onDiscoverMyShapes: (() -> Unit)?,
) {
    var expanded by rememberSaveable(controller) { mutableStateOf(false) }
    AccountActionRow(
        stringResource(if (expanded) R.string.community_close else R.string.community_my_designs),
        { expanded = !expanded },
        Modifier.testTag("community-account-designs"),
    )
    if (expanded) OwnPublicationsSection(
        controller, onPublish = null, preview = preview, onDiscoverMyShapes = onDiscoverMyShapes,
    )
}

/** Account management remains available even when the catalog cannot be loaded. */
@Composable
fun CommunityAccountDestination(
    account: CommunityAccountController,
    googleAvailable: Boolean,
    session: CommunityHostControllers?,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    close: () -> Unit,
    settingsLabel: String?,
    onSettings: () -> Unit,
    privacy: CommunityAccountPrivacyGateway? = null,
    embedded: Boolean = false,
    retryProfile: (() -> Unit)? = null,
    expandableDesigns: Boolean = false,
    accountBackup: (@Composable () -> Unit)? = null,
    onDiscoverMyShapes: (() -> Unit)? = null,
) {
    val state by account.state.collectAsStateWithLifecycle()
    val editable = session?.takeIf { it.gallery.canInteract }
    BackHandler(enabled = !embedded) {
        val profile = editable?.profile
        when {
            profile?.state?.value?.sources != null -> profile.closePicker()
            profile?.state?.value?.editing == true -> profile.cancelEdit()
            else -> close()
        }
    }
    if (state.status == CommunityAccountStatus.VERIFIED) {
        CommunityProfilePage(
            editable,
            state,
            preview,
            onPublish = null,
            onSignOut = account::signOut,
            settingsLabel = settingsLabel,
            onSettings = onSettings,
            privacy = privacy,
            embedded = embedded,
            retryProfile = retryProfile,
            expandableDesigns = expandableDesigns,
            accountBackup = accountBackup,
            onDiscoverMyShapes = onDiscoverMyShapes,
        )
    } else {
        CommunityAccountRoute(
            account,
            googleAvailable,
            if (embedded) Modifier.fillMaxWidth() else
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            privacy = privacy,
        )
    }
}

@Composable
fun CommunityNavigationAvatar(
    profile: CommunityProfileController?,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = profile?.state?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(profile) { profile?.loadLocalAvatarPreview() }
    CommunityAvatarIcon(
        state?.saved?.avatar ?: CommunityAvatar(),
        preview,
        modifier.clearAndSetSemantics { },
    )
}
