package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alroy.pointify.engine.CursorGif
import kotlinx.coroutines.delay

@Composable
internal fun CommunityAnimationPreview(clip: CursorGif.Clip, title: String) {
    val frames = remember(clip) {
        clip.frames.map { frame ->
            Bitmap.createBitmap(frame.pixels, clip.width, clip.height, Bitmap.Config.ARGB_8888)
        }
    }
    DisposableEffect(frames) { onDispose { frames.forEach(Bitmap::recycle) } }
    var index by remember(clip) { mutableIntStateOf(0) }
    LaunchedEffect(clip) {
        while (true) {
            delay(clip.frames[index].delayMs)
            index = (index + 1) % frames.size
        }
    }
    Image(
        bitmap = frames[index].asImageBitmap(),
        contentDescription = title,
        modifier = Modifier.size(96.dp).testTag("community-local-animation-preview")
    )
}
