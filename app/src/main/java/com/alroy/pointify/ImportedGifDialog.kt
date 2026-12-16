package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.engine.CursorGif
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Imported animation is transient and never enters Expert publication or saved designs. */
internal val LocalImportedGifTrial =
    staticCompositionLocalOf<(suspend (CursorGif.Clip) -> Boolean)?> { null }

@Composable
internal fun ImportedGifDialog(clip: CursorGif.Clip, dismiss: () -> Unit) {
    val trial = LocalImportedGifTrial.current
    val scope = rememberCoroutineScope()
    var requesting by remember(clip) { mutableStateOf(false) }
    var failed by remember(clip) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.imported_gif_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ImportedGifPlayback(clip)
                Text(stringResource(R.string.imported_gif_local))
                if (failed) Text(stringResource(R.string.imported_gif_failed))
            }
        },
        confirmButton = {
            if (trial != null) {
                TextButton(
                    enabled = !requesting,
                    onClick = {
                        requesting = true
                        failed = false
                        scope.launch {
                            try {
                                if (trial(clip)) dismiss() else failed = true
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                requesting = false
                            }
                        }
                    },
                    modifier = Modifier.testTag("imported-gif-try")
                ) { Text(stringResource(R.string.imported_gif_try)) }
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) }
        }
    )
}

@Composable
private fun ImportedGifPlayback(clip: CursorGif.Clip) {
    val frames = remember(clip) {
        clip.frames.map { frame ->
            Bitmap.createBitmap(
                frame.pixels,
                clip.width,
                clip.height,
                Bitmap.Config.ARGB_8888
            ).asImageBitmap()
        }
    }
    var index by remember(clip) { mutableIntStateOf(0) }
    LaunchedEffect(clip) {
        while (true) {
            delay(clip.frames[index].delayMs)
            index = (index + 1) % frames.size
        }
    }
    Image(
        frames[index],
        stringResource(R.string.imported_gif_title),
        Modifier.size(112.dp).testTag("imported-gif-preview")
    )
}
