package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val THUMBNAIL_CACHE_SIZE = 8
private const val THUMBNAIL_MAX_SOURCE_SIDE = 512
private const val THUMBNAIL_TARGET_SIDE = 128

/** Per visible catalog snapshot; no disk cache or fetch for offscreen catalog entries. */
internal class ExpertGuestThumbnails(private val client: ExpertRecipePublicationClient) {
    private val cache = LruCache<ExpertGuestRecipe, Bitmap>(THUMBNAIL_CACHE_SIZE)
    private val active = Semaphore(2)

    suspend fun verifiedPng(record: ExpertGuestRecipe): ByteArray {
        require(record.mime == "image/png")
        return active.withPermit { client.guest(record) }
    }

    suspend fun load(record: ExpertGuestRecipe): Bitmap = active.withPermit {
        cache.get(record) ?: run {
            require(record.mime == "image/png")
            val bytes = client.guest(record)
            withContext(Dispatchers.Default) { decodeGuestThumbnail(bytes) }.also {
                cache.put(record, it)
            }
        }
    }
}

internal fun guestPngBounds(bytes: ByteArray): BitmapFactory.Options {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outMimeType == "image/png")
    require(bounds.outWidth in 1..THUMBNAIL_MAX_SOURCE_SIDE)
    require(bounds.outHeight in 1..THUMBNAIL_MAX_SOURCE_SIDE)
    return bounds
}

internal fun decodeGuestThumbnail(bytes: ByteArray): Bitmap {
    val bounds = guestPngBounds(bytes)
    val options = BitmapFactory.Options().apply {
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        inSampleSize = (side / THUMBNAIL_TARGET_SIDE).coerceAtLeast(1)
    }
    return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
}

@Composable
internal fun ExpertGuestImageTile(
    label: String,
    thumbnail: Result<Bitmap>?,
    open: () -> Unit,
    share: (() -> Unit)?,
    favorite: ExpertImageFavoriteAction? = null,
    star: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = Modifier.width(120.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.fillMaxWidth().size(96.dp)
                    .clickable(role = Role.Button, onClick = open)
                    .semantics { contentDescription = label }
                    .testTag("community-expert-v2-entry"),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = thumbnail?.getOrNull()
                when {
                    bitmap != null -> Image(
                        bitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(72.dp).testTag("expert-image-thumbnail"),
                        contentScale = ContentScale.Fit
                    )
                    thumbnail == null -> CircularProgressIndicator(
                        modifier = Modifier.size(24.dp).testTag("expert-image-thumbnail-loading")
                    )
                    else -> Text(
                        stringResource(R.string.expert_v2_media_unavailable),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            star?.invoke()
            if (favorite != null) {
                TextButton(
                    onClick = favorite.run,
                    enabled = favorite.canRun(thumbnail?.isSuccess == true)
                ) {
                    Text(stringResource(favorite.label))
                }
            }
            if (share != null) {
                TextButton(
                    onClick = share,
                    enabled = thumbnail?.isSuccess == true,
                    modifier = Modifier.testTag("expert-image-share")
                ) {
                    Text(stringResource(R.string.ui_share))
                }
            }
        }
    }
}
