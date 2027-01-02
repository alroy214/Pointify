package com.alroy.pointify

import androidx.compose.runtime.Composable

@Composable
internal fun StudioFilteredCommunityPage(
    navigation: StudioNavigationState,
    publication: StudioPublication
) {
    val openMyShapes = navigation.page == Screen.Community &&
        navigation.scroll.pendingDetail == DetailAnchor.MyCommunityShapes
    CommunityTabletPage(
        navigation::back,
        publication.design,
        publication::clear,
        openMyShapes = openMyShapes,
        onMyShapesHandled = {
            if (navigation.scroll.pendingDetail == DetailAnchor.MyCommunityShapes) {
                navigation.scroll.completeDetailAnchor()
            }
        }
    )
}
