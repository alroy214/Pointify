package com.alroy.pointify

import android.graphics.BitmapFactory
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.StudioStore

/** Only compiled into the explicit Community integration Preview. */
internal val communityPage: (@Composable (StudioStore, LocalImages, () -> Unit) -> Unit)? =
    { store, images, exit -> CommunityPage(store, images, exit) }

@Composable
private fun CommunityPage(store: StudioStore, images: LocalImages, exit: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val config = remember(context) { loadPreviewCommunityConfig(context) }
    if (config != null && activity != null) {
        NativeCommunityHost(activity, config, store, images, exit)
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.community_host_closed))
        }
    }
}

@Composable
internal fun LocalCandidateImage(candidate: NativeCommunityPreview) {
    val rendered = remember(candidate) {
        val bytes = candidate.imageCopy()
        val bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        try {
            val design = candidate.design.copy(imageId = bitmap?.let { "local-preview" })
            PointerRenderer.render(design, PointerLimits.PREVIEW_DENSITY, bitmap).bitmap
        } finally {
            bitmap?.recycle()
        }
    }
    DisposableEffect(rendered) {
        onDispose { rendered.recycle() }
    }
    Image(
        bitmap = rendered.asImageBitmap(),
        contentDescription = candidate.title,
        modifier = Modifier.size(96.dp).testTag("community-local-preview")
    )
}
