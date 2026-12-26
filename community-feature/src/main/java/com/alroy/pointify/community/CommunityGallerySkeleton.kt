package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val INITIAL_PLACEHOLDERS = 4

@Composable
fun CommunityGallerySkeleton(modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("community-initial-loading")
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
        columns = GridCells.Adaptive(CommunityGalleryTileWidth),
        verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
        horizontalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
    ) {
        items(INITIAL_PLACEHOLDERS) { GalleryPlaceholder() }
    }
}
