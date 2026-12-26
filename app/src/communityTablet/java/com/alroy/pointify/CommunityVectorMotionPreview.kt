package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.engine.encodeStudioAnimation
import com.alroy.pointify.engine.stillImagePointerFrames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityVectorMotionPreview(
    item: GalleryDesign,
    preview: @Composable (Modifier) -> Unit
) {
    val pointer = item.pointer
    if (item.hasImage || item.expertMime != null || pointer == null) {
        preview(Modifier.fillMaxSize())
        return
    }
    val context = LocalContext.current
    val launchGif = rememberGifDocumentLauncher { message ->
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }
    val design = remember(pointer) { pointer.toNativePointer() }
    var mode by remember(item.id, pointer) { mutableStateOf(CursorMotionMode.Off) }
    val enabled = mode != CursorMotionMode.Off
    var gif by remember(item.id, pointer, enabled) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(item.id, pointer, enabled) {
        if (enabled) {
            gif = withContext(Dispatchers.Default) {
                val clip =
                    stillImagePointerFrames(PointerRequest(design, 1f), null, bakeOpacity = true)
                encodeStudioAnimation(clip)
            }
        }
    }
    Column {
        StudioCursorMotionPreviews(
            designKey = item.id,
            selected = mode,
            onSelected = { mode = it },
            appliesToCursor = false,
            hotspotX = design.hotspotX,
            hotspotY = design.hotspotY,
            compactCard = true,
            cycleLabel = true
        ) { motion -> preview(Modifier.fillMaxSize().then(motion)) }
        gif?.let { bytes ->
            TextButton(onClick = { launchGif(bytes) }) {
                Text(stringResource(R.string.editor_export_animation))
            }
        }
    }
}
