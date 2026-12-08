package com.alroy.pointify.community

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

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
        Row {
            TextButton(onClick = onExit) { Text(stringResource(R.string.community_leave)) }
            if (session != null) TextButton(onClick = onCloseGallery) {
                Text(stringResource(R.string.community_account))
            }
        }
        if (session == null || state.status != CommunityAccountStatus.VERIFIED) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                CommunityAccountRoute(account, googleAvailable)
                if (state.status == CommunityAccountStatus.VERIFIED && !state.busy) {
                    TextButton(onClick = onOpenGallery) {
                        Text(stringResource(R.string.community_open_gallery))
                    }
                    if (openFailed) Text(stringResource(R.string.community_error_access))
                }
            }
        } else {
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
