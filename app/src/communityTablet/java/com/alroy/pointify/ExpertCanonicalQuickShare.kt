package com.alroy.pointify

import android.content.Intent
import android.os.SystemClock
import android.util.LruCache
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

private const val SHARE_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
private const val SHARE_PROOF = "/api/expert/v2/creator/source/expert/share-v1/"
private const val PUBLIC_RAW = "https://raw.githubusercontent.com/alroy214/Pointify/main/docs/community-cursor-library/"
private const val PUBLIC_PAGES = "https://github.com/alroy214/Pointify/blob/main/docs/community-cursor-library/cursors/"
private const val PUBLIC_ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
private const val PUBLIC_ASSET_METADATA = "https://api.github.com/repos/alroy214/Pointify/releases/assets/"
private const val MAX_ASSET_METADATA_BYTES = 16_384
private const val SHARE_TIMEOUT_MS = 24_000
private const val MAX_PROOF_BYTES = 1_024
private const val MAX_INDEX_BYTES = 350_000
private const val MAX_PAGE_BYTES = 16_384
private const val MAX_ASSET_BYTES = 2_000_000
private const val SHARE_CACHE_TTL_MS = 30_000L
private const val SHARE_CACHE_CAPACITY = 16
private val shareDigest = Regex("[a-f0-9]{64}")
private val canonicalStem = Regex("cursor-[a-f0-9]{64}")

internal data class CanonicalExpertShareProof(
    val creator: ExpertSourceCreator,
    val stem: String,
    val profileDigest: String,
    val creatorItemId: String
) {
    val pageUrl: String get() = PUBLIC_PAGES + stem + ".md"
}

internal fun decodeCanonicalExpertShareProof(
    wire: JSONObject,
    id: String,
    digest: String
): CanonicalExpertShareProof {
    val fields = setOf("schema", "publicationId", "sha256", "alias", "name", "stem", "profileSha256", "creatorItemId")
    require(wire.keys().asSequence().toSet() == fields && wire.get("schema") == 1)
    val identity = JSONObject().put("publicationId", wire.get("publicationId"))
        .put("sha256", wire.get("sha256")).put("alias", wire.get("alias")).put("name", wire.get("name"))
    val creator = decodeExpertSourceCreator(identity, id, digest)
    val stem = wire.get("stem") as? String ?: error("Invalid public stem")
    val profile = wire.get("profileSha256") as? String ?: error("Invalid profile digest")
    val item = wire.get("creatorItemId") as? String ?: error("Invalid creator item")
    require(canonicalStem.matches(stem) && shareDigest.matches(profile) && PublicCreatorLink.validOpaqueId(item))
    return CanonicalExpertShareProof(creator, stem, profile, item)
}

private fun positiveWhole(value: Any?): Boolean = when (value) {
    is Int -> value > 0
    is Long -> value > 0L
    else -> false
}

internal data class CanonicalShareAsset(val id: Long, val name: String, val digest: String, val size: Int)

internal fun verifiedPublicShareAssets(
    index: JSONObject, proof: CanonicalExpertShareProof
): List<CanonicalShareAsset>? {
    if (index.keys().asSequence().toSet() != setOf("schema", "release", "assets") ||
        index.get("schema") != 1 || !positiveWhole(index.get("release"))) return null
    val assets = index.getJSONArray("assets")
    fun asset(suffix: String, digest: String): CanonicalShareAsset? {
        val named = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.get("name") == proof.stem + suffix }
        val row = named.singleOrNull() ?: return null
        val size = row.get("size")
        val id = row.get("id")
        val exact = row.keys().asSequence().toSet() == setOf("id", "name", "sha256", "size") &&
            positiveWhole(id) && size is Int && size in 1..MAX_ASSET_BYTES && row.get("sha256") == digest
        return if (exact) {
            CanonicalShareAsset((id as Number).toLong(), proof.stem + suffix, digest, size as Int)
        } else {
            null
        }
    }
    val png = asset(".png", proof.creator.digest) ?: return null
    val profile = asset(".pointify", proof.profileDigest) ?: return null
    return listOf(png, profile).takeIf { png.id != profile.id }
}

internal fun verifiedPublicSharePair(index: JSONObject, proof: CanonicalExpertShareProof): Boolean =
    verifiedPublicShareAssets(index, proof) != null

internal fun validReleaseAssetMetadata(metadata: JSONObject, asset: CanonicalShareAsset): Boolean =
    positiveWhole(metadata.opt("id")) && metadata.optLong("id") == asset.id &&
        metadata.opt("name") == asset.name && metadata.opt("size") == asset.size &&
        metadata.opt("state") == "uploaded" && metadata.opt("digest") == "sha256:" + asset.digest &&
        metadata.opt("browser_download_url") == PUBLIC_ASSETS + asset.name

internal fun verifiedPublicSharePage(markdown: String, proof: CanonicalExpertShareProof): Boolean {
    val handle = proof.creator.name.removePrefix("@")
    val lines = markdown.lineSequence().map { it.trim() }.toList()
    val credit = "[`" + handle + "`](../creators/" + handle + "/)"
    val png = PUBLIC_ASSETS + proof.stem + ".png"
    val profile = PUBLIC_ASSETS + proof.stem + ".pointify"
    val downloads = "[**Download image**](" + png + ") · [**Download cursor profile**](" + profile + ")"
    val imageStart = "<a href=\"" + png + "\"><img src=\"" + png + "\" "
    return lines.filter { it.startsWith("Type:") } == listOf("Type: Expert") &&
        lines.filter { "../creators/" in it } == listOf(credit) && lines.count { it == downloads } == 1 &&
        lines.count { it.startsWith(imageStart) } == 1
}

private fun readShareText(url: String, cap: Int, allowedMime: Set<String>): String {
    val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
    val started = SystemClock.elapsedRealtime()
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = SHARE_TIMEOUT_MS
        connection.readTimeout = SHARE_TIMEOUT_MS
        connection.setRequestProperty("Accept", allowedMime.joinToString(", "))
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Cache-Control", "no-cache")
        require(connection.responseCode == HttpURLConnection.HTTP_OK)
        require(connection.contentType?.substringBefore(';')?.trim() in allowedMime)
        require(connection.contentEncoding == null)
        val expected = creatorContentLength(connection.headerFields, cap)
        return connection.inputStream.use { input ->
            readBoundedCreatorBody(input, expected, cap) {
                SystemClock.elapsedRealtime() - started <= SHARE_TIMEOUT_MS
            }.decodeToString(throwOnInvalidSequence = true)
        }
    } finally {
        connection.disconnect()
    }
}

private data class ShareCacheKey(val projection: String, val creator: ExpertSourceCreator)
private data class TimedShare(val at: Long, val proof: CanonicalExpertShareProof?)
private data class TimedIndex(val at: Long, val value: JSONObject?)

private inline fun <T> shareReadOrNull(block: () -> T): T? = try {
    block()
} catch (error: Exception) {
    if (error is CancellationException) throw error
    null
}

/** One source instance, bounded TTL, no polling, exact identity keys. */
internal class CanonicalExpertShareReader(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val readText: (String, Int, Set<String>) -> String = ::readShareText
) {
    private val serialized = Mutex()
    private val proofs = LruCache<ShareCacheKey, TimedShare>(SHARE_CACHE_CAPACITY)
    private var index: TimedIndex? = null

    private fun fresh(at: Long): Boolean = clock() - at in 0L..SHARE_CACHE_TTL_MS

    fun cached(projection: String, creator: ExpertSourceCreator): CanonicalExpertShareProof? =
        proofs.get(ShareCacheKey(projection, creator))?.takeIf { fresh(it.at) }?.proof

    private fun currentIndex(force: Boolean): JSONObject? {
        if (!force) index?.takeIf { fresh(it.at) }?.let { return it.value }
        val result = shareReadOrNull {
            val raw = readText(
                PUBLIC_RAW + "asset-index.json", MAX_INDEX_BYTES, setOf("text/plain", "application/json")
            )
            JSONObject(raw)
        }
        index = TimedIndex(clock(), result)
        return result
    }

    suspend fun read(projection: String, creator: ExpertSourceCreator, force: Boolean): CanonicalExpertShareProof? =
        serialized.withLock {
            val key = ShareCacheKey(projection, creator)
            if (!force) proofs.get(key)?.takeIf { fresh(it.at) }?.let { return@withLock it.proof }
            if (force) proofs.remove(key)
            currentCoroutineContext().ensureActive()
            val publicIndex = currentIndex(force)
            val result = publicIndex?.let { shareReadOrNull { readExactPair(it, creator, force) } }
            currentCoroutineContext().ensureActive()
            proofs.put(key, TimedShare(clock(), result))
            result
        }

    private fun readExactPair(
        publicIndex: JSONObject, creator: ExpertSourceCreator, force: Boolean
    ): CanonicalExpertShareProof? {
        val id = creator.publicationId
        val digest = creator.digest
        require(creator.matches(id, digest) && shareDigest.matches(id) && shareDigest.matches(digest))
        // This only skips obvious absences. A digest match is NOT an identity proof.
        if (!hasPublicPngCandidate(publicIndex, digest)) return null
        val raw = readText(SHARE_ORIGIN + SHARE_PROOF + id + "/" + digest, MAX_PROOF_BYTES, setOf("application/json"))
        val proof = decodeCanonicalExpertShareProof(JSONObject(raw), id, digest)
        if (proof.creator != creator) return null
        val assets = verifiedPublicShareAssets(publicIndex, proof) ?: return null
        val page = readText(
            PUBLIC_RAW + "cursors/" + proof.stem + ".md", MAX_PAGE_BYTES, setOf("text/plain", "text/markdown")
        )
        if (!verifiedPublicSharePage(page, proof)) return null
        // On a tap only, prove both named assets remain uploaded to this canonical release.
        if (force && !assets.all(::releaseAssetExists)) return null
        return proof
    }

    private fun releaseAssetExists(asset: CanonicalShareAsset): Boolean {
        val raw = readText(
            PUBLIC_ASSET_METADATA + asset.id, MAX_ASSET_METADATA_BYTES, setOf("application/json")
        )
        return validReleaseAssetMetadata(JSONObject(raw), asset)
    }
}

private fun hasPublicPngCandidate(index: JSONObject, digest: String): Boolean {
    if (index.keys().asSequence().toSet() != setOf("schema", "release", "assets") ||
        index.get("schema") != 1 || !positiveWhole(index.get("release"))
    ) return false
    val assets = index.getJSONArray("assets")
    return (0 until assets.length()).any { i ->
        val row = assets.getJSONObject(i)
        val name = row.get("name") as? String
        row.get("sha256") == digest && name != null && name.endsWith(".png") &&
            canonicalStem.matches(name.removeSuffix(".png"))
    }
}

internal suspend fun exactActiveCanonicalExpertShare(
    record: ExpertGuestRecipe,
    activeProjection: () -> String?,
    lookup: suspend () -> CanonicalExpertShareProof?
): CanonicalExpertShareProof? {
    if (record.mime != "image/png" || !shareDigest.matches(record.id) || !shareDigest.matches(record.digest)) {
        return null
    }
    val source = activeProjection()?.takeIf(shareDigest::matches) ?: return null
    currentCoroutineContext().ensureActive()
    val proof = lookup()
    currentCoroutineContext().ensureActive()
    return proof?.takeIf { activeProjection() == source && it.creator.matches(record.id, record.digest) }
}

internal data class CanonicalShareUiState(
    val record: ExpertGuestRecipe, val creator: ExpertSourceCreator?, val visible: Boolean,
    val projection: String?, val expected: CanonicalExpertShareProof?
)

internal fun shouldDispatchCanonicalShare(
    tapped: CanonicalShareUiState, current: CanonicalShareUiState, fresh: CanonicalExpertShareProof?,
    activeProjection: String?
): Boolean = tapped == current && current.visible && fresh != null && fresh == current.expected &&
    current.creator == fresh.creator && fresh.creator.matches(current.record.id, current.record.digest) &&
    current.projection != null && current.projection == activeProjection

@Composable
internal fun rememberCanonicalExpertShare(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertSourceCreator?,
    visible: Boolean
): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val projection = thumbnails.canonicalShareProjection(record)
    val cached = remember(thumbnails, record, creator, visible, projection) {
        if (visible && creator != null && projection != null) {
            thumbnails.cachedCanonicalShare(record, creator)?.let { projection to it }
        } else {
            null
        }
    }
    val proof by produceState<Pair<String, CanonicalExpertShareProof>?>(
        cached, thumbnails, record, creator, visible, projection
    ) {
        value = cached
        if (cached == null && visible && creator != null && projection != null) {
            value = guestRead { thumbnails.canonicalShare(record, creator) }.getOrNull()
                ?.takeIf { it.creator == creator }?.let { projection to it }
        }
    }
    var busy by remember(thumbnails, record, projection) { mutableStateOf(false) }
    var rejected by remember(thumbnails, record, proof) { mutableStateOf(false) }
    val expected = proof?.takeIf { visible && it.first == projection && it.second.creator == creator && !rejected }
        ?.second
    val tapped = CanonicalShareUiState(record, creator, visible, projection, expected)
    val latest by rememberUpdatedState(tapped)
    val latestThumbnails by rememberUpdatedState(thumbnails)
    if (expected == null) return null
    return {
        if (!busy && latest == tapped && latestThumbnails === thumbnails) {
            busy = true
            scope.launch {
                try {
                    val fresh = guestRead {
                        thumbnails.canonicalShare(record, expected.creator, refresh = true)
                    }.getOrNull()
                    currentCoroutineContext().ensureActive()
                    val sameSource = latestThumbnails === thumbnails
                    val currentProjection = latestThumbnails.canonicalShareProjection(latest.record)
                    if (sameSource && shouldDispatchCanonicalShare(tapped, latest, fresh, currentProjection)) {
                        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, expected.pageUrl)
                        context.startActivity(Intent.createChooser(intent, null))
                    } else if (sameSource && latest == tapped) {
                        rejected = true
                        Toast.makeText(context, R.string.expert_v2_media_unavailable, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    busy = false
                }
            }
        }
    }
}
