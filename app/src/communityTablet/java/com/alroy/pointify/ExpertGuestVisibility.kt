package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertGuestRecipe

@Composable
internal fun rememberVisibleExpertFeed(
    feed: ExpertGuestFeed,
    revision: Int,
    motion: CommunityMotion
): ExpertImagePager? {
    DisposableEffect(feed, motion) {
        feed.setVisibleMotion(motion)
        onDispose { feed.setVisibleMotion(null) }
    }
    val images = feed.images.takeIf { motion == CommunityMotion.IMAGES }
    LaunchedEffect(feed, images, revision) {
        if (images != null) images.refresh(revision) else feed.load(revision)
    }
    return images
}

@Composable
internal fun CloseUnavailableExpertDetail(
    recent: Result<List<ExpertGuestRecipe>>?,
    selected: ExpertGuestRecipe?,
    close: () -> Unit
) {
    LaunchedEffect(recent, selected) {
        selected?.let { item ->
            if (recent?.getOrNull()?.contains(item) != true) close()
        }
    }
}
