package com.alroy.pointify

import androidx.compose.runtime.Composable
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal const val COMMUNITY_TABLET_ENABLED = false

@Composable
@Suppress("UNUSED_PARAMETER") // Common Preview route; absent outside Preview.
internal fun CommunityTabletPage(store: StudioStore, images: LocalImages) = Unit

@Composable
internal fun PreviewCloudBackup(content: @Composable () -> Unit) = content()
