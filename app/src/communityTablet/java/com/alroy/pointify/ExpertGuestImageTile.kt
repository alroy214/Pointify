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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val CREATOR_PROOF_CACHE_SIZE = 64
private const val THUMBNAIL_CACHE_SIZE = 8
private const val DETAIL_CACHE_SIZE = 4
private const val THUMBNAIL_MAX_SOURCE_SIDE = 512
private const val THUMBNAIL_TARGET_SIDE = 128

/** Per visible catalog snapshot; no disk cache or fetch for offscreen catalog entries. */
internal class ExpertGuestThumbnails(
    private val client: ExpertGuestSource,
    scope: CoroutineScope? = null
) {
    private val creatorProofs = ExpertCreatorProofCache(scope, client)
    val creatorSnapshot: Int get() = client.creatorSnapshot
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

    // Independent bounded proof work; never stalls image decoding on a waking server.
    suspend fun creatorProof(
        record: ExpertGuestRecipe,
        snapshot: Int = creatorSnapshot
    ): ExpertSourceCreator? = creatorProofs.getForSnapshot(record, snapshot)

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

/** Positive proof is scoped to the exact current catalog revision, never persisted. */
internal class ExpertCreatorProofCache(
    private val scope: CoroutineScope?,
    private val client: ExpertGuestSource
) {
    private data class Key(val revision: Int, val record: ExpertGuestRecipe)
    private class Flight(val work: Deferred<Result<ExpertSourceCreator?>>, var waiters: Int = 0)

    private val gate = Mutex()
    private val demand = Semaphore(8)
    private val permits = Semaphore(2)
    private val positive = LinkedHashMap<Key, ExpertSourceCreator>()
    private val inFlight = mutableMapOf<Key, Flight>()

    suspend fun get(record: ExpertGuestRecipe): ExpertSourceCreator? =
        getForSnapshot(record, client.creatorSnapshot)

    // Capture before queueing so delayed callers cannot invalidate newer snapshots.
    internal suspend fun getForSnapshot(
        record: ExpertGuestRecipe,
        revision: Int
    ): ExpertSourceCreator? = demand.withPermit {
        val key = Key(revision, record)
        if (scope == null) return@withPermit lookup(key)
        val flight = gate.withLock {
            if (client.creatorSnapshot != key.revision) return@withPermit null
            positive.keys.removeAll { it.revision != key.revision }
            val stale = inFlight.filterKeys { it.revision != key.revision }
            stale.values.forEach { it.work.cancel() }
            inFlight.keys.removeAll(stale.keys)
            positive[key]?.let { return@withPermit it }
            val shared = inFlight[key] ?: Flight(
                scope.async(start = CoroutineStart.LAZY) { guestRead { lookup(key) } }
            ).also { inFlight[key] = it }
            shared.waiters++
            shared.work.start()
            shared
        }
        try {
            val proof = flight.work.await().getOrThrow()
            gate.withLock {
                if (client.creatorSnapshot != key.revision) return@withLock null
                if (proof != null) {
                    positive[key] = proof
                    if (positive.size >
                        CREATOR_PROOF_CACHE_SIZE
                    ) {
                        positive.remove(positive.keys.first())
                    }
                }
                proof
            }
        } finally {
            withContext(NonCancellable) {
                gate.withLock {
                    flight.waiters--
                    // An older cancelled request must not remove its replacement.
                    if (flight.waiters == 0 && inFlight[key] === flight) {
                        inFlight.remove(key)
                        flight.work.cancel()
                    }
                }
            }
        }
    }

    private suspend fun lookup(key: Key): ExpertSourceCreator? = permits.withPermit {
        if (client.creatorSnapshot != key.revision) return@withPermit null
        client.creatorProof(key.record)?.takeIf {
            client.creatorSnapshot == key.revision && it.matches(key.record.id, key.record.digest)
        }
    }
}

/** A changed record or catalog revision synchronously clears stale UI proof. */
@Composable
internal fun rememberExpertCreatorProof(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    snapshot: Int,
    requested: Boolean
): Result<ExpertSourceCreator?>? {
    var proof by remember(thumbnails, record, snapshot, requested) {
        mutableStateOf<Result<ExpertSourceCreator?>?>(null)
    }
    LaunchedEffect(thumbnails, record, snapshot, requested) {
        if (requested) proof = guestRead { thumbnails.creatorProof(record, snapshot) }
    }
    return proof
}

@Composable
internal fun ExpertGuestImageTile(
    label: String,
    thumbnail: Result<Bitmap>?,
    open: () -> Unit,
    share: (() -> Unit)?,
    favorite: ExpertImageFavoriteAction? = null,
    creator: String? = null,
    creatorPending: Boolean = false,
    showAiBadge: Boolean = true,
    star: (@Composable () -> Unit)? = null
) {
    val verified = thumbnail?.isSuccess == true
    CommunityGalleryTile(
        title = label,
        creator = if (creatorPending && verified) {
            stringResource(R.string.expert_creator_verifying)
        } else {
            verifiedExpertCreatorLabel(creator, verified)
        },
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

@Composable
internal fun verifiedExpertCreatorLabel(creator: String?, mediaVerified: Boolean): String =
    creator?.takeIf { mediaVerified && it.isNotBlank() }
        ?: stringResource(com.alroy.pointify.community.R.string.community_creator_unknown)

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
