package com.alroy.pointify

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.Shape

/** Vector catalog thumbnails reuse the native renderer, without network reads or saving. */
private const val CATALOG_PREVIEW_PADDING_FRACTION = .18f

@Composable
internal fun CommunityCatalogPreview(design: GalleryDesign, modifier: Modifier) {
    val bitmap = remember(design.pointer, design.hasImage, design.expertMime) {
        if (design.hasImage || design.expertMime != null) {
            null
        } else {
            design.pointer?.let { pointer ->
                runCatching {
                    PointerRenderer.render(pointer.toNativePointer(), PointerLimits.PREVIEW_DENSITY)
                        .bitmap
                }.getOrNull()
            }
        }
    }
    DisposableEffect(bitmap) {
        onDispose { bitmap?.recycle() }
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        if (bitmap == null) {
            Text(
                design.expertMime?.substringAfter('/')?.uppercase(java.util.Locale.ROOT)
                    ?: stringResource(R.string.ui_community_tab),
                style = MaterialTheme.typography.labelMedium
            )
        } else {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = design.title,
                modifier = Modifier.fillMaxSize().padding(
                    minOf(24.dp, minOf(maxWidth, maxHeight) * CATALOG_PREVIEW_PADDING_FRACTION)
                )
            )
        }
    }
}

@Composable
internal fun LocalCandidateImage(candidate: NativeCommunityPreview) {
    val animation = candidate.animation
    if (animation != null) {
        CommunityAnimationPreview(animation, candidate.title)
        return
    }
    val rendered = remember(candidate) {
        val bytes = candidate.imageCopy()
        val bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (candidate.exactRaster) {
            requireNotNull(bitmap)
        } else {
            try {
                val design = candidate.design.copy(imageId = bitmap?.let { "local-preview" })
                PointerRenderer.render(design, PointerLimits.PREVIEW_DENSITY, bitmap).bitmap
            } finally {
                bitmap?.recycle()
            }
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
