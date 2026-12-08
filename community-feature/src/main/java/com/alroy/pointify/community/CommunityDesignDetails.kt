package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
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
            Text(design.title, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.community_by_creator, design.creatorName))
            if (onViewCreator != null) {
                TextButton(onClick = { onViewCreator(design.creatorId) }) {
                    Text(stringResource(R.string.community_view_creator))
                }
            }
            Text(stringResource(design.category.labelResource()))
            Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating))
            if (design.description.isNotBlank()) Text(design.description)
            Button(onClick = { onOpenLocalPreview(design.id) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.community_open_preview))
            }
            Text(stringResource(R.string.community_preview_notice))
            socialContent(design)
            if (allowReport) TextButton(onClick = { onReport(design.id) }) {
                Text(stringResource(R.string.community_report_design))
            }
        }
    }
}
