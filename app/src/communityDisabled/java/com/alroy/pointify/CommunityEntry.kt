package com.alroy.pointify

import androidx.compose.runtime.Composable
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal val communityPage: (@Composable (StudioStore, LocalImages, () -> Unit) -> Unit)? = null

internal val communityHomePage: (@Composable (() -> Unit) -> Unit)? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun CommunityStudioScope(
    communityVisible: Boolean,
    store: StudioStore,
    images: LocalImages,
    content: @Composable () -> Unit
) {
    content()
}
