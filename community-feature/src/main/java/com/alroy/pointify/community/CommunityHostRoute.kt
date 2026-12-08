package com.alroy.pointify.community

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** One controller bundle per verified identity; server rules remain authoritative. */
data class CommunityHostControllers(
    val gallery: CommunityViewModel,
    val transfer: CommunityTransferController,
    val ownPublications: OwnPublicationsController,
    val moderation: CommunityModerationController,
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
    var accountOpen by remember(session) { mutableStateOf(false) }
    // No background access: this effect is scoped to the explicitly opened tab.
    // Never repeatedly retry a failed open; the user can retry deliberately.
    LaunchedEffect(account, verified, state.busy, session) {
        if (verified && !state.busy && session == null && !openFailed) onOpenGallery()
    }
    Column(modifier.fillMaxSize().padding(top = 4.dp)) {
        if (!verified) {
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
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.community_discover),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f))
                FilledTonalIconButton(onClick = { accountOpen = true }) {
                    Icon(painterResource(R.drawable.ic_community_account),
                        contentDescription = stringResource(R.string.community_account))
                }
            }
            if (session != null) {
                CommunityGalleryRoute(session, onExit, preview, Modifier.weight(1f))
            } else if (openFailed) {
                Box(Modifier.padding(16.dp)) {
                    CommunityStatusCard(
                        stringResource(R.string.community_load_failed),
                        stringResource(R.string.community_action_failed),
                        onOpenGallery,
                    )
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            }
            if (accountOpen) {
                AlertDialog(
                    onDismissRequest = { accountOpen = false },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            CommunityAccountRoute(account, googleAvailable)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { accountOpen = false }) {
                            Text(stringResource(R.string.community_close))
                        }
                    },
                )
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
) {
    var own by remember(session) { mutableStateOf(false) }
    if (own) {
        OwnPublicationsPanel(session.ownPublications, onBack = { own = false }, modifier)
    } else {
        CommunityTransferRoute(
            gallery = session.gallery,
            transfer = session.transfer,
            onExit = onExit,
            onReportDesign = { session.moderation.chooseReport(ReportTarget(it)) },
            onReportComment = { design, author ->
                session.moderation.chooseReport(ReportTarget(design, author))
            },
            preview = preview,
            modifier = modifier,
            onViewCreator = session.moderation::openCreator,
            onMyDesigns = { own = true },
        )
        CommunityModerationDialogs(session.moderation)
    }
}
