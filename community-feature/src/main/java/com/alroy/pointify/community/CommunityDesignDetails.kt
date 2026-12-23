package com.alroy.pointify.community

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// Rendering is provided by the studio adapter. Never apply a pointer here.
@Composable
fun CommunityDesignDetails(
    state: GalleryState,
    onBack: () -> Unit,
    onReport: (String) -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    onViewCreator: ((String) -> Unit)? = null,
    socialContent: @Composable (GalleryDesign) -> Unit = {},
    allowReport: Boolean = true,
    creator: CreatorProfile? = null,
    hasRatingAction: Boolean = false,
    showInlineBack: Boolean = true
) {
    val design = selectedDesign(state)
    val back = onBack.takeIf { showInlineBack }
    if (design == null || state.loadState != GalleryLoadState.Ready) {
        CommunityDetailPage(null, back, artwork = {}, modifier = modifier)
        return
    }
    val trial = LocalCommunityCursorTrial.current?.invoke(design)
    val motion = LocalCommunityMotionPreview.current
    val renderPreview: @Composable (Modifier) -> Unit = { previewModifier ->
        CommunityPreviewFrame(trial?.hoverModifier ?: Modifier) {
            preview(design, previewModifier)
        }
    }
    CommunityDetailPage(
        title = communityDesignTitle(design),
        onBack = back,
        artwork = {
            if (motion == null) renderPreview(Modifier.fillMaxSize()) else motion(design, renderPreview)
        },
        modifier = modifier,
        creator = { DesignCreatorRow(design, creator, onViewCreator, preview) },
        options = if (allowReport) {
            { DesignOptions(design.id, onReport) }
        } else {
            null
        },
        metadata = {
            Text(stringResource(design.category.labelResource()))
            if (!hasRatingAction) {
                Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating))
            }
            if (design.description.isNotBlank()) Text(design.description)
            trial?.controls?.invoke()
        },
        actions = { socialContent(design) },
    )
}

/** Layout shared by independently verified Regular and Expert media adapters. */
@Composable
fun CommunityDetailPage(
    title: String?,
    onBack: (() -> Unit)?,
    artwork: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    creator: (@Composable () -> Unit)? = null,
    options: (@Composable () -> Unit)? = null,
    metadata: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
            .testTag("community-detail-page"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack) {
                Text(stringResource(R.string.community_back))
            }
        }
        if (title == null) {
            Text(stringResource(R.string.community_design_unavailable))
        } else {
            artwork()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                options?.invoke()
            }
            creator?.invoke()
            metadata()
            actions()
        }
    }
}

@Composable
fun CommunityPreviewFrame(hoverModifier: Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Box(
            Modifier.fillMaxSize().then(hoverModifier),
            contentAlignment = Alignment.Center
        ) { content() }
    }
}

@Composable
private fun DesignCreatorRow(
    design: GalleryDesign,
    profile: CreatorProfile?,
    onViewCreator: ((String) -> Unit)?,
    preview: @Composable (GalleryDesign, Modifier) -> Unit
) {
    val matching = profile?.takeIf { it.id == design.creatorId }
    val name = publicCreatorDescription(matching?.displayName)
        .ifBlank { communityCreatorDescription(design) }
    val openCreator = onViewCreator?.takeIf { design.creatorId.isNotBlank() }
    CommunityDetailCreatorLine(
        name = name,
        onOpen = openCreator?.let { open -> { open(design.creatorId) } },
        avatar = { CommunityAvatarIcon(matching?.avatar ?: CommunityAvatar(), preview, Modifier.size(40.dp)) },
    )
}

/** A creator label only becomes a link when the adapter supplies a verified internal route. */
@Composable
fun CommunityDetailCreatorLine(
    name: String,
    onOpen: (() -> Unit)? = null,
    avatar: (@Composable () -> Unit)? = null,
) {
    val openLabel = stringResource(R.string.community_creator_open_creations)
    val action = if (onOpen == null) {
        Modifier
    } else {
        Modifier.clickable(onClickLabel = openLabel, onClick = onOpen)
    }
    Row(
        Modifier.fillMaxWidth().testTag("community-detail-creator").then(action).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        avatar?.invoke()
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (onOpen != null) Text(openLabel, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DesignOptions(id: String, onReport: (String) -> Unit) {
    var open by remember(id) { mutableStateOf(false) }
    val label = stringResource(R.string.community_detail_options)
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.semantics {
                contentDescription =
                    label
            }
        ) {
            Text("⋯", style = MaterialTheme.typography.titleLarge)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.community_report_design)) },
                onClick = {
                    open = false
                    onReport(id)
                }
            )
        }
    }
}
