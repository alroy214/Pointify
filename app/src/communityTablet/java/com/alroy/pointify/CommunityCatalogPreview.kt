package com.alroy.pointify

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.Shape

/** Vector catalog thumbnails reuse the native renderer, without network reads or saving. */
@Composable
internal fun CommunityCatalogPreview(design: GalleryDesign, modifier: Modifier) {
    val bitmap = remember(design.pointer, design.hasImage) {
        if (design.hasImage) {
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
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bitmap == null) {
            Text(
                stringResource(R.string.ui_community_tab),
                style = MaterialTheme.typography.labelMedium
            )
        } else {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = design.title,
                modifier = Modifier.fillMaxSize().padding(24.dp)
            )
        }
    }
}
internal fun CommunityPointer.toNativePointer(): PointerDesign {
    val design = PointerDesign(
        shape = Shape.valueOf(shape),
        fill = fill,
        outline = outline,
        sizeDp = size.toFloat(),
        strokeDp = stroke.toFloat(),
        opacity = opacity.toFloat(),
        hotspotX = x.toFloat(),
        hotspotY = y.toFloat()
    )
    require(design == design.validated()) { "Invalid downloaded pointer bounds" }
    return design
}
