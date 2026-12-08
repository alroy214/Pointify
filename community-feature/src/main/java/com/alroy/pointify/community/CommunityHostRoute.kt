package com.alroy.pointify.community

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** One controller bundle per verified identity; server rules remain authoritative. */
data class CommunityHostControllers(
    val gallery: CommunityViewModel,
    val transfer: CommunityTransferController,
    val ownPublications: OwnPublicationsController,
    val moderation: CommunityModerationController,
    val profile: CommunityProfileController? = null,
    val guest: Boolean = false,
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
) {
    val state by account.state.collectAsState()
    val verified = state.status == CommunityAccountStatus.VERIFIED
    val browse = state.status != CommunityAccountStatus.UNVERIFIED
    // No background access: this effect is scoped to the explicitly opened tab.
    // Never repeatedly retry a failed open; the user can retry deliberately.
    LaunchedEffect(account, browse, state.busy, session) {
        if (browse && !state.busy && session == null && !openFailed) onOpenGallery()
    }
    Column(modifier.fillMaxSize().padding(top = 4.dp)) {
        if (!browse || (!verified && openFailed)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 480.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.community_welcome),
                        style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.community_welcome_description),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                    Card(modifier = Modifier.fillMaxWidth().animateContentSize(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        )) {
                        CommunityAccountRoute(account, googleAvailable)
                    }
                }
            }
        } else {
            if (session != null) {
                CommunityGalleryRoute(session, account, googleAvailable, onExit, preview, Modifier.weight(1f))
            } else if (openFailed) {
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CommunityStatusCard(
                        stringResource(R.string.community_load_failed),
                        stringResource(R.string.community_action_failed),
                        onOpenGallery,
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                    ) {
                        CommunityAccountRoute(account, googleAvailable)
                    }
                }
            } else {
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
    account: CommunityAccountController,
    googleAvailable: Boolean,
    onExit: () -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier,
) {
    CommunityTransferRoute(
        gallery = session.gallery,
        transfer = session.transfer,
        onExit = onExit,
        onReportDesign = { session.moderation.chooseReport(ReportTarget(it)) },
        preview = preview,
        modifier = modifier,
        onViewCreator = if (session.guest) null else session.moderation::openCreator,
        allowPublish = !session.guest,
        galleryFooter = {
            if (!session.guest) OwnPublicationsSection(session.ownPublications, session.gallery::openPublish)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    session.profile?.let { CommunityProfilePanel(it, preview) }
                    CommunityAccountRoute(account, googleAvailable)
                }
            }
        },
    )
    CommunityModerationDialogs(session.moderation)
}
