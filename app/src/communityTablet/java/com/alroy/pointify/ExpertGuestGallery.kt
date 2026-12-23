package com.alroy.pointify

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CatalogOrder
import com.alroy.pointify.community.CommunityDiscoveryHeader
import com.alroy.pointify.community.CommunityDiscoverySearchField
import com.alroy.pointify.community.CommunityGalleryTileGap
import com.alroy.pointify.community.CommunityGalleryTileWidth
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertGuestCredit
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import com.alroy.pointify.community.firebase.readExpertGuestCandidateKind
import com.alroy.pointify.community.firebase.readExpertGuestCandidates
import com.alroy.pointify.community.firebase.readExpertGuestCredit
import com.alroy.pointify.community.firebase.readExpertGuestImagePage
import com.alroy.pointify.community.firebase.readExpertGuestPng
import com.alroy.pointify.community.firebase.readExpertGuestRecipe
import com.alroy.pointify.community.firebase.resolveExpertGuestPageAssets
import com.alroy.pointify.engine.CursorGif
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

internal fun CommunityMotion.acceptsTrustedArt(mime: String): Boolean = when (this) {
    CommunityMotion.SHAPES -> false
    CommunityMotion.IMAGES -> mime == "image/png"
    CommunityMotion.ANIMATED -> mime == "image/gif"
}

internal interface ExpertGuestSource {
    val canShare: Boolean
    suspend fun recent(): List<ExpertGuestRecipe>
    suspend fun guest(record: ExpertGuestRecipe): ByteArray
    suspend fun credit(record: ExpertGuestRecipe): ExpertGuestCredit? = null
    fun publicMediaLink(record: ExpertGuestRecipe): String
}

private class HostedExpertGuestSource(private val client: ExpertRecipePublicationClient) :
    ExpertGuestSource {
    override val canShare = true
    override suspend fun recent() = client.recent()
    override suspend fun guest(record: ExpertGuestRecipe) = client.guest(record)
    override fun publicMediaLink(record: ExpertGuestRecipe) = client.publicMediaLink(record)
}

internal class FirestoreExpertGuestSource : ExpertGuestSource {
    override val canShare = false
    private var active: Map<ExpertGuestRecipe, String> = emptyMap()

    override suspend fun recent(): List<ExpertGuestRecipe> = coroutineScope {
        active = emptyMap()
        val candidates = readExpertGuestCandidates()
        val visible = candidates.chunked(4).flatMap { group ->
            group.map { opaqueId ->
                async { readExpertGuestCandidateKind(opaqueId)?.let { opaqueId to it } }
            }.awaitAll().filterNotNull()
        }
        check(candidates.isEmpty() || visible.isNotEmpty())
        val experts = visible.filter { it.second == "expert" }
        val records = experts.chunked(4).flatMap { group ->
            group.map { (opaqueId, _) ->
                async { readExpertGuestRecipe(opaqueId)?.let { it to opaqueId } }
            }.awaitAll().filterNotNull()
        }
        check(experts.isEmpty() || records.isNotEmpty())
        check(records.map { it.first.id }.toSet().size == records.size)
        active = records.toMap()
        records.map { it.first }
    }

    suspend fun page(cursor: String?, acceptNext: (String) -> Boolean = { true }): ExpertImagePage =
        coroutineScope {
            val page = readExpertGuestImagePage(cursor)
            require(page.next?.let(acceptNext) != false)
            val records = resolveExpertGuestPageAssets(page.ids)
            if (cursor == null) active = emptyMap()
            require(records.none { (recipe, _) -> active.keys.any { it.id == recipe.id } })
            active = active + records
            ExpertImagePage(records.map { it.first }, page.next)
        }

    override suspend fun guest(record: ExpertGuestRecipe): ByteArray =
        readExpertGuestPng(requireNotNull(active[record]), record)

    override suspend fun credit(record: ExpertGuestRecipe): ExpertGuestCredit? {
        val opaqueId = active[record] ?: return null
        return readExpertGuestCredit(opaqueId, record)
    }

    override fun publicMediaLink(record: ExpertGuestRecipe): String =
        error("A Firestore asset is not a public share link.")
}

/** Only the selected guest source can supply entries with an AI badge. */
internal class ExpertGuestFeed(
    val client: ExpertGuestSource?,
    private val scope: CoroutineScope,
    val images: ExpertImagePager? = null
) {
    var recent by mutableStateOf<Result<List<ExpertGuestRecipe>>?>(null)
        private set
    var invalidAnimations by mutableStateOf(setOf<String>())
        private set
    private var revision: Int? = null
    private var pending: Job? = null

    fun load(wantedRevision: Int, force: Boolean = false) {
        val active = client ?: return
        if (revision == wantedRevision && !force) return
        pending?.cancel()
        if (revision != wantedRevision) invalidAnimations = emptySet()
        revision = wantedRevision
        recent = null
        pending = scope.launch { recent = guestRead { active.recent() } }
    }

    fun markInvalidAnimation(id: String) {
        invalidAnimations = invalidAnimations + id
    }
}

@Composable
internal fun rememberExpertGuestFeed(
    origin: String?,
    firestoreEnabled: Boolean,
    imagePagingEnabled: Boolean = false
): ExpertGuestFeed {
    val scope = rememberCoroutineScope()
    return remember(origin, firestoreEnabled, imagePagingEnabled, scope) {
        val source = if (firestoreEnabled) {
            FirestoreExpertGuestSource()
        } else {
            origin?.let { candidate ->
                runCatching {
                    val client = ExpertRecipePublicationClient(URI(candidate)) {
                        error("Guest read only.")
                    }
                    HostedExpertGuestSource(client)
                }.getOrNull()
            }
        }
        val images = if (firestoreEnabled && imagePagingEnabled) ExpertImagePager(scope) else null
        ExpertGuestFeed(source, scope, images)
    }
}

@Composable
internal fun ExpertGuestGallery(
    feed: ExpertGuestFeed,
    revision: Int,
    motion: CommunityMotion,
    stars: FirebaseExpertImageStars? = null
) {
    val images = feed.images.takeIf { motion == CommunityMotion.IMAGES }
    LaunchedEffect(feed, images, revision) {
        if (images != null) images.refresh(revision) else feed.load(revision)
    }
    val favorites = rememberExpertImageFavorites()
    val client = images?.source ?: feed.client
    val recent = if (images != null) images.recent else feed.recent
    val mediaRevision = images?.revision ?: recent
    val thumbnails = remember(client, mediaRevision) { client?.let(::ExpertGuestThumbnails) }
    val share = client?.let { rememberExpertImageShare(it) }.takeIf { client?.canShare == true }
    var query by remember(feed, motion) { mutableStateOf("") }
    val searchRecords = recent?.getOrNull().orEmpty().filter {
        it.mime == "image/png" && it.id !in feed.invalidAnimations
    }
    val search = rememberExpertLoadedSearch(thumbnails, searchRecords, query)
    var selected by remember(feed, motion, revision) {
        mutableStateOf<ExpertGuestRecipe?>(null)
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(CommunityGalleryTileWidth),
        modifier = Modifier.fillMaxSize().padding(
            horizontal = 16.dp
        ).testTag("community-expert-v2-gallery"),
        horizontalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
        verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "expert-header") {
            ExpertDiscoveryCatalogHeader(
                motion,
                recent?.isSuccess == true,
                images != null,
                query,
                { query = it },
                favorites,
                canRefresh = recent != null,
                onRefresh = {
                    if (images != null) images.refresh(revision, force = true)
                    else feed.load(revision, force = true)
                }
            )
        }
        expertGalleryResults(
            recent,
            thumbnails,
            motion,
            favorites,
            stars,
            share,
            feed.invalidAnimations,
            images,
            search,
            { selected = it },
            retry = { ExpertGuestRetry(feed, images, revision) }
        )
    }
    if (client != null) {
        selected?.let { current ->
            GuestRecipeDialog(client, current, feed::markInvalidAnimation) { selected = null }
        }
    }
}

@Composable
private fun ExpertDiscoveryCatalogHeader(
    motion: CommunityMotion,
    ready: Boolean,
    paged: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    favorites: ExpertImageFavoritesUi,
    canRefresh: Boolean,
    onRefresh: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (motion == CommunityMotion.IMAGES) {
            CommunityDiscoveryHeader(
                order = CatalogOrder.NEWEST,
                onOrder = {},
                onRefresh = onRefresh,
                onPublish = {},
                onMyDesigns = null,
                embedded = true,
                showSort = false,
                canRefresh = canRefresh
            )
        }
        ExpertGalleryHeader(ready, paged)
        if (motion == CommunityMotion.IMAGES) {
            CommunityDiscoverySearchField(query, onQueryChange)
            ExpertImageFavoritesShelf(favorites)
        }
    }
}

private fun LazyGridScope.expertGalleryResults(
    recent: Result<List<ExpertGuestRecipe>>?,
    thumbnails: ExpertGuestThumbnails?,
    motion: CommunityMotion,
    favorites: ExpertImageFavoritesUi,
    stars: FirebaseExpertImageStars?,
    share: ((ExpertGuestRecipe) -> Unit)?,
    invalidAnimations: Set<String>,
    images: ExpertImagePager?,
    search: ExpertLoadedSearch,
    onSelect: (ExpertGuestRecipe) -> Unit,
    retry: @Composable () -> Unit
) {
    when {
        thumbnails == null -> item(span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(R.string.expert_v2_source_disabled))
        }
        recent == null -> item(span = { GridItemSpan(maxLineSpan) }) { CircularProgressIndicator() }
        recent.isFailure -> item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text(stringResource(R.string.expert_v2_unavailable))
                retry()
            }
        }
        else -> {
            val records = recent.getOrThrow().filter {
                motion.acceptsTrustedArt(it.mime) && it.id !in invalidAnimations
            }
            expertSearchResults(records, search, retry)?.let { matches ->
                guestRecipeCards(matches, motion, thumbnails, favorites, stars, share, onSelect)
            }
            if (images != null && (images.hasOlder || images.olderLoading)) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "expert-history") {
                    ExpertOlderImages(images)
                }
            }
        }
    }
}

private fun LazyGridScope.expertSearchResults(
    records: List<ExpertGuestRecipe>,
    search: ExpertLoadedSearch,
    retry: @Composable () -> Unit
): List<ExpertGuestRecipe>? {
    val matches = search.match(records)
    if (matches == null) {
        item(span = { GridItemSpan(maxLineSpan) }) { CircularProgressIndicator() }
    } else if (search.active && matches.isEmpty() && !search.incomplete) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(com.alroy.pointify.community.R.string.community_no_results))
        }
    }
    if (search.incomplete) item(span = { GridItemSpan(maxLineSpan) }) {
        Column {
            Text(stringResource(R.string.expert_v2_media_unavailable))
            retry()
        }
    }
    return matches?.takeUnless { search.active && it.isEmpty() }
}

private fun LazyGridScope.guestRecipeCards(
    records: List<ExpertGuestRecipe>,
    motion: CommunityMotion,
    thumbnails: ExpertGuestThumbnails,
    favorites: ExpertImageFavoritesUi,
    stars: FirebaseExpertImageStars?,
    share: ((ExpertGuestRecipe) -> Unit)?,
    onSelect: (ExpertGuestRecipe) -> Unit
) {
    if (records.isEmpty()) {
        val empty = if (motion == CommunityMotion.ANIMATED) {
            R.string.expert_v2_empty_animated
        } else {
            R.string.expert_v2_empty_images
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(empty)) }
        return
    }
    itemsIndexed(records, key = { _, item -> item.id }) { index, item ->
        if (item.mime == "image/png") {
            GuestPngCard(
                thumbnails,
                index,
                item,
                favorites,
                stars,
                { onSelect(item) },
                share = share?.let { action -> { action(item) } }
            )
        } else {
            OutlinedButton(
                onClick = { onSelect(item) },
                modifier = Modifier.testTag("community-expert-v2-entry")
            ) {
                Text(stringResource(R.string.expert_v2_card_gif, index + 1))
            }
        }
    }
}

@Composable
private fun rememberExpertImageShare(client: ExpertGuestSource): (ExpertGuestRecipe) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember(client) { mutableStateOf(false) }
    return { item ->
        if (!checking) {
            checking = true
            scope.launch {
                try {
                    val verified = guestRead { client.guest(item) }
                    if (verified.isSuccess) {
                        val link = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, client.publicMediaLink(item))
                        context.startActivity(Intent.createChooser(link, null))
                    } else {
                        Toast.makeText(
                            context,
                            R.string.expert_v2_media_unavailable,
                            Toast.LENGTH_SHORT
                        )
                            .show()
                    }
                } finally {
                    checking = false
                }
            }
        }
    }
}

@Composable
private fun GuestPngCard(
    thumbnails: ExpertGuestThumbnails,
    index: Int,
    item: ExpertGuestRecipe,
    favorites: ExpertImageFavoritesUi,
    stars: FirebaseExpertImageStars?,
    open: () -> Unit,
    share: (() -> Unit)?
) {
    val thumbnail by produceState<Result<Bitmap>?>(null, thumbnails, item) {
        value = guestRead { thumbnails.load(item) }
    }
    val credit by produceState<ExpertGuestCredit?>(null, thumbnails, item, thumbnail?.isSuccess) {
        value = null
        if (thumbnail?.isSuccess == true) {
            value = guestRead { thumbnails.credit(item) }.getOrNull()
        }
    }
    ExpertGuestImageTile(
        label = verifiedExpertPngTitle(
            item.mime,
            item.digest,
            thumbnail?.isSuccess == true,
            credit?.title ?: item.publicTitle
        ) ?: stringResource(R.string.expert_v2_card_png, index + 1),
        creator = credit?.creator,
        thumbnail = thumbnail,
        open = open,
        share = share,
        favorite = favorites.action(item, thumbnails),
        star = { ExpertImageStarButton(item, stars) }
    )
}

@Composable
private fun GuestRecipeDialog(
    client: ExpertGuestSource,
    record: ExpertGuestRecipe,
    invalidAnimation: (String) -> Unit,
    close: () -> Unit
) {
    val preview by produceState<Result<Drawable>?>(null, client, record) {
        value = guestRead {
            val bytes = client.guest(record)
            withContext(Dispatchers.Default) {
                if (record.mime == "image/gif" && !hasActualExpertMotion(bytes)) {
                    throw InvalidPublishedAnimation()
                }
                if (record.mime == "image/png") guestPngBounds(bytes)
                val decoded = requireNotNull(decodeExpertCommunityMedia(bytes, record.mime))
                if (record.mime == "image/gif") require(decoded is AnimatedImageDrawable)
                decoded
            }
        }
    }
    val result = preview
    LaunchedEffect(record.id, result) {
        if (result?.exceptionOrNull() is InvalidPublishedAnimation) invalidAnimation(record.id)
    }
    val label = stringResource(
        if (record.mime == "image/gif") {
            R.string.expert_v2_preview_gif
        } else {
            R.string.expert_v2_preview_png
        }
    )
    AlertDialog(
        onDismissRequest = close,
        title = { Text(label) },
        text = {
            when {
                result == null -> CircularProgressIndicator()
                result.isFailure -> Text(stringResource(R.string.expert_v2_media_unavailable))
                record.mime == "image/png" -> StillImageAnimation(record.id) { motion ->
                    RecipeDrawable(
                        result.getOrThrow(),
                        label,
                        Modifier.testTag("community-expert-v2-media").then(motion)
                    )
                }
                else -> RecipeDrawable(
                    result.getOrThrow(),
                    label,
                    Modifier.testTag("community-expert-v2-media")
                )
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.ui_done)) }
        }
    )
}

private class InvalidPublishedAnimation : IllegalArgumentException()

internal fun hasActualExpertMotion(bytes: ByteArray): Boolean = try {
    val clip = CursorGif.decode(bytes.inputStream())
    val first = clip.frames.firstOrNull()
    first != null && clip.frames.drop(1).any { !it.pixels.contentEquals(first.pixels) }
} catch (_: IllegalArgumentException) {
    false
} catch (_: IOException) {
    false
} catch (_: IllegalStateException) {
    false
}

/**
 * Mirrors the exact reviewed PNG captions in scripts/stage_github_gallery.py.
 * Never name a different image by page position or infer a creator from a digest.
 */
internal fun verifiedExpertPngTitle(
    mime: String,
    digest: String,
    mediaVerified: Boolean,
    canonicalTitle: String?
): String? {
    if (!mediaVerified || mime != "image/png") return null
    return canonicalTitle ?: when (digest) {
        "cb994b5d502c8f22fda6811898a2e2509ffefd9ed217ccbae39d21d749bed221" -> "Fire"
        "f0250309c571b19bd663a568132988a7e74496fdab42f9b1bc797d12bc13f75e" -> "Unicorn"
        "3925bc4c869c7ee88caa727c2c9e23798b51b2440e68e43d2094da94867bb41a" -> "Neon Alien"
        else -> null
    }
}

/** Search only entries already loaded by the current gallery source, never a wider query. */
internal data class ExpertSearchName(
    val title: String?,
    val creator: String?,
    val incomplete: Boolean = false
) {
    fun matches(query: String): Boolean =
        title?.contains(query, ignoreCase = true) == true ||
            creator?.contains(query, ignoreCase = true) == true
}

internal class ExpertLoadedSearch(
    private val query: String,
    private val index: Map<ExpertGuestRecipe, ExpertSearchName>?
) {
    val active = query.isNotBlank()
    val incomplete = active && index?.values?.any { it.incomplete } == true

    fun match(records: List<ExpertGuestRecipe>): List<ExpertGuestRecipe>? =
        if (!active) records else index?.let { names ->
            records.filter { names[it]?.matches(query.trim()) == true }
        }
}

@Composable
private fun rememberExpertLoadedSearch(
    thumbnails: ExpertGuestThumbnails?,
    records: List<ExpertGuestRecipe>,
    query: String
): ExpertLoadedSearch {
    val active = query.isNotBlank()
    val cache = remember(thumbnails) { mutableMapOf<ExpertGuestRecipe, ExpertSearchName>() }
    var index by remember(thumbnails, records, active) {
        mutableStateOf<Map<ExpertGuestRecipe, ExpertSearchName>?>(null)
    }
    LaunchedEffect(thumbnails, records, active) {
        if (active && thumbnails != null) {
            index = records.associateWith { record ->
                cache[record] ?: searchExpertName(record, thumbnails).also { name ->
                    if (!name.incomplete) cache[record] = name
                }
            }
        }
    }
    return ExpertLoadedSearch(query, index)
}

private suspend fun searchExpertName(
    record: ExpertGuestRecipe,
    thumbnails: ExpertGuestThumbnails
): ExpertSearchName {
    // Explicit search may verify a loaded off-screen entry; no background prefetch.
    if (guestRead { thumbnails.load(record) }.isFailure) {
        return ExpertSearchName(null, null, incomplete = true)
    }
    val credit = guestRead { thumbnails.credit(record) }
    val title = verifiedExpertPngTitle(
        record.mime, record.digest, true, credit.getOrNull()?.title ?: record.publicTitle
    )
    return ExpertSearchName(title, credit.getOrNull()?.creator, incomplete = credit.isFailure)
}

internal suspend fun <T> guestRead(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (error: CancellationException) {
    throw error
} catch (error: IOException) {
    Result.failure(error)
} catch (error: JSONException) {
    Result.failure(error)
} catch (error: IllegalArgumentException) {
    Result.failure(error)
} catch (error: IllegalStateException) {
    Result.failure(error)
}
