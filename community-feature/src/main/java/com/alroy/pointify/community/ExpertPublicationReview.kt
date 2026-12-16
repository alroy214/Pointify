package com.alroy.pointify.community

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer

/** Review exactly the normalized bytes selected for publication, never the generation prompt. */
@Composable
internal fun rememberExpertReviewDrawable(media: CommunityExpertMedia?): Drawable? = remember(media) {
    if (media == null) null else runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(media.bytesCopy()))
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                require(info.mimeType == media.mime &&
                    info.size.width == media.canvasWidth && info.size.height == media.canvasHeight)
                decoder.setOnPartialImageListener { false }
            }
    }.getOrNull()
}

@Composable
internal fun ExpertPublicationReview(drawable: Drawable?) {
    val description = stringResource(R.string.community_expert_media_review)
    if (drawable == null) {
        Text(stringResource(R.string.community_expert_publication_unavailable))
        return
    }
    DisposableEffect(drawable) {
        onDispose { (drawable as? AnimatedImageDrawable)?.stop() }
    }
    AndroidView(
        factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        modifier = Modifier.size(112.dp),
        update = { image ->
            image.contentDescription = description
            if (image.drawable !== drawable) {
                image.setImageDrawable(drawable)
                (drawable as? AnimatedImageDrawable)?.start()
            }
        }
    )
}
