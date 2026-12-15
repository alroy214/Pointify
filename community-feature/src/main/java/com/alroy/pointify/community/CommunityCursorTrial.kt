package com.alroy.pointify.community

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/** A temporary hover-only override and its local controls; never alters the system cursor. */
data class CommunityCursorTrial(val hoverModifier: Modifier, val controls: @Composable () -> Unit)

val LocalCommunityCursorTrial =
    compositionLocalOf<(@Composable (GalleryDesign) -> CommunityCursorTrial?)?> { null }

/** Local, opt-in artwork preview; does not write or apply Community designs. */
val LocalCommunityMotionPreview =
    compositionLocalOf<(@Composable (GalleryDesign, @Composable (Modifier) -> Unit) -> Unit)?> {
        null
    }
