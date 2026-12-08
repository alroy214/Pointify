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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Explicitly opened controller bundle; the caller owns disposal and identity invalidation. */
data class CommunityHostControllers(
    val gallery: CommunityViewModel,
    val transfer: CommunityTransferController,
    val ownPublications: OwnPublicationsController,
    val moderation: CommunityModerationController,
)

/** Account is separate from admission. Opening the gallery never grants membership. */
@Composable
fun CommunityHostRoute(
    account: CommunityAccountController,
    googleAvailable: Boolean,
    session: CommunityHostControllers?,
    onOpenGallery: () -> Unit,
    onCloseGallery: () -> Unit,
    onExit: () -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    openFailed: Boolean = false,
) {
    val state by account.state.collectAsState()
    Column(modifier.fillMaxSize()) {
        if (session == null || state.status != CommunityAccountStatus.VERIFIED) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Card(
                        modifier = Modifier.fillMaxWidth().animateContentSize(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        ),
                    ) {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.community_welcome),
                                style = MaterialTheme.typography.headlineMedium)
                            Text(stringResource(R.string.community_welcome_description),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                        CommunityAccountRoute(account, googleAvailable)
                    }
                    if (state.status == CommunityAccountStatus.VERIFIED && !state.busy) {
                        Button(onClick = onOpenGallery, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.community_open_gallery))
                        }
                        if (openFailed) Text(stringResource(R.string.community_error_access))
                    }
                    TextButton(onClick = onExit) { Text(stringResource(R.string.community_leave)) }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End) {
                FilledTonalButton(onClick = onCloseGallery) { Text(stringResource(R.string.community_account)) }
            }
            CommunityGalleryRoute(session, onCloseGallery, preview, Modifier.weight(1f))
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
