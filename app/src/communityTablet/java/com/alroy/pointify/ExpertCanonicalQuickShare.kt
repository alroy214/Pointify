package com.alroy.pointify

import android.os.SystemClock
import android.util.LruCache
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject

private const val SHARE_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
private const val SHARE_PROOF = "/api/expert/v2/creator/source/expert/share-v1/"
private const val PUBLIC_RAW =
    "https://raw.githubusercontent.com/" + "alroy214/Pointify/main/docs/community-cursor-library/"
private const val PUBLIC_PAGES =
    "https://github.com/" + "alroy214/Pointify/blob/main/docs/community-cursor-library/cursors/"
private const val PUBLIC_ASSETS =
    "https://github.com/" + "alroy214/Pointify/releases/download/community-cursor-library/"
private const val PUBLIC_ASSET_METADATA =
    "https://api.github.com/" + "repos/alroy214/Pointify/releases/assets/"
private const val MAX_ASSET_METADATA_BYTES = 16_384
private const val SHARE_TIMEOUT_MS = 24_000
private const val MAX_PROOF_BYTES = 1_024
private const val MAX_INDEX_BYTES = 350_000
private const val MAX_PAGE_BYTES = 16_384
private const val MAX_ASSET_BYTES = 2_000_000
private const val SHARE_CACHE_TTL_MS = 30_000L
private const val SHARE_CACHE_CAPACITY = 16
private const val SHARE_UNSIGNED_BYTE_MASK = 0xff
internal val shareDigest = Regex("[a-f0-9]{64}")

internal fun canonicalShareSnapshotProjection(source: String?, revision: Int): String? {
    if (source == null || !shareDigest.matches(source)) return null
    return MessageDigest.getInstance("SHA-256")
        .digest(("pointify-quick-share-v1:" + revision + ":" + source).encodeToByteArray())
        .joinToString("") { "%02x".format(it.toInt() and SHARE_UNSIGNED_BYTE_MASK) }
}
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
    val fields =
        setOf(
            "schema",
            "publicationId",
            "sha256",
            "alias",
            "name",
            "stem",
            "profileSha256",
            "creatorItemId"
        )
    require(wire.keys().asSequence().toSet() == fields && wire.get("schema") == 1)
    val identity = JSONObject().put("publicationId", wire.get("publicationId"))
        .put(
            "sha256",
            wire.get("sha256")
        ).put("alias", wire.get("alias")).put("name", wire.get("name"))
    val creator = decodeExpertSourceCreator(identity, id, digest)
    val stem = wire.get("stem") as? String ?: error("Invalid public stem")
    val profile = wire.get("profileSha256") as? String ?: error("Invalid profile digest")
    val item = wire.get("creatorItemId") as? String ?: error("Invalid creator item")
    require(
        canonicalStem.matches(stem) && shareDigest.matches(profile) &&
            PublicCreatorLink.validOpaqueId(item)
    )
    return CanonicalExpertShareProof(creator, stem, profile, item)
}

private fun positiveWhole(value: Any?): Boolean = when (value) {
    is Int -> value > 0
    is Long -> value > 0L
    else -> false
}

internal data class CanonicalShareAsset(
    val id: Long,
    val name: String,
    val digest: String,
    val size: Int
)

internal fun verifiedPublicShareAssets(
    index: JSONObject,
    proof: CanonicalExpertShareProof
): List<CanonicalShareAsset>? =
    verifiedCanonicalShareAssets(index, proof.stem, proof.creator.digest, proof.profileDigest)

private fun verifiedCanonicalShareAssets(
    index: JSONObject,
    stem: String,
    imageDigest: String,
    profileDigest: String
): List<CanonicalShareAsset>? {
    if (!validShareIndex(index)) return null
    val assets = index.getJSONArray("assets")
    fun asset(suffix: String, digest: String): CanonicalShareAsset? {
        val named = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.get("name") == stem + suffix }
        val row = named.singleOrNull() ?: return null
        val size = row.get("size")
        val id = row.get("id")
        val exact = row.keys().asSequence().toSet() == setOf("id", "name", "sha256", "size") &&
            positiveWhole(id) && size is Int && size in 1..MAX_ASSET_BYTES &&
            row.get("sha256") == digest
        return if (exact) {
            CanonicalShareAsset((id as Number).toLong(), stem + suffix, digest, size as Int)
        } else {
            null
        }
    }
    val png = asset(".png", imageDigest)
    val profile = asset(".pointify", profileDigest)
    return if (png != null && profile != null &&
        png.id != profile.id
    ) {
        listOf(png, profile)
    } else {
        null
    }
}

internal fun verifiedPublicSharePair(index: JSONObject, proof: CanonicalExpertShareProof): Boolean =
    verifiedPublicShareAssets(index, proof) != null

internal fun validReleaseAssetMetadata(metadata: JSONObject, asset: CanonicalShareAsset): Boolean =
    positiveWhole(metadata.opt("id")) && metadata.optLong("id") == asset.id &&
        metadata.opt("name") == asset.name && metadata.opt("size") == asset.size &&
        metadata.opt("state") == "uploaded" && metadata.opt("digest") == "sha256:" + asset.digest &&
        metadata.opt("browser_download_url") == PUBLIC_ASSETS + asset.name

internal fun verifiedPublicSharePage(markdown: String, proof: CanonicalExpertShareProof): Boolean =
    verifiedCanonicalSharePage(markdown, proof.stem, proof.creator.name, "Expert")

private fun verifiedCanonicalSharePage(
    markdown: String,
    stem: String,
    creatorName: String,
    type: String
): Boolean {
    val handle = creatorName.removePrefix("@")
    val lines = markdown.lineSequence().map { it.trim() }.toList()
    val credit = "[`" + handle + "`](../creators/" + handle + "/)"
    val png = PUBLIC_ASSETS + stem + ".png"
    val profile = PUBLIC_ASSETS + stem + ".pointify"
    val downloads =
        "[**Download image**](" + png + ") · [**Download cursor profile**](" + profile + ")"
    val imageStart = "<a href=\"" + png + "\"><img src=\"" + png + "\" "
    return lines.filter { it.startsWith("Type:") } == listOf("Type: $type") &&
        lines.filter { "../creators/" in it } == listOf(credit) &&
        lines.count { it == downloads } == 1 &&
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
} catch (error: CancellationException) {
    throw error
} catch (_: IOException) {
    null
} catch (_: JSONException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: IllegalStateException) {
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
                PUBLIC_RAW + "asset-index.json",
                MAX_INDEX_BYTES,
                setOf("text/plain", "application/json")
            )
            JSONObject(raw)
        }
        index = TimedIndex(clock(), result)
        return result
    }

    suspend fun read(
        projection: String,
        creator: ExpertSourceCreator,
        force: Boolean
    ): CanonicalExpertShareProof? = serialized.withLock {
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
        publicIndex: JSONObject,
        creator: ExpertSourceCreator,
        force: Boolean
    ): CanonicalExpertShareProof? {
        val id = creator.publicationId
        val digest = creator.digest
        require(
            creator.matches(id, digest) && shareDigest.matches(id) && shareDigest.matches(digest)
        )
        // This only skips obvious absences. A digest match is NOT an identity proof.
        if (!hasPublicPngCandidate(publicIndex, digest)) return null
        val raw =
            readText(
                SHARE_ORIGIN + SHARE_PROOF + id + "/" + digest,
                MAX_PROOF_BYTES,
                setOf("application/json")
            )
        val proof = decodeCanonicalExpertShareProof(JSONObject(raw), id, digest)
        val assets = verifiedPublicShareAssets(publicIndex, proof)
        val verified = proof.creator == creator && assets != null && exactPageExists(proof)
        // On a tap only, prove both named assets remain uploaded to this canonical release.
        val present = verified && (!force || assets.orEmpty().all(::releaseAssetExists))
        return proof.takeIf { present }
    }

    private fun exactPageExists(proof: CanonicalExpertShareProof): Boolean {
        val page = readText(
            PUBLIC_RAW + "cursors/" + proof.stem + ".md",
            MAX_PAGE_BYTES,
            setOf("text/plain", "text/markdown")
        )
        return verifiedPublicSharePage(page, proof)
    }

    private fun releaseAssetExists(asset: CanonicalShareAsset): Boolean {
        val raw = readText(
            PUBLIC_ASSET_METADATA + asset.id,
            MAX_ASSET_METADATA_BYTES,
            setOf("application/json")
        )
        return validReleaseAssetMetadata(JSONObject(raw), asset)
    }
}

private fun validShareIndex(index: JSONObject): Boolean =
    index.keys().asSequence().toSet() == setOf("schema", "release", "assets") &&
        index.get("schema") == 1 && positiveWhole(index.get("release"))

private fun hasPublicPngCandidate(index: JSONObject, digest: String): Boolean {
    if (!validShareIndex(index)) return false
    val assets = index.getJSONArray("assets")
    return (0 until assets.length()).any { i ->
        val row = assets.getJSONObject(i)
        val name = row.get("name") as? String
        row.get("sha256") == digest && name != null && name.endsWith(".png") &&
            canonicalStem.matches(name.removeSuffix(".png"))
    }
}

private val regularWireDate = Regex(
    "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?Z"
)
private val regularProofHandle = Regex(
    "@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|" +
        "velvet)_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|" +
        "quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)

internal data class CanonicalRegularShareProof(
    val alias: String,
    val name: String,
    val marker: PublicCreatorMarker,
    val stem: String,
    val profileDigest: String,
    val revision: String
) {
    val pageUrl: String get() = PUBLIC_PAGES + stem + ".md"
}

internal fun decodeCanonicalRegularShareProof(
    wire: JSONObject,
    alias: String,
    name: String,
    marker: PublicCreatorMarker
): CanonicalRegularShareProof {
    require(
        marker.kind == PublicCreatorKind.Regular &&
            marker.publishedAt?.let(regularWireDate::matches) == true
    )
    require(PublicCreatorLink.validOpaqueId(alias) && PublicCreatorLink.validOpaqueId(marker.id))
    require(regularProofHandle.matches(name) && shareDigest.matches(marker.imageDigest))
    require(
        wire.keys().asSequence().toSet() == setOf(
            "schema", "alias", "name", "creatorItemId", "publishedAt", "sha256",
            "profileSha256", "stem", "revision"
        )
    )
    require(
        wire.get("schema") == 1 && wire.get("alias") == alias && wire.get("name") == name &&
            wire.get("creatorItemId") == marker.id && wire.get("publishedAt") == marker.publishedAt &&
            wire.get("sha256") == marker.imageDigest
    )
    val stem = wire.get("stem") as? String ?: error("Invalid public stem")
    val profile = wire.get("profileSha256") as? String ?: error("Invalid profile digest")
    val revision = wire.get("revision") as? String ?: error("Invalid share revision")
    require(
        canonicalStem.matches(stem) && shareDigest.matches(profile) &&
            PublicCreatorLink.validOpaqueId(revision)
    )
    return CanonicalRegularShareProof(alias, name, marker, stem, profile, revision)
}

internal fun shouldDispatchCanonicalRegularShare(
    expected: CanonicalRegularShareProof,
    fresh: CanonicalRegularShareProof?,
    activeMarker: PublicCreatorMarker?,
    samePortfolio: Boolean,
    sameBitmap: Boolean,
    activeProof: CanonicalRegularShareProof?
): Boolean = fresh == expected && activeMarker == expected.marker &&
    samePortfolio && sameBitmap && activeProof == expected

/** No polling; explicit selected row only. An image candidate never authorizes a link. */
internal class CanonicalRegularShareReader(
    private val readText: (String, Int, Set<String>) -> String = ::readShareText
) {
    suspend fun read(
        alias: String,
        name: String,
        marker: PublicCreatorMarker
    ): CanonicalRegularShareProof? {
        if (marker.kind != PublicCreatorKind.Regular || !PublicCreatorLink.validOpaqueId(alias) ||
            !PublicCreatorLink.validOpaqueId(marker.id) || !regularProofHandle.matches(name) ||
            !shareDigest.matches(marker.imageDigest)
        ) return null
        val date = marker.publishedAt?.takeIf(regularWireDate::matches) ?: return null
        currentCoroutineContext().ensureActive()
        val result = shareReadOrNull {
            val index = JSONObject(
                readText(
                    PUBLIC_RAW + "asset-index.json",
                    MAX_INDEX_BYTES,
                    setOf("text/plain", "application/json")
                )
            )
            if (!hasPublicPngCandidate(index, marker.imageDigest)) return@shareReadOrNull null
            val route = "/api/expert/v2/creator/" + alias + "/regular/share-v1/" +
                marker.id + "/" + marker.imageDigest + "/" + date
            val wire = JSONObject(readText(SHARE_ORIGIN + route, MAX_PROOF_BYTES, setOf("application/json")))
            val proof = decodeCanonicalRegularShareProof(wire, alias, name, marker)
            val assets = verifiedCanonicalShareAssets(index, proof.stem, marker.imageDigest, proof.profileDigest)
                ?: return@shareReadOrNull null
            val page = readText(
                PUBLIC_RAW + "cursors/" + proof.stem + ".md",
                MAX_PAGE_BYTES,
                setOf("text/plain", "text/markdown")
            )
            if (!verifiedCanonicalSharePage(page, proof.stem, proof.name, "Regular")) return@shareReadOrNull null
            if (!assets.all {
                    val metadata = JSONObject(
                        readText(PUBLIC_ASSET_METADATA + it.id, MAX_ASSET_METADATA_BYTES, setOf("application/json"))
                    )
                    validReleaseAssetMetadata(metadata, it)
                }
            ) return@shareReadOrNull null
            proof
        }
        currentCoroutineContext().ensureActive()
        return result
    }
}
