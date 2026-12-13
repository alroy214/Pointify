package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
    motionCatalog: (@Composable (CommunityMotion) -> Unit)? = null,
    publicationMotion: CommunityMotion? = null,
) {
    val state by account.state.collectAsState()
    // No background access: this effect is scoped to the explicitly opened tab.
    // Never repeatedly retry a failed open; the user can retry deliberately.
    LaunchedEffect(account, state.status, state.busy, session) {
        if (!state.busy && session == null && !openFailed) onOpenGallery()
    }
    Column(modifier.fillMaxSize().padding(top = 4.dp)) {
        CommunityAccountEntry(account, googleAvailable, Modifier.align(Alignment.End))
        when {
            session != null -> {
                CommunityGalleryRoute(
                    session,
                    onExit,
                    preview,
                    Modifier.weight(1f),
                    designActions,
                    expertPublisher,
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
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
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
    motionCatalog: (@Composable (CommunityMotion) -> Unit)?,
    publicationMotion: CommunityMotion?,
) {
    val canInteract = session.gallery.canInteract
    val ui by session.gallery.state.collectAsState()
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
        motionCatalog = motionCatalog,
        publicationMotion = publicationMotion,
        galleryFooter = {
            if (ui.collection == CatalogCollection.EXPERT) {
                if (canInteract) expertPublisher?.invoke()
            }
            if (canInteract) {
                OwnPublicationsSection(
                    session.ownPublications,
                    session.gallery::openPublish
                )
            }
            session.profile?.let { profile ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CommunityProfilePanel(profile, preview)
                    }
                }
            }
        }
    )
    CommunityModerationDialogs(session.moderation, preview)
}
