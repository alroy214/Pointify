package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityCursorActions
import com.alroy.pointify.community.CommunityGalleryTile
import com.alroy.pointify.community.firebase.ExpertGuestCredit
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val THUMBNAIL_CACHE_SIZE = 8
private const val DETAIL_CACHE_SIZE = 4
private const val THUMBNAIL_MAX_SOURCE_SIDE = 512
private const val THUMBNAIL_TARGET_SIDE = 128

/** Per visible catalog snapshot; no disk cache or fetch for offscreen catalog entries. */
internal class ExpertGuestThumbnails(private val client: ExpertGuestSource) {
    private val cache = LruCache<ExpertGuestRecipe, Bitmap>(THUMBNAIL_CACHE_SIZE)
    private val active = Semaphore(2)
    private val shareChecks = Semaphore(2)
    val starSnapshots = ExpertStarSnapshots()
    private val detailCache = LruCache<ExpertGuestRecipe, Drawable.ConstantState>(DETAIL_CACHE_SIZE)

    fun cachedThumbnail(record: ExpertGuestRecipe): Bitmap? = cache.get(record)

    fun cachedDetail(record: ExpertGuestRecipe): Drawable? = detailCache.get(record)?.newDrawable()

    suspend fun loadDetail(
        record: ExpertGuestRecipe,
        decode: suspend (ByteArray) -> Drawable
    ): Drawable = active.withPermit {
        cachedDetail(record) ?: decode(client.guest(record)).also { drawable ->
            drawable.constantState?.let { detailCache.put(record, it) }
        }
    }

    suspend fun credit(record: ExpertGuestRecipe): ExpertGuestCredit? =
        active.withPermit { client.credit(record) }

    // Creator requests have their own single-flight snapshot cache and
    // serialization. Never hold the artwork decoder/download permits.
    val creatorProofRevision: Long get() = client.creatorProofRevision
    val creatorReconciliationEpoch: Long get() = client.creatorReconciliationEpoch
    fun creatorProofCurrent(record: ExpertGuestRecipe, revision: Long): Boolean =
        client.creatorProofCurrent(record, revision)
    suspend fun creatorProof(record: ExpertGuestRecipe): ExpertCreatorReceipt? =
        client.creatorProof(record)

    val canonicalShareEnabled: Boolean get() = client.canonicalShareEnabled

    fun canonicalShareProjection(record: ExpertGuestRecipe): String? =
        if (canonicalShareEnabled) client.canonicalShareProjection(record) else null

    fun cachedCanonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator
    ): CanonicalExpertShareProof? =
        if (canonicalShareEnabled) client.cachedCanonicalShare(record, creator) else null

    suspend fun canonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator,
        refresh: Boolean = false
    ): CanonicalExpertShareProof? {
        if (!canonicalShareEnabled) return null
        return shareChecks.withPermit { client.canonicalShare(record, creator, refresh) }
    }

    fun websiteShareWitness(record: ExpertGuestRecipe): WebsiteExpertShareWitness? =
        client.websiteShareWitness(record)

    suspend fun websiteShareLink(
        record: ExpertGuestRecipe,
        witness: WebsiteExpertShareWitness
    ): String? = shareChecks.withPermit { client.websiteShareLink(record, witness) }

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
    creator: String? = null,
    creatorAvailability: ExpertCreatorAvailability = ExpertCreatorAvailability.Unknown,
    showAiBadge: Boolean = true,
    star: (@Composable () -> Unit)? = null
) {
    val verified = thumbnail?.isSuccess == true
    CommunityGalleryTile(
        title = label,
        creator = verifiedExpertCreatorLabel(creator, verified, creatorAvailability),
        onClick = open,
        clickModifier = Modifier.semantics {
            contentDescription = label
        }.testTag("community-expert-v2-entry"),
        preview = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ExpertThumbnail(thumbnail)
                if (verified && showAiBadge) {
                    Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { ExpertTrustedAiBadge() }
                }
            }
        },
        actions = if (favorite != null || share != null || star != null) {
            {
                CommunityCursorActions(
                    favorite = if (favorite != null) {
                        {
                            FavoriteSaveButton(
                                id = label,
                                favorite = favorite.label == R.string.expert_image_favorite_remove,
                                pending = null,
                                enabled = favorite.canRun(thumbnail?.isSuccess == true)
                            ) { favorite.run() }
                        }
                    } else {
                        null
                    },
                    share = if (share != null) {
                        {
                            CommunityShareButton(
                                label,
                                thumbnail?.isSuccess == true,
                                "expert-image-share"
                            ) {
                                share()
                            }
                        }
                    } else {
                        null
                    },
                    star = star
                )
            }
        } else {
            null
        }
    )
}

internal enum class ExpertCreatorAvailability { Unknown, Loading, Unavailable }

@Composable
internal fun verifiedExpertCreatorLabel(
    creator: String?,
    mediaVerified: Boolean,
    availability: ExpertCreatorAvailability = ExpertCreatorAvailability.Unknown
): String = creator?.takeIf { mediaVerified && it.isNotBlank() } ?: stringResource(
    when {
        mediaVerified && availability == ExpertCreatorAvailability.Loading ->
            R.string.expert_v2_creator_loading
        mediaVerified && availability == ExpertCreatorAvailability.Unavailable ->
            R.string.expert_v2_creator_unavailable
        else -> com.alroy.pointify.community.R.string.community_creator_unknown
    }
)

@Composable
private fun ExpertThumbnail(thumbnail: Result<Bitmap>?) {
    val bitmap = thumbnail?.getOrNull()
    when {
        bitmap != null -> Image(
            bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize().padding(12.dp).testTag("expert-image-thumbnail"),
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
