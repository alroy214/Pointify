package com.alroy.pointify

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// Test-only synthetic recipe identity, following ExpertGuestImageTileTest's fixture convention.
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
private fun syntheticQuickShareRecipe(id: String, digest: String): ExpertGuestRecipe =
    ExpertGuestRecipe(id, "image/png", digest, 0.5, 0.5)

@RunWith(AndroidJUnit4::class)
class ExpertCanonicalQuickShareTest {
    private val source = "a".repeat(64)
    private val digest = "b".repeat(64)
    private val alias = "c".repeat(32)
    private val profile = "d".repeat(64)
    private val stem = "cursor-" + "e".repeat(64)
    private val item = "f".repeat(32)
    private val active = "0".repeat(64)
    private val creator = "@lunar_otter_1234"

    private fun wire() =
        JSONObject().put("schema", 1).put("publicationId", source).put("sha256", digest)
            .put(
                "alias",
                alias
            ).put("name", creator).put("stem", stem).put("profileSha256", profile)
            .put("creatorItemId", item)

    private fun proof() = decodeCanonicalExpertShareProof(wire(), source, digest)

    private fun asset(name: String, hash: String) = JSONObject()
        .put(
            "id",
            if (name.endsWith(".png")) 1 else 2
        ).put("name", name).put("sha256", hash).put("size", 64)

    private fun index() = JSONObject().put("schema", 1).put("release", 1)
        .put(
            "assets",
            JSONArray().put(asset(stem + ".png", digest)).put(asset(stem + ".pointify", profile))
        )

    private fun metadata(asset: CanonicalShareAsset) =
        JSONObject().put("id", asset.id).put("name", asset.name)
            .put(
                "size",
                asset.size
            ).put("state", "uploaded").put("digest", "sha256:" + asset.digest)
            .put(
                "browser_download_url",
                "https://github.com/alroy214/Pointify/releases/download/" +
                    "community-cursor-library/" + asset.name
            )

    private fun page(): String {
        val base =
            "https://github.com/alroy214/Pointify/releases/download/" + "community-cursor-library/"
        val png = base + stem + ".png"
        val portable = base + stem + ".pointify"
        return "# Test pointer\n\nType: Expert\n\n" +
            "[`lunar_otter_1234`](../creators/lunar_otter_1234/)\n\n" +
            "<a href=\"" + png + "\"><img src=\"" + png +
            "\" alt=\"Test cursor\" width=\"260\"></a>\n\n" +
            "[**Download image**](" + png + ") · [**Download cursor profile**](" + portable + ")\n"
    }

    @Test
    fun quickShareRequiresSeparatePreviewMediaAndCreatorOptIn() {
        val origin = "https://pointify-expert-preview-backup.onrender.com"
        val config = JSONObject().put(
            "enableExpertMedia",
            true
        ).put("enableExpertCreatorSourceAlias", true)
        assertFalse(expertCanonicalQuickShareRequested(config, origin))
        assertFalse(
            expertCanonicalQuickShareRequested(
                config.put("enableExpertCanonicalQuickShare", "true"),
                origin
            )
        )
        config.put("enableExpertCanonicalQuickShare", true)
        assertTrue(expertCanonicalQuickShareRequested(config, origin))
        assertFalse(expertCanonicalQuickShareRequested(config, "https://example.invalid"))
        assertFalse(
            expertCanonicalQuickShareRequested(
                config.put("enableExpertCreatorSourceAlias", false),
                origin
            )
        )
        assertFalse(
            expertCanonicalQuickShareRequested(
                config.put("enableExpertCreatorSourceAlias", true)
                    .put("enableExpertMedia", false),
                origin
            )
        )
        assertFalse(FirestoreExpertGuestSource().canonicalShareEnabled)
    }

    @Test
    fun disabledDirectFirestoreSourceDoesNotResolveCanonicalShare() = runBlocking {
        val disabled = FirestoreExpertGuestSource(canonicalShareEnabled = false)
        val record = syntheticQuickShareRecipe(source, digest)
        val exactCreator = ExpertSourceCreator(source, digest, alias, creator)
        assertFalse(disabled.canonicalShareEnabled)
        assertNull(disabled.canonicalShareProjection(record))
        assertNull(disabled.cachedCanonicalShare(record, exactCreator))
        assertNull(disabled.canonicalShare(record, exactCreator, refresh = false))
        assertNull(disabled.canonicalShare(record, exactCreator, refresh = true))
    }

    @Test
    fun shareProjectionChangesWhenCreatorSnapshotReprovesSameSource() {
        val first = requireNotNull(canonicalShareSnapshotProjection(active, 1))
        val second = requireNotNull(canonicalShareSnapshotProjection(active, 2))
        assertTrue(shareDigest.matches(first))
        assertEquals(first, canonicalShareSnapshotProjection(active, 1))
        assertFalse(first == second)
        assertNull(canonicalShareSnapshotProjection(null, 2))
        assertNull(canonicalShareSnapshotProjection("invalid", 2))
        val lease = requireNotNull(canonicalShareSnapshotProjection(active, 1L, 120_000L))
        assertTrue(shareDigest.matches(lease))
        assertEquals(lease, canonicalShareSnapshotProjection(active, 1L, 120_000L))
        assertFalse(lease == canonicalShareSnapshotProjection(active, 1L, 120_001L))
        assertFalse(lease == canonicalShareSnapshotProjection(active, 2L, 120_000L))
        assertFalse(lease == first)
        assertNull(canonicalShareSnapshotProjection(null, 1L, 120_000L))
        assertNull(canonicalShareSnapshotProjection(active, 1L, 0L))
    }

    @Test
    fun regularQuickShareRequiresItsOwnOptInAndTrustedPreviewOrigin() {
        val origin = "https://pointify-expert-preview-backup.onrender.com"
        val config = JSONObject().put(
            "enableExpertMedia",
            true
        ).put("enableExpertCreatorSourceAlias", true)
            .put("enableExpertCanonicalQuickShare", true)
        assertFalse(regularCanonicalQuickShareRequested(config, origin))
        assertFalse(
            regularCanonicalQuickShareRequested(
                config.put("enableRegularCanonicalQuickShare", "true"),
                origin
            )
        )
        config.put(
            "enableRegularCanonicalQuickShare",
            true
        ).put("enableExpertCanonicalQuickShare", false)
        assertTrue(regularCanonicalQuickShareRequested(config, origin))
        assertFalse(regularCanonicalQuickShareRequested(config, "https://example.invalid"))
        assertFalse(
            regularCanonicalQuickShareRequested(
                config.put("enableExpertCreatorSourceAlias", false),
                origin
            )
        )
    }

    @Test
    fun exactVersionedProofDoesNotAcceptMixedOrArbitraryLink() {
        val exact = proof()
        assertEquals(creator, exact.creator.name)
        assertEquals(item, exact.creatorItemId)
        assertEquals(
            "https://github.com/alroy214/Pointify/blob/main/docs/" +
                "community-cursor-library/cursors/" +
                stem +
                ".md",
            exact.pageUrl
        )
        val invalid = listOf(
            wire().put("schema", 2),
            wire().put("publicationId", digest),
            wire().put("sha256", source),
            wire().put("stem", "https://example.invalid"),
            wire().put("creatorItemId", source),
            wire().put("profileSha256", "invalid"),
            wire().put("name", "@unknown"),
            wire().put("url", "https://example.invalid")
        )
        invalid.forEach { candidate ->
            assertTrue(
                runCatching {
                    decodeCanonicalExpertShareProof(candidate, source, digest)
                }.isFailure
            )
        }
    }

    @Test
    fun publicIndexRequiresBothExactAssetsAndNoDuplicateSelectedNames() {
        val exact = proof()
        assertTrue(verifiedPublicSharePair(index(), exact))
        val missing = index().put("assets", JSONArray().put(asset(stem + ".png", digest)))
        assertFalse(verifiedPublicSharePair(missing, exact))
        val otherStem = "cursor-" + "1".repeat(64)
        val digestOnly = JSONArray().put(asset(otherStem + ".png", digest))
            .put(asset(otherStem + ".pointify", profile))
        assertFalse(verifiedPublicSharePair(index().put("assets", digestOnly), exact))
        val duplicate = index()
        duplicate.getJSONArray("assets").put(asset(stem + ".png", digest))
        assertFalse(verifiedPublicSharePair(duplicate, exact))
        val wrongProfile = index()
        wrongProfile.getJSONArray("assets").getJSONObject(1).put("sha256", digest)
        assertFalse(verifiedPublicSharePair(wrongProfile, exact))
    }

    @Test
    fun generatedMarkerPageMustNameExactCreatorAndExactPair() {
        val exact = proof()
        assertTrue(verifiedPublicSharePage(page(), exact))
        assertFalse(
            verifiedPublicSharePage(page().replace("lunar_otter_1234", "pixel_mouse_6253"), exact)
        )
        assertFalse(verifiedPublicSharePage(page().replace("Type: Expert", "Type: Regular"), exact))
        assertFalse(
            verifiedPublicSharePage(page().replace(stem, "cursor-" + "1".repeat(64)), exact)
        )
        assertFalse(verifiedPublicSharePage(page() + "[Other](../creators/other/)\n", exact))
    }

    @Test
    fun absentPublicPairNeverWakesCreatorServiceAndIndexIsReusedAcrossTiles() = runBlocking {
        val requests = mutableListOf<String>()
        val missing = index().put("assets", JSONArray())
        val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
            requests += url
            missing.toString()
        }
        assertNull(reader.read(active, proof().creator, false))
        assertNull(reader.read("9".repeat(64), proof().creator, false))
        assertEquals(1, requests.size)
        assertTrue(requests.single().endsWith("asset-index.json"))
    }

    @Test
    fun creatorAliasAndExpertShareRouteShareOneAdmissionWithoutBlockingGithubIndex() = runBlocking {
        withTimeout(5_000L) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var indexCalls = 0
            var renderCalls = 0
            var pageCalls = 0
            val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
                when {
                    url.endsWith("asset-index.json") -> {
                        indexCalls++
                        index().toString()
                    }
                    url.contains("/source/expert/share-v1/") -> {
                        renderCalls++
                        wire().toString()
                    }
                    url.endsWith(".md") -> {
                        pageCalls++
                        page()
                    }
                    else -> error("Unexpected fixture URL")
                }
            }
            val author = async {
                serializedExpertCreatorRequest({ true }) {
                    entered.complete(Unit)
                    release.await()
                    proof().creator
                }
            }
            entered.await()
            val shared = async(start = CoroutineStart.UNDISPATCHED) {
                reader.read(active, proof().creator, false)
            }
            assertEquals(1, indexCalls)
            assertEquals(0, renderCalls)
            assertEquals(0, pageCalls)
            release.complete(Unit)
            assertEquals(proof().creator, author.await())
            assertEquals(proof(), shared.await())
            assertEquals(1, renderCalls)
            assertEquals(1, pageCalls)
        }
    }

    @Test
    fun shareAdmissionReleasesBeforeGithubPageAndAliasCanProceed() = runBlocking {
        withTimeout(5_000L) {
            val renderEntered = CompletableDeferred<Unit>()
            val renderRelease = CompletableDeferred<Unit>()
            val pageEntered = CompletableDeferred<Unit>()
            val pageRelease = CompletableDeferred<Unit>()
            val authorEntered = CompletableDeferred<Unit>()
            val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
                when {
                    url.endsWith("asset-index.json") -> index().toString()
                    url.contains("/source/expert/share-v1/") -> {
                        renderEntered.complete(Unit)
                        runBlocking { withTimeout(4_000L) { renderRelease.await() } }
                        wire().toString()
                    }
                    url.endsWith(".md") -> {
                        pageEntered.complete(Unit)
                        runBlocking { withTimeout(4_000L) { pageRelease.await() } }
                        page()
                    }
                    else -> error("Unexpected fixture URL")
                }
            }
            val shared = async(Dispatchers.IO) { reader.read(active, proof().creator, false) }
            renderEntered.await()
            val author = async(start = CoroutineStart.UNDISPATCHED) {
                serializedExpertCreatorRequest({ true }) {
                    authorEntered.complete(Unit)
                    proof().creator
                }
            }
            assertFalse(authorEntered.isCompleted)
            renderRelease.complete(Unit)
            pageEntered.await()
            // The share request is still doing its GitHub page check, but
            // there is no reason to hold the creator service slot now.
            assertEquals(proof().creator, author.await())
            pageRelease.complete(Unit)
            assertEquals(proof(), shared.await())
        }
    }

    @Test
    fun queuedExpertShareExpiredBeforeAdmissionNeverReadsRenderOrCachesFailure() = runBlocking {
        withTimeout(5_000L) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var now = 100L
            val receipt = ExpertCreatorReceipt(proof().creator, 101L)
            var indexCalls = 0
            var renderCalls = 0
            val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
                when {
                    url.endsWith("asset-index.json") -> {
                        indexCalls++
                        index().toString()
                    }
                    url.contains("/source/expert/share-v1/") -> {
                        renderCalls++
                        wire().toString()
                    }
                    url.endsWith(".md") -> page()
                    else -> error("Unexpected fixture URL")
                }
            }
            val author = async {
                serializedExpertCreatorRequest({ true }) {
                    entered.complete(Unit)
                    release.await()
                    proof().creator
                }
            }
            entered.await()
            val shared = async(start = CoroutineStart.UNDISPATCHED) {
                reader.read(active, proof().creator, false) { receipt.isFresh(now) }
            }
            assertEquals(1, indexCalls)
            assertEquals(0, renderCalls)
            now = 101L
            release.complete(Unit)
            author.await()
            assertNull(shared.await())
            assertEquals(0, renderCalls)
            assertNull(reader.cached(active, proof().creator))
            val renewed = ExpertCreatorReceipt(proof().creator, 102L)
            assertEquals(
                proof(),
                reader.read(active, proof().creator, false) {
                    renewed.isFresh(now)
                }
            )
            assertEquals(1, renderCalls)
        }
    }

    @Test
    fun expertShareExpiryDuringPublicPageOrFirstMetadataStopsEveryRemainingRequest() = runBlocking {
        for (expireAtPage in listOf(true, false)) {
            var now = 100L
            val receipt = ExpertCreatorReceipt(proof().creator, 101L)
            var indexCalls = 0
            var renderCalls = 0
            var pageCalls = 0
            var metadataCalls = 0
            val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
                when {
                    url.endsWith("asset-index.json") -> {
                        indexCalls++
                        index().toString()
                    }
                    url.contains("/source/expert/share-v1/") -> {
                        renderCalls++
                        wire().toString()
                    }
                    url.endsWith(".md") -> {
                        pageCalls++
                        if (expireAtPage) now = 101L
                        page()
                    }
                    url.contains("/releases/assets/") -> {
                        metadataCalls++
                        val asset = verifiedPublicShareAssets(index(), proof())!!.single {
                            url.endsWith("/" + it.id)
                        }
                        if (!expireAtPage && metadataCalls == 1) now = 101L
                        metadata(asset).toString()
                    }
                    else -> error("Unexpected fixture URL")
                }
            }
            assertNull(reader.read(active, proof().creator, true) { receipt.isFresh(now) })
            assertEquals(1, indexCalls)
            assertEquals(1, renderCalls)
            assertEquals(1, pageCalls)
            // Page expiry admits no metadata; first-metadata expiry never
            // reads the second exact asset, even though the first was valid.
            assertEquals(if (expireAtPage) 0 else 1, metadataCalls)
            assertNull(reader.cached(active, proof().creator))
        }
    }

    @Test
    fun unchangedProofUsesSingleFlightCacheAndClickRefreshesEveryWitness() = runBlocking {
        val requests = mutableListOf<String>()
        var now = 100L
        var generationItem = item
        val reader = CanonicalExpertShareReader({ now }) { url, _, _ ->
            requests += url
            when {
                url.endsWith("asset-index.json") -> index().toString()
                url.endsWith(".md") -> page()
                url.contains("/releases/assets/") -> {
                    val asset = verifiedPublicShareAssets(index(), proof())!!.single {
                        url.endsWith("/" + it.id)
                    }
                    metadata(asset).toString()
                }
                else -> wire().put("creatorItemId", generationItem).toString()
            }
        }
        val exact = proof()
        assertEquals(exact, reader.read(active, exact.creator, false))
        assertEquals(exact, reader.read(active, exact.creator, false))
        assertEquals(exact, reader.cached(active, exact.creator))
        assertEquals(3, requests.size)
        assertNull(reader.cached("9".repeat(64), exact.creator))
        generationItem = "1".repeat(32)
        val changed = reader.read(active, exact.creator, true)
        assertEquals(generationItem, changed?.creatorItemId)
        assertFalse(exact == changed)
        assertEquals(8, requests.size)
        now += 31_000L
        assertNull(reader.cached(active, exact.creator))
    }

    @Test
    fun releaseAssetMetadataMustProveExactUploadedPair() {
        val asset = verifiedPublicShareAssets(index(), proof())!!.first()
        assertTrue(validReleaseAssetMetadata(metadata(asset), asset))
        listOf(
            metadata(asset).put("id", 9),
            metadata(asset).put("state", "new"),
            metadata(asset).put("size", 99),
            metadata(asset).put("name", "other.png"),
            metadata(asset).put("digest", "sha256:" + profile),
            metadata(asset).put("digest", JSONObject.NULL),
            metadata(asset).put("browser_download_url", "https://example.invalid")
        ).forEach { assertFalse(validReleaseAssetMetadata(it, asset)) }
    }

    @Test
    fun metadata404OrRedirectRejectsTapWithoutTileMetadataTraffic() = runBlocking {
        var status = 404
        var metadataCalls = 0
        val reader = CanonicalExpertShareReader({ 100L }) { url, _, _ ->
            when {
                url.endsWith("asset-index.json") -> index().toString()
                url.endsWith(".md") -> page()
                url.contains("/releases/assets/") -> {
                    metadataCalls++
                    throw IOException("HTTP " + status)
                }
                else -> wire().toString()
            }
        }
        assertEquals(proof(), reader.read(active, proof().creator, false))
        assertEquals(0, metadataCalls)
        assertNull(reader.read(active, proof().creator, true))
        assertEquals(1, metadataCalls)
        status = 302
        assertNull(reader.read(active, proof().creator, true))
        assertEquals(2, metadataCalls)
    }

    @Test
    fun failedIndexIsSharedAcrossTilesAndProofFailureIsCached() = runBlocking {
        var now = 100L
        var indexCalls = 0
        var proofCalls = 0
        var mode = 0
        val reader = CanonicalExpertShareReader({ now }) { url, _, _ ->
            if (url.endsWith("asset-index.json")) {
                indexCalls++
                when (mode) {
                    0 -> throw IOException("Unavailable")
                    1 -> "invalid-json"
                    else -> index().toString()
                }
            } else {
                proofCalls++
                throw IOException("Unavailable proof")
            }
        }
        repeat(3) { assertNull(reader.read(it.toString().repeat(64), proof().creator, false)) }
        assertEquals(1, indexCalls)
        mode = 1
        now += 31_000L
        repeat(3) { assertNull(reader.read(it.toString().repeat(64), proof().creator, false)) }
        assertEquals(2, indexCalls)
        mode = 2
        now += 31_000L
        repeat(3) { assertNull(reader.read(active, proof().creator, false)) }
        assertEquals(3, indexCalls)
        assertEquals(1, proofCalls)
    }

    @Test
    fun cancellationIsNotCached() = runBlocking {
        var canceled = true
        var calls = 0
        val reader = CanonicalExpertShareReader({ 100L }) { _, _, _ ->
            calls++
            if (canceled) throw CancellationException("Test cancellation")
            index().put("assets", JSONArray()).toString()
        }
        val failure = runCatching { reader.read(active, proof().creator, false) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        canceled = false
        assertNull(reader.read(active, proof().creator, false))
        assertEquals(2, calls)
    }

    @Test
    fun staleVisibleRecordOrProjectionNeverDispatchesChooser() {
        val exact = proof()
        val record = syntheticQuickShareRecipe(source, digest)
        val tapped = CanonicalShareUiState(record, exact.creator, true, active, exact)
        assertTrue(shouldDispatchCanonicalShare(tapped, tapped, exact, active))
        assertFalse(
            shouldDispatchCanonicalShare(tapped, tapped.copy(visible = false), exact, active)
        )
        val otherRecord = syntheticQuickShareRecipe("9".repeat(64), digest)
        assertFalse(
            shouldDispatchCanonicalShare(tapped, tapped.copy(record = otherRecord), exact, active)
        )
        assertFalse(
            shouldDispatchCanonicalShare(tapped, tapped.copy(creator = null), exact, active)
        )
        assertFalse(shouldDispatchCanonicalShare(tapped, tapped, exact, null))
        assertFalse(
            shouldDispatchCanonicalShare(
                tapped,
                tapped,
                exact.copy(creatorItemId = "1".repeat(32)),
                active
            )
        )
    }

    @Test
    fun missingOrChangedActiveRecordNeverProducesShareProof() = runBlocking {
        val record = syntheticQuickShareRecipe(source, digest)
        var projection: String? = null
        var calls = 0
        val lookup: suspend () -> CanonicalExpertShareProof = {
            calls++
            proof()
        }
        assertNull(exactActiveCanonicalExpertShare(record, { projection }, lookup))
        assertEquals(0, calls)
        projection = active
        assertEquals(proof(), exactActiveCanonicalExpertShare(record, { projection }, lookup))
        assertEquals(1, calls)
        assertNull(
            exactActiveCanonicalExpertShare(record, { projection }) {
                projection = null
                proof()
            }
        )
        projection = active
        assertNull(
            exactActiveCanonicalExpertShare(record, { projection }) {
                projection = "9".repeat(64)
                proof()
            }
        )
        projection = active
        assertNull(
            exactActiveCanonicalExpertShare(record, { projection }) {
                val other = ExpertSourceCreator(source, profile, alias, creator)
                proof().copy(creator = other)
            }
        )
    }
}

/** Exercises the actual Compose admission and thumbnail facade without any network or Firebase. */
@RunWith(AndroidJUnit4::class)
class ExpertCanonicalQuickShareGateUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun disabledCapabilityDoesNotConsultProjectionCacheOrReader() {
        val record = syntheticQuickShareRecipe("a".repeat(64), "b".repeat(64))
        val creator =
            ExpertSourceCreator(record.id, record.digest, "c".repeat(32), "@lunar_otter_1234")
        val source = object : ExpertGuestSource {
            override val canShare = false
            override suspend fun recent(): List<ExpertGuestRecipe> =
                error("unexpected gallery read")
            override suspend fun guest(record: ExpertGuestRecipe): ByteArray =
                error("unexpected media read")
            override fun publicMediaLink(record: ExpertGuestRecipe): String =
                error("unexpected hosted share")
            override fun canonicalShareProjection(record: ExpertGuestRecipe): String? =
                error("disabled projection")
            override fun cachedCanonicalShare(
                record: ExpertGuestRecipe,
                creator: ExpertSourceCreator
            ): CanonicalExpertShareProof? = error("disabled cache")
            override suspend fun canonicalShare(
                record: ExpertGuestRecipe,
                creator: ExpertSourceCreator,
                refresh: Boolean
            ): CanonicalExpertShareProof? = error("disabled reader")
        }
        val thumbnails = ExpertGuestThumbnails(source)
        assertFalse(thumbnails.canonicalShareEnabled)
        assertNull(thumbnails.canonicalShareProjection(record))
        assertNull(thumbnails.cachedCanonicalShare(record, creator))
        runBlocking { assertNull(thumbnails.canonicalShare(record, creator)) }
        var shown = true
        compose.setContent {
            val action = rememberCanonicalExpertShare(thumbnails, record, creator, true)
            SideEffect { shown = action != null }
        }
        compose.runOnIdle { assertFalse(shown) }
    }

    @Test
    fun actualComposeShareRejectsTapWhenSnapshotChangesBeforeFreshProof() =
        exerciseFreshComposeShare(changeSnapshot = true)

    @Test
    fun actualComposeShareDispatchesOnlyExactUnchangedProof() =
        exerciseFreshComposeShare(changeSnapshot = false)

    private fun exerciseFreshComposeShare(changeSnapshot: Boolean) {
        val record = syntheticQuickShareRecipe("a".repeat(64), "b".repeat(64))
        val creator =
            ExpertSourceCreator(record.id, record.digest, "c".repeat(32), "@lunar_otter_1234")
        val exact =
            CanonicalExpertShareProof(
                creator,
                "cursor-" + "d".repeat(64),
                "e".repeat(64),
                "f".repeat(32)
            )
        val currentRevision = mutableStateOf(1)
        val visible = mutableStateOf(true)
        val deferred = CompletableDeferred<CanonicalExpertShareProof>()
        val started = AtomicBoolean(false)
        val returned = AtomicBoolean(false)
        val dispatched = AtomicInteger(0)
        val source = object : ExpertGuestSource {
            override val canShare = false
            override val canonicalShareEnabled = true
            override suspend fun recent(): List<ExpertGuestRecipe> =
                error("unexpected gallery read")
            override suspend fun guest(record: ExpertGuestRecipe): ByteArray =
                error("unexpected media read")
            override fun publicMediaLink(record: ExpertGuestRecipe): String =
                error("unexpected hosted share")
            override fun canonicalShareProjection(record: ExpertGuestRecipe): String? =
                canonicalShareSnapshotProjection("0".repeat(64), currentRevision.value)

            override fun cachedCanonicalShare(
                record: ExpertGuestRecipe,
                creator: ExpertSourceCreator
            ): CanonicalExpertShareProof = exact

            override suspend fun canonicalShare(
                record: ExpertGuestRecipe,
                creator: ExpertSourceCreator,
                refresh: Boolean
            ): CanonicalExpertShareProof {
                check(refresh)
                started.set(true)
                val proof = deferred.await()
                returned.set(true)
                return proof
            }
        }
        val thumbnails = ExpertGuestThumbnails(source)
        var action: (() -> Unit)? = null
        compose.setContent {
            val current =
                rememberCanonicalExpertShare(thumbnails, record, creator, visible.value) { _, url ->
                    assertEquals(exact.pageUrl, url)
                    dispatched.incrementAndGet()
                }
            SideEffect { action = current }
        }
        compose.runOnIdle { requireNotNull(action).invoke() }
        compose.waitUntil(5_000) { started.get() }
        if (changeSnapshot) {
            compose.runOnIdle {
                currentRevision.value = 2
                visible.value = false
            }
            compose.runOnIdle { assertNull(action) }
        }
        deferred.complete(exact)
        compose.waitUntil(5_000) { returned.get() }
        if (!changeSnapshot) compose.waitUntil(5_000) { dispatched.get() == 1 }
        compose.runOnIdle { assertEquals(if (changeSnapshot) 0 else 1, dispatched.get()) }
    }
}
