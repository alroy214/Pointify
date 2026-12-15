package com.alroy.pointify.community

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showInlineBack) {
            TextButton(onClick = onBack) {
                Text(stringResource(R.string.community_back))
            }
        }
        if (design == null || state.loadState != GalleryLoadState.Ready) {
            Text(stringResource(R.string.community_design_unavailable))
        } else {
            val trial = LocalCommunityCursorTrial.current?.invoke(design)
            val motion = LocalCommunityMotionPreview.current
            val previewFrame = if (motion ==
                null
            ) {
                Modifier.height(200.dp)
            } else {
                Modifier.heightIn(min = 200.dp)
            }
            Card(
                modifier = Modifier.fillMaxWidth().then(previewFrame),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Box(
                    Modifier.fillMaxSize().then(trial?.hoverModifier ?: Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    if (motion == null) {
                        preview(design, Modifier.fillMaxSize())
                    } else {
                        motion(design) { modifier -> preview(design, modifier) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    communityDesignTitle(design),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall
                )
                if (allowReport) DesignOptions(design.id, onReport)
            }
            DesignCreatorRow(design, creator, onViewCreator, preview)
            Text(stringResource(design.category.labelResource()))
            if (!hasRatingAction) {
                Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating))
            }
            if (design.description.isNotBlank()) Text(design.description)
            trial?.controls?.invoke()
            socialContent(design)
        }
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
    val openLabel = stringResource(R.string.community_creator_open_creations)
    val openCreator = onViewCreator?.takeIf { design.creatorId.isNotBlank() }
    val action = if (openCreator == null) {
        Modifier
    } else {
        Modifier.clickable(onClickLabel = openLabel) { openCreator(design.creatorId) }
    }
    Row(
        Modifier.fillMaxWidth().testTag(
            "community-detail-creator"
        ).then(action).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CommunityAvatarIcon(matching?.avatar ?: CommunityAvatar(), preview, Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (openCreator != null) Text(openLabel, style = MaterialTheme.typography.bodySmall)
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
