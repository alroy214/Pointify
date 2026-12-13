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
import androidx.compose.material3.Button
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

// Rendering is provided by the studio adapter. Never apply a pointer here.
@Composable
fun CommunityDesignDetails(
    state: GalleryState,
    onBack: () -> Unit,
    onOpenLocalPreview: (String) -> Unit,
    onReport: (String) -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    onViewCreator: ((String) -> Unit)? = null,
    socialContent: @Composable (GalleryDesign) -> Unit = {},
    allowReport: Boolean = true,
    creator: CreatorProfile? = null,
    hasRatingAction: Boolean = false,
) {
    val design = selectedDesign(state)
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.community_back)) }
        if (design == null || state.loadState != GalleryLoadState.Ready) {
            Text(stringResource(R.string.community_design_unavailable))
        } else {
            Card(
                modifier = Modifier.fillMaxWidth().height(200.dp),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    preview(design, Modifier.fillMaxSize())
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(design.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                if (allowReport) DesignOptions(design.id, onReport)
            }
            if (onViewCreator != null || design.creatorName.isNotBlank()) {
                DesignCreatorRow(design, creator, onViewCreator, preview)
            }
            Text(stringResource(design.category.labelResource()))
            if (!hasRatingAction) {
                Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating))
            }
            if (design.description.isNotBlank()) Text(design.description)
            Button(onClick = { onOpenLocalPreview(design.id) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.community_preview_design))
            }
            Text(stringResource(R.string.community_preview_notice))
            socialContent(design)
        }
    }
}

@Composable
private fun DesignCreatorRow(
    design: GalleryDesign,
    profile: CreatorProfile?,
    onViewCreator: ((String) -> Unit)?,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
) {
    val matching = profile?.takeIf { it.id == design.creatorId }
    val handle = publicHandle(matching?.handle).ifBlank {
        design.creatorName.ifBlank { stringResource(R.string.community_creator_identity) }
    }
    val openLabel = stringResource(R.string.community_creator_open_creations)
    val action = if (onViewCreator == null) Modifier else
        Modifier.clickable(onClickLabel = openLabel) { onViewCreator(design.creatorId) }
    Row(
        Modifier.fillMaxWidth().testTag("community-detail-creator").then(action).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CommunityAvatarIcon(matching?.avatar ?: CommunityAvatar(), preview, Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(handle, style = MaterialTheme.typography.titleSmall)
            if (onViewCreator != null) Text(openLabel, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DesignOptions(id: String, onReport: (String) -> Unit) {
    var open by remember(id) { mutableStateOf(false) }
    val label = stringResource(R.string.community_detail_options)
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = label }) {
            Text("⋯", style = MaterialTheme.typography.titleLarge)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.community_report_design)) },
                onClick = { open = false; onReport(id) })
        }
    }
}
