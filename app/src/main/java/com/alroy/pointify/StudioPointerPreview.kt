package com.alroy.pointify

import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerImageSource
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.recoverOperation
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PREVIEW_LIGHT_BG = Color(0xfff3f4f6)
private val PREVIEW_DARK_BG = Color(0xff202124)
private val PREVIEW_LIGHT_GRID = Color(0xffe0e2e5)
private val PREVIEW_DARK_GRID = Color(0xff333438)
private val PREVIEW_LIGHT_LABEL = Color(0xff546175)
private val PREVIEW_DARK_LABEL = Color(0xffc0c9da)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Hero(
    d: PointerDesign,
    images: LocalImages,
    wide: Boolean,
    labelTag: String? = null,
    headerActions: @Composable () -> Unit = {},
    tryAction: (@Composable () -> Unit)? = null,
    verifiedGenerated: Boolean = false
) {
    val imageSource = images.source(d.imageId)
    Card(
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
        ) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.ui_preview),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                headerActions()
                tryAction?.invoke()
            }
            PointerImagePreviews(d, images, wide)
            Text(
                if (d.imageId ==
                    null
                ) {
                    stringResource(
                        R.string.ui_pointer_size_summary,
                        d.shape.displayLabel(),
                        d.baseSizeDp.roundToInt()
                    )
                } else {
                    stringResource(
                        when {
                            verifiedGenerated -> R.string.ui_generated_size_summary
                            imageSource == PointerImageSource.Generated ->
                                R.string.ui_generated_size_summary
                            imageSource == PointerImageSource.Imported ->
                                R.string.ui_imported_size_summary
                            else -> R.string.ui_image_size_summary
                        },
                        d.baseSizeDp.roundToInt()
                    )
                },
                Modifier.padding(horizontal = 6.dp).then(
                    if (labelTag !=
                        null
                    ) {
                        Modifier.testTag(labelTag)
                    } else {
                        Modifier
                    }
                ),
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun PointerImagePreviews(d: PointerDesign, images: LocalImages, wide: Boolean) {
    val showPreviews: @Composable (Modifier) -> Unit = { motion ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(PREVIEW_LIGHT_BG, PREVIEW_DARK_BG).forEachIndexed { i, bg ->
                PointerPreviewPanel(d, images, wide, i, bg, Modifier.weight(1f), motion)
            }
        }
    }
    val controls = LocalStillImageCursorControls.current
    val design = d.validated()
    StillImageAnimation(
        animationKey(design),
        checked = controls?.selected(design),
        onCheckedChange = controls?.let { cursor ->
            { checked -> cursor.setSelected(design, checked) }
        },
        appliesToCursor = controls != null && LocalCursorAnimationAvailable.current,
        hotspotX = design.clickX,
        hotspotY = design.clickY,
        content = showPreviews
    )
}

@Composable
private fun PointerPreviewPanel(
    d: PointerDesign,
    images: LocalImages,
    wide: Boolean,
    i: Int,
    bg: Color,
    modifier: Modifier,
    motion: Modifier
) {
    Box(
        modifier.height(
            if (wide) 232.dp else 170.dp
        ).clip(RoundedCornerShape(20.dp)).background(bg),
        contentAlignment = Alignment.Center
    ) {
        PreviewGrid(i, Modifier.matchParentSize())
        val sizeModifier = Modifier.size(if (wide) 128.dp else 104.dp)
        if (d.microPointer) {
            PointerPreview(d.copy(microPointer = false), images, sizeModifier.then(motion))
            MicroPointerMarker(sizeModifier, d)
        } else {
            PointerPreview(d, images, sizeModifier.then(motion))
        }
        Text(
            if (i ==
                0
            ) {
                stringResource(R.string.ui_light)
            } else {
                stringResource(R.string.ui_dark)
            },
            Modifier.align(Alignment.BottomStart).padding(12.dp),
            color = if (i ==
                0
            ) {
                PREVIEW_LIGHT_LABEL
            } else {
                PREVIEW_DARK_LABEL
            },
            fontSize = 10.sp,
            letterSpacing = 1.sp
        )
    }
}

@Composable
private fun PreviewGrid(i: Int, modifier: Modifier) {
    Canvas(modifier) {
        val step = 24.dp.toPx()
        var x =
            step / 2
        while (x <
            size.width
        ) {
            var y =
                step / 2
            while (y <
                size.height
            ) {
                drawCircle(
                    if (i ==
                        0
                    ) {
                        PREVIEW_LIGHT_GRID
                    } else {
                        PREVIEW_DARK_GRID
                    },
                    radius = .8.dp.toPx(),
                    center = Offset(x, y)
                )
                y +=
                    step
            }
            x += step
        }
    }
}

@Composable
internal fun PointerPreview(d: PointerDesign, images: LocalImages, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, d, images) {
        value = withContext(Dispatchers.IO) {
            var source: android.graphics.Bitmap? = null
            try {
                recoverOperation(onFailure = { error ->
                    Log.w("Pointify", "Pointer preview rendering failed", error)
                    null
                }) {
                    source = images.get(d.imageId)
                    PointerRenderer.render(
                        d,
                        PointerLimits.PREVIEW_DENSITY,
                        source
                    ).bitmap.asImageBitmap()
                }
            } finally {
                source?.recycle()
            }
        }
    }
    val preview = bitmap
    if (preview != null) {
        Image(preview, stringResource(R.string.a11y_pointer_preview), modifier)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.ui_image_missing),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
