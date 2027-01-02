package com.alroy.pointify

import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.alroy.pointify.community.CommunityGalleryTileGap
import com.alroy.pointify.community.CommunityGalleryTileWidth
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertGuestCredit
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import com.alroy.pointify.community.firebase.readExpertGuestCandidateKind
import com.alroy.pointify.community.firebase.readExpertGuestCandidates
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    val canonicalShareEnabled: Boolean get() = false
    val creatorProofRevision: Long get() = 0L
    val creatorReconciliationEpoch: Long get() = 0L
    fun creatorProofCurrent(record: ExpertGuestRecipe, revision: Long): Boolean =
        creatorProofRevision == revision
    suspend fun recent(): List<ExpertGuestRecipe>
    suspend fun guest(record: ExpertGuestRecipe): ByteArray
    suspend fun credit(record: ExpertGuestRecipe): ExpertGuestCredit? = null
    suspend fun creatorProof(record: ExpertGuestRecipe): ExpertCreatorReceipt? = null
    fun canonicalShareProjection(record: ExpertGuestRecipe): String? = null
    fun cachedCanonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator
    ): CanonicalExpertShareProof? = null
    suspend fun canonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator,
        refresh: Boolean
    ): CanonicalExpertShareProof? = null
    fun websiteShareWitness(record: ExpertGuestRecipe): WebsiteExpertShareWitness? = null
    suspend fun websiteShareLink(
        record: ExpertGuestRecipe,
        witness: WebsiteExpertShareWitness
    ): String? = null

    fun publicMediaLink(record: ExpertGuestRecipe): String
}

private class HostedExpertGuestSource(private val client: ExpertRecipePublicationClient) :
    ExpertGuestSource {
    override val canShare = false
    override suspend fun recent() = client.recent()
    override suspend fun guest(record: ExpertGuestRecipe) = client.guest(record)
    override fun publicMediaLink(record: ExpertGuestRecipe) = client.publicMediaLink(record)
}

/** Creator and canonical-share operations consume, but never mutate, the active guest snapshot. */
internal abstract class FirestoreExpertCreatorSource : ExpertGuestSource {
    protected abstract val active: Map<ExpertGuestRecipe, String>
    protected abstract val creatorMemo: ExpertCreatorProofMemo?
    private val shareReader by lazy { CanonicalExpertShareReader() }

    protected open fun websiteShareCandidateCurrent(
        record: ExpertGuestRecipe,
        revision: Long
    ): Boolean = creatorProofCurrent(record, revision)

    override fun websiteShareWitness(record: ExpertGuestRecipe): WebsiteExpertShareWitness? {
        val revision = creatorProofRevision
        if (!websiteShareCandidateCurrent(record, revision)) return null
        val opaque = active[record] ?: return null
        return WebsiteExpertShareWitness(
            opaque,
            revision,
            record.id,
            record.mime,
            record.digest,
            record.hotspotX,
            record.hotspotY,
            record.publicTitle
        ).takeIf { it.valid() }
    }

    override suspend fun websiteShareLink(
        record: ExpertGuestRecipe,
        witness: WebsiteExpertShareWitness
    ): String? = exactWebsiteExpertShare(
        witness,
        { websiteShareWitness(record) },
        { readExpertGuestPng(witness.opaqueId, record) },
        { bytes ->
            withContext(Dispatchers.Default) { decodeGuestThumbnail(bytes).recycle() }
            true
        }
    )

    override suspend fun creatorProof(record: ExpertGuestRecipe): ExpertCreatorReceipt? {
        val expected = creatorProofRevision
        val projection = active[record] ?: return null
        val current = { creatorProofCurrent(record, expected) && active[record] == projection }
        val lookup: suspend () -> ExpertSourceCreator? = {
            exactActiveExpertCreator(
                record.mime,
                record.id,
                record.digest,
                { active[record].takeIf { current() } }
            ) { id, digest ->
                serializedExpertCreatorRequest({ current() }) {
                    withContext(Dispatchers.IO) {
                        PublicCreatorClient().expertSourceCreator(id, digest)
                    }
                }
            }
        }
        val memo = creatorMemo
        return if (memo != null) {
            memo.resolve(record, projection, expected, current, lookup)
        } else if (current()) {
            val proofStarted = android.os.SystemClock.elapsedRealtime()
            lookup()?.takeIf { current() }?.let {
                ExpertCreatorReceipt(it, proofStarted + CREATOR_PROOF_FRESH_MS)
            }
        } else {
            null
        }
    }

    // The existing canonical-link action remains opt-in and must be bound
    // to an exact, unexpired creator witness, including on a stale click.
    private fun freshShareCreator(record: ExpertGuestRecipe): ExpertCreatorReceipt? {
        if (!canonicalShareEnabled ||
            !creatorProofCurrent(record, creatorProofRevision)
        ) {
            return null
        }
        return active[record]?.let { creatorMemo?.freshReceipt(record, it, creatorProofRevision) }
    }

    override fun canonicalShareProjection(record: ExpertGuestRecipe): String? =
        freshShareCreator(record)?.let { receipt ->
            canonicalShareSnapshotProjection(
                active[record],
                creatorProofRevision,
                receipt.expiresAt
            )
        }

    override fun cachedCanonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator
    ): CanonicalExpertShareProof? = canonicalShareProjection(record)?.takeIf {
        freshShareCreator(record)?.proof == creator && creator.matches(record.id, record.digest)
    }?.let { shareReader.cached(it, creator) }

    override suspend fun canonicalShare(
        record: ExpertGuestRecipe,
        creator: ExpertSourceCreator,
        refresh: Boolean
    ): CanonicalExpertShareProof? {
        val projection = canonicalShareProjection(record)?.takeIf {
            freshShareCreator(record)?.proof == creator && creator.matches(record.id, record.digest)
        } ?: return null
        return exactActiveCanonicalExpertShare(record, { canonicalShareProjection(record) }) {
            withContext(Dispatchers.IO) {
                shareReader.read(projection, creator, refresh) {
                    // The reader runs on IO, but its admission predicate must
                    // observe the current visible session on the source's UI thread.
                    withContext(Dispatchers.Main.immediate) {
                        canonicalShareProjection(record) == projection &&
                            freshShareCreator(record)?.proof == creator
                    }
                }
            }
        }
    }

    override fun publicMediaLink(record: ExpertGuestRecipe): String =
        error("A Firestore asset is not a public share link.")
}

internal class FirestoreExpertGuestSource(
    override val canonicalShareEnabled: Boolean = false,
    scope: CoroutineScope? = null
) : FirestoreExpertCreatorSource() {
    override val canShare = false
    protected override var active: Map<ExpertGuestRecipe, String> = emptyMap()
    override var creatorProofRevision by mutableStateOf(0L)
        private set
    protected override val creatorMemo = scope?.let { ExpertCreatorProofMemo(it) }
    private var creatorSnapshotValid by mutableStateOf(false)
    val creatorProofReady: Boolean get() = creatorSnapshotValid
    private var snapshotRequest = 0L
    override var creatorReconciliationEpoch by mutableStateOf(0L)
        private set
    private var creatorForegroundActive by mutableStateOf(true)

    // Foreground proof lifetime is separate from the cached public media.
    fun setCreatorForeground(foreground: Boolean) {
        if (creatorForegroundActive == foreground) return
        creatorForegroundActive = foreground
        if (!foreground) {
            creatorProofRevision++
            creatorMemo?.invalidate(creatorProofRevision)
        }
    }

    private fun invalidateProofSnapshot() {
        creatorSnapshotValid = false
        creatorProofRevision++
        creatorMemo?.invalidate(creatorProofRevision)
    }

    private fun beginProofRefresh(invalidateBefore: Boolean): Long {
        if (invalidateBefore) invalidateProofSnapshot()
        return ++snapshotRequest
    }

    private fun replaceSnapshot(records: Map<ExpertGuestRecipe, String>, expected: Long) {
        check(expected == snapshotRequest)
        // An equal quiet revalidation preserves a still-valid exact opaque
        // map; changed identities, prior failure, or explicit refresh cannot.
        if (creatorSnapshotValid && active != records) invalidateProofSnapshot()
        active = records
        creatorSnapshotValid = true
        creatorReconciliationEpoch++
    }

    private fun failProofRefresh(expected: Long) {
        if (expected == snapshotRequest && creatorSnapshotValid) invalidateProofSnapshot()
    }

    override fun creatorProofCurrent(record: ExpertGuestRecipe, revision: Long): Boolean =
        creatorForegroundActive && creatorSnapshotValid && creatorProofRevision == revision &&
            record in active

    // Only for explicit website share: keep the exact previously verified opaque mapping
    // available during a failed/in-flight catalog reconciliation. This is NOT proof that
    // it is still public: websiteShareLink re-reads that exact Firestore document and full
    // recipe before any URL is sent. No fallback to a title, digest or catalog refresh.
    override fun websiteShareCandidateCurrent(record: ExpertGuestRecipe, revision: Long): Boolean =
        creatorForegroundActive && creatorProofRevision == revision && record in active

    override suspend fun recent(): List<ExpertGuestRecipe> = recentIf(accept = { true })

    suspend fun recentIf(
        accept: () -> Boolean,
        invalidateBefore: Boolean = true
    ): List<ExpertGuestRecipe> = coroutineScope {
        val request = beginProofRefresh(invalidateBefore)
        var complete = false
        try {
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
            currentCoroutineContext().ensureActive()
            check(accept())
            replaceSnapshot(records.toMap(), request)
            complete = true
            records.map { it.first }
        } finally {
            if (!complete) failProofRefresh(request)
        }
    }

    suspend fun page(cursor: String?, acceptNext: (String) -> Boolean = { true }): ExpertImagePage =
        coroutineScope {
            val request = if (cursor == null) beginProofRefresh(true) else snapshotRequest
            check(cursor == null || creatorSnapshotValid)
            val page = readExpertGuestImagePage(cursor)
            require(page.next?.let(acceptNext) != false)
            val records = resolveExpertGuestPageAssets(page.ids)
            val prior = if (cursor == null) emptyMap() else active
            require(records.none { (recipe, _) -> prior.keys.any { it.id == recipe.id } })
            currentCoroutineContext().ensureActive()
            check(request == snapshotRequest)
            if (cursor == null) {
                replaceSnapshot(prior + records, request)
            } else {
                check(creatorSnapshotValid)
                active = prior + records
            }
            ExpertImagePage(records.map { it.first }, page.next)
        }

    /** Stage the complete previously loaded window before replacing the active exact records. */
    suspend fun refreshPages(
        count: Int,
        accept: () -> Boolean = { true },
        invalidateBefore: Boolean = true
    ): ExpertImageWindow {
        val request = beginProofRefresh(invalidateBefore)
        var complete = false
        try {
            val staged = FirestoreExpertGuestSource()
            val usedCursors = mutableSetOf<String>()
            val records = mutableListOf<ExpertGuestRecipe>()
            var cursor: String? = null
            var pages = 0
            do {
                cursor?.let { require(usedCursors.add(it)) }
                val page = staged.page(cursor) { it !in usedCursors }
                records += page.records
                cursor = page.next
                pages++
            } while (cursor != null && pages < count)
            currentCoroutineContext().ensureActive()
            check(accept())
            replaceSnapshot(staged.active, request)
            complete = true
            return ExpertImageWindow(records, cursor, pages, usedCursors)
        } finally {
            if (!complete) failProofRefresh(request)
        }
    }

    override suspend fun guest(record: ExpertGuestRecipe): ByteArray =
        readExpertGuestPng(requireNotNull(active[record]), record)
}

/** Only the selected guest source can supply entries with an AI badge. */
internal class ExpertGuestFeed(
    val client: ExpertGuestSource?,
    private val scope: CoroutineScope,
    val images: ExpertImagePager? = null
) {
    val thumbnails = client?.let(::ExpertGuestThumbnails)
    var refreshing by mutableStateOf(false)
        private set
    var recent by mutableStateOf<Result<List<ExpertGuestRecipe>>?>(null)
        private set
    var invalidAnimations by mutableStateOf(setOf<String>())
        private set
    private var revision: Int? = null

    // Explicit requests can reuse the same UI revision; each still invalidates older reads.
    private var generation = 0L
    private var pending: Job? = null
    private var visibleMotion: CommunityMotion? = null

    fun setVisibleMotion(motion: CommunityMotion?) {
        visibleMotion = motion
    }

    fun setCreatorForeground(foreground: Boolean) {
        (client as? FirestoreExpertGuestSource)?.setCreatorForeground(foreground)
        images?.source?.setCreatorForeground(foreground)
    }

    suspend fun reconcileVisible() {
        val motion = visibleMotion ?: return
        if (motion == CommunityMotion.IMAGES && images != null) {
            images.reconcileQuiet { visibleMotion == motion }
        } else {
            reconcileRecent(motion)
        }
    }

    private suspend fun reconcileRecent(motion: CommunityMotion) {
        val active = client ?: return
        if (refreshing || recent?.isSuccess != true) return
        val expected = generation
        val accept = { visibleMotion == motion && generation == expected && !refreshing }
        val result = guestRead {
            if (active is FirestoreExpertGuestSource) {
                active.recentIf(accept, invalidateBefore = false)
            } else {
                active.recent()
            }
        }
        if (accept() && result != recent) {
            invalidAnimations = emptySet()
            recent = result
        }
    }

    fun load(wantedRevision: Int, force: Boolean = false) {
        val active = client ?: return
        val proofReady = (active as? FirestoreExpertGuestSource)?.creatorProofReady != false
        val reusable = refreshing || (!force && proofReady)
        if (revision == wantedRevision && reusable) return
        pending?.cancel()
        revision = wantedRevision
        val requestGeneration = ++generation
        refreshing = true
        pending = scope.launch {
            try {
                val loaded = guestRead {
                    if (active is FirestoreExpertGuestSource) {
                        active.recentIf(accept = { generation == requestGeneration })
                    } else {
                        active.recent()
                    }
                }
                if (generation == requestGeneration && loaded != recent) {
                    invalidAnimations = emptySet()
                    recent = loaded
                }
            } finally {
                if (generation == requestGeneration) refreshing = false
            }
        }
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
    val context = LocalContext.current
    val canonicalShareEnabled = remember(context, firestoreEnabled) {
        firestoreEnabled &&
            loadPreviewCommunityConfig(context)?.expertCanonicalQuickShareEnabled == true
    }
    return remember(origin, firestoreEnabled, imagePagingEnabled, canonicalShareEnabled, scope) {
        val source = if (firestoreEnabled) {
            FirestoreExpertGuestSource(canonicalShareEnabled, scope)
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
        val images = if (firestoreEnabled && imagePagingEnabled) {
            ExpertImagePager(scope, canonicalShareEnabled)
        } else {
            null
        }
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
    val images = rememberVisibleExpertFeed(feed, revision, motion)
    val favorites = rememberExpertImageFavorites()
    val client = images?.source ?: feed.client
    val recent = if (images != null) images.recent else feed.recent
    val thumbnails = images?.thumbnails ?: feed.thumbnails
    val refreshing = images?.refreshing ?: feed.refreshing
    val share = client?.let { rememberExpertImageShare(it) }.takeIf { client?.canShare == true }
    var query by remember(feed, motion) { mutableStateOf("") }
    val search = rememberExpertLoadedSearch(thumbnails, recent, feed.invalidAnimations, query)
    var selected by remember(feed, motion) { mutableStateOf<ExpertGuestRecipe?>(null) }
    CloseUnavailableExpertDetail(recent, selected) { selected = null }
    val scroll = rememberLazyGridState()
    val open = selected?.takeIf { recent?.getOrNull()?.contains(it) == true }
    if (open != null && client != null && thumbnails != null) {
        val invalidate = feed::markInvalidAnimation
        ExpertSelectedDetail(client, open, thumbnails, favorites, share, stars, invalidate) {
            selected = null
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(CommunityGalleryTileWidth),
        state = scroll,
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
                canRefresh = recent != null && !refreshing,
                onRefresh = { refreshExpertCatalog(feed, images, revision) }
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
            scroll,
            { selected = it },
            retry = { ExpertGuestRetry(feed, images, revision) }
        )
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
    scroll: LazyGridState,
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
                guestRecipeCards(
                    matches,
                    motion,
                    thumbnails,
                    favorites,
                    stars,
                    share,
                    scroll,
                    onSelect
                )
            }
            if (images != null && (images.hasOlder || images.olderLoading)) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "expert-history") {
                    ExpertOlderImages(images)
                }
            }
        }
    }
}

private fun LazyGridScope.guestRecipeCards(
    records: List<ExpertGuestRecipe>,
    motion: CommunityMotion,
    thumbnails: ExpertGuestThumbnails,
    favorites: ExpertImageFavoritesUi,
    stars: FirebaseExpertImageStars?,
    share: ((ExpertGuestRecipe) -> Unit)?,
    scroll: LazyGridState,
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
            // A changed exact record discards only its own image/credit/star state.
            key(item, thumbnails) {
                val visible by remember(item.id, scroll) {
                    derivedStateOf { scroll.layoutInfo.visibleItemsInfo.any { it.key == item.id } }
                }
                GuestPngCard(
                    thumbnails,
                    index,
                    item,
                    favorites,
                    stars,
                    visible,
                    { onSelect(item) },
                    share = share?.let { action -> { action(item) } }
                )
            }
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
    visible: Boolean,
    open: () -> Unit,
    share: (() -> Unit)?
) {
    val cached = remember(thumbnails, item) {
        thumbnails.cachedThumbnail(item)?.let { Result.success(it) }
    }
    val thumbnail by produceState<Result<Bitmap>?>(cached, thumbnails, item) {
        if (cached == null) value = guestRead { thumbnails.load(item) }
    }
    val credit by produceState<ExpertGuestCredit?>(null, thumbnails, item, thumbnail?.isSuccess) {
        value = null
        if (thumbnail?.isSuccess == true) {
            value = guestRead { thumbnails.credit(item) }.getOrNull()
        }
    }
    val creator =
        rememberExpertCreatorPresentation(thumbnails, item, thumbnail?.isSuccess == true, visible)
    ExpertGuestImageTile(
        label = verifiedExpertPngTitle(
            item.mime,
            item.digest,
            thumbnail?.isSuccess == true,
            credit?.title ?: item.publicTitle
        ) ?: stringResource(R.string.expert_v2_card_png, index + 1),
        creator = creator.proof?.name ?: credit?.creator,
        creatorAvailability = creator.availability,
        thumbnail = thumbnail,
        open = open,
        share = share ?: rememberWebsiteExpertShare(
            thumbnails,
            item,
            visible && thumbnail?.isSuccess == true
        ),
        favorite = favorites.action(item, thumbnails),
        // The successful Images catalog already has its own trusted AI header.
        showAiBadge = false,
        star = {
            ExpertImageStarButton(
                item,
                stars,
                visible && thumbnail?.isSuccess == true,
                thumbnails.starSnapshots
            )
        }
    )
}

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
