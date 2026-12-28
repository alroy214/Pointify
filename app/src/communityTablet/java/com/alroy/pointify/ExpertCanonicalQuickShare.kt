package com.alroy.pointify

import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val SHARE_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
private const val SHARE_PROOF = "/api/expert/v2/creator/source/expert/share-v1/"
private const val PUBLIC_RAW = "https://raw.githubusercontent.com/alroy214/Pointify/main/docs/community-cursor-library/"
private const val PUBLIC_PAGES = "https://github.com/alroy214/Pointify/blob/main/docs/community-cursor-library/cursors/"
private const val PUBLIC_ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
private const val SHARE_TIMEOUT_MS = 24_000
private const val MAX_PROOF_BYTES = 1_024
private const val MAX_INDEX_BYTES = 350_000
private const val MAX_PAGE_BYTES = 16_384
private const val MAX_ASSET_BYTES = 2_000_000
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

private fun positiveWhole(value: Any): Boolean = when (value) {
    is Int -> value > 0
    is Long -> value > 0L
    else -> false
}

internal fun verifiedPublicSharePair(index: JSONObject, proof: CanonicalExpertShareProof): Boolean {
    if (index.keys().asSequence().toSet() != setOf("schema", "release", "assets") ||
        index.get("schema") != 1 || !positiveWhole(index.get("release"))) return false
    val assets = index.getJSONArray("assets")
    fun matches(suffix: String, digest: String): Boolean {
        val named = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.get("name") == proof.stem + suffix }
        val row = named.singleOrNull() ?: return false
        val size = row.get("size")
        return row.keys().asSequence().toSet() == setOf("id", "name", "sha256", "size") &&
            positiveWhole(row.get("id")) && size is Int && size in 1..MAX_ASSET_BYTES && row.get("sha256") == digest
    }
    return matches(".png", proof.creator.digest) && matches(".pointify", proof.profileDigest)
}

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

internal fun readCanonicalExpertShareProof(id: String, digest: String): CanonicalExpertShareProof {
    require(shareDigest.matches(id) && shareDigest.matches(digest))
    val raw = readShareText(SHARE_ORIGIN + SHARE_PROOF + id + "/" + digest, MAX_PROOF_BYTES, setOf("application/json"))
    val proof = decodeCanonicalExpertShareProof(JSONObject(raw), id, digest)
    val index = readShareText(PUBLIC_RAW + "asset-index.json", MAX_INDEX_BYTES, setOf("text/plain", "application/json"))
    require(verifiedPublicSharePair(JSONObject(index), proof))
    val page = readShareText(PUBLIC_RAW + "cursors/" + proof.stem + ".md", MAX_PAGE_BYTES, setOf("text/plain", "text/markdown"))
    require(verifiedPublicSharePage(page, proof))
    return proof
}

internal suspend fun exactActiveCanonicalExpertShare(
    record: ExpertGuestRecipe,
    activeProjection: () -> String?,
    lookup: suspend () -> CanonicalExpertShareProof
): CanonicalExpertShareProof? {
    if (record.mime != "image/png" || !shareDigest.matches(record.id) || !shareDigest.matches(record.digest)) return null
    val source = activeProjection()?.takeIf(shareDigest::matches) ?: return null
    currentCoroutineContext().ensureActive()
    val proof = lookup()
    currentCoroutineContext().ensureActive()
    return proof.takeIf { activeProjection() == source && it.creator.matches(record.id, record.digest) }
}

@Composable
internal fun rememberCanonicalExpertShare(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertSourceCreator?,
    visible: Boolean
): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val proof by produceState<CanonicalExpertShareProof?>(null, thumbnails, record, creator, visible) {
        value = null
        if (visible && creator != null) {
            value = guestRead { thumbnails.canonicalShare(record) }.getOrNull()?.takeIf { it.creator == creator }
        }
    }
    var busy by remember(thumbnails, record) { mutableStateOf(false) }
    var rejected by remember(thumbnails, record, proof) { mutableStateOf(false) }
    val expected = proof?.takeIf { visible && it.creator == creator && !rejected } ?: return null
    return {
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val fresh = guestRead { thumbnails.canonicalShare(record) }.getOrNull()
                    if (fresh != null && fresh == expected) {
                        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, fresh.pageUrl)
                        context.startActivity(Intent.createChooser(intent, null))
                    } else {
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
