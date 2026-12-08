package com.alroy.pointify

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Detail viewport owns measurement and anchor scrolling, not navigation state. */
@Composable
internal fun StudioDetailLayout(
    modifier: Modifier,
    scroll: ScrollState,
    requestedAnchor: DetailAnchor?,
    onAnchorReached: () -> Unit,
    wide: Boolean,
    compact: Boolean,
    content: @Composable ((DetailAnchor) -> Modifier) -> Unit
) {
    var viewport by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val anchors = remember { mutableStateMapOf<DetailAnchor, LayoutCoordinates>() }
    fun anchor(name: DetailAnchor): Modifier =
        Modifier.testTag("detail-${name.key}").onGloballyPositioned { anchors[name] = it }

    val destination = requestedAnchor?.let { anchors[it] }
    val coordinates = viewport
    LaunchedEffect(requestedAnchor, destination, coordinates, scroll.maxValue) {
        if (requestedAnchor == DetailAnchor.Top) {
            scroll.scrollTo(0)
            onAnchorReached()
        } else if (
            requestedAnchor != null && scroll.maxValue != Int.MAX_VALUE
        ) {
            if (destination?.isAttached != true || coordinates?.isAttached != true) {
                return@LaunchedEffect
            }
            val offset =
                coordinates.localPositionOf(destination, Offset.Zero).y.roundToInt() + scroll.value
            scroll.scrollTo(offset.coerceIn(0, scroll.maxValue))
            onAnchorReached()
        }
    }
    Box(modifier.onGloballyPositioned { viewport = it }) {
        Column(
            modifier = Modifier.fillMaxSize()
                .testTag("studio-detail-scroll")
                .verticalScroll(scroll)
                .padding(
                    horizontal = if (wide && !compact) 32.dp else 16.dp,
                    vertical = if (compact) 10.dp else 18.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp)
        ) {
            content(::anchor)
        }
    }
}
