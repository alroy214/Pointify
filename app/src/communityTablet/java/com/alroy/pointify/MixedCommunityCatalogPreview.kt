package com.alroy.pointify

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** New detail composition performs a fresh public visibility- and digest-checked read. */
@Composable
internal fun MixedCommunityCatalogPreview(
    host: FirebaseCommunityHostSession,
    design: GalleryDesign,
    modifier: Modifier
) {
    if (design.nativeExpertDigest == null) {
        CommunityCatalogPreview(design, modifier)
        return
    }
    val media by produceState<Result<Drawable>?>(null, host, design) {
        value = null
        try {
            val bytes = host.nativeOwnerCatalogMedia(design)
            val mime = requireNotNull(design.expertMime)
            val drawable = withContext(Dispatchers.Default) {
                requireNotNull(decodeExpertCommunityMedia(bytes, mime)).also {
                    if (mime == "image/gif") require(it is AnimatedImageDrawable)
                }
            }
            value = Result.success(drawable)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
            value = Result.failure(failure)
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val result = media
        when {
            result == null -> CircularProgressIndicator()
            result.isSuccess -> RecipeDrawable(result.getOrThrow(), design.title)
            else -> Text(stringResource(R.string.expert_v2_media_unavailable))
        }
    }
}
