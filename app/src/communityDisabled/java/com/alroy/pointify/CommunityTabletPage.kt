package com.alroy.pointify

import androidx.compose.runtime.Composable
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore

internal const val COMMUNITY_TABLET_ENABLED = false

@Composable
@Suppress("UNUSED_PARAMETER") // Common Preview route; absent outside Preview.
internal fun CommunityTabletPage(
    onExit: () -> Unit,
    publication: SavedPointer?,
    onPublicationHandled: () -> Unit,
    openMyShapes: Boolean,
    onMyShapesHandled: () -> Unit
) = Unit

internal val communityPublishShortcutAvailable: Boolean
    @Composable get() = false

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun CommunityHomeShowcase(open: () -> Unit) = Unit

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun CommunityStudioScope(
    store: StudioStore,
    images: LocalImages,
    content: @Composable () -> Unit
) = content()

@Composable
internal fun PreviewCloudBackup(content: @Composable () -> Unit) = content()

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun StudioBackgroundCommunityContent(visible: Boolean, content: @Composable () -> Unit) =
    content()

@Composable
internal fun studioCommunityAccountAvailable(): Boolean = COMMUNITY_TABLET_ENABLED

@Composable
internal fun StudioCommunityAccountAvatar() = Unit

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun StudioCommunityAccountPage(
    close: () -> Unit,
    openSettings: () -> Unit,
    accountBackup: @Composable () -> Unit,
    openMyShapes: () -> Unit
) = Unit

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun StudioCommunityHomeProfile(
    nearProfile: Boolean,
    openAccount: () -> Unit,
    openMyShapes: () -> Unit
) = Unit

@Composable
internal fun studioCommunityAccountNeedsSignIn(): Boolean = COMMUNITY_TABLET_ENABLED

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun StudioCommunityAccountLogin(close: () -> Unit) = Unit
