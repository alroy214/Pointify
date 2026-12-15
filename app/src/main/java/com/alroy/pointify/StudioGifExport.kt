package com.alroy.pointify

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.engine.encodeStudioAnimation
import com.alroy.pointify.engine.stillImagePointerFrames
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun rememberStudioGifExport(
    draft: PointerDesign,
    images: LocalImages,
    enabled: Boolean,
    onMessage: (String) -> Unit
): (() -> Unit)? {
    val selected = LocalStillImageCursorControls.current?.selected(draft) == true
    var bytes by remember(draft, images, selected) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(draft, images, selected) {
        if (selected) bytes = prepareStudioAnimation(draft, images)
    }
    val launch = rememberGifDocumentLauncher(onMessage)
    val ready = bytes
    return if (enabled && ready != null) ({ launch(ready) }) else null
}

@Composable
internal fun rememberGifDocumentLauncher(onMessage: (String) -> Unit): (ByteArray) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    val launcher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/gif")
        ) { uri ->
            val snapshot = pending
            pending = null
            if (uri != null && snapshot != null) {
                scope.launch {
                    val message = try {
                        withContext(Dispatchers.IO) {
                            val output = context.contentResolver.openOutputStream(uri, "wt")
                                ?: throw IOException("Could not open selected document")
                            output.use { it.write(snapshot) }
                        }
                        R.string.editor_download_saved
                    } catch (_: IOException) {
                        R.string.status_image_export_failed
                    } catch (_: SecurityException) {
                        R.string.status_image_export_failed
                    }
                    onMessage(context.getString(message))
                }
            }
        }
    return { gif ->
        if (pending == null) {
            pending = gif
            try {
                launcher.launch("Pointify.gif")
            } catch (_: ActivityNotFoundException) {
                pending = null
                onMessage(context.getString(R.string.status_image_export_failed))
            }
        }
    }
}

private suspend fun prepareStudioAnimation(draft: PointerDesign, images: LocalImages): ByteArray? =
    withContext(Dispatchers.Default) {
        val image = images.get(draft.imageId)
        if (draft.imageId != null && image == null) return@withContext null
        try {
            // The native animation produces a fixed-size frame and ignores request density.
            val clip =
                stillImagePointerFrames(
                    PointerRequest(draft, density = 1f),
                    image,
                    bakeOpacity = true
                )
            encodeStudioAnimation(clip)
        } finally {
            image?.recycle()
        }
    }
