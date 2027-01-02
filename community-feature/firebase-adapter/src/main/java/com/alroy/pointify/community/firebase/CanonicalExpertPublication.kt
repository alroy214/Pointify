package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogCollection
import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.CommunityExpertMedia
import java.io.ByteArrayOutputStream
import java.net.URI
import java.time.Instant
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A closed, numeric instruction. A local bitmap, file path, or URL cannot be encoded here. */
internal data class ExpertPublishRecipe(val subject: Int, val animated: Boolean, val seed: Long) {
    init {
        require(subject in 1..4 && seed in 0L..0xffffffffL)
    }

    fun body(slot: Int): JSONObject {
        require(slot in 1..10)
        val format = if (animated) 1 else 0
        return JSONObject().put("version", 1).put("slot", slot).put("format", format)
            .put("subject", subject).put("style", 0).put("palette", 0).put("motion", format)
            .put("seed", seed).put("confirmed", true)
    }
}

internal class ExpertPublishReview private constructor(
    val media: CommunityExpertMedia,
    val owner: String,
    val designId: String,
    private val receipt: String,
    private val expiry: Instant,
) {
    fun confirmation(actorUid: String, reviewed: CommunityExpertMedia, now: Instant): JSONObject {
        require(actorUid == owner && now.isBefore(expiry) && media.matches(reviewed))
        return JSONObject().put("receipt", receipt).put("reviewedSha256", media.sha256).put("confirmed", true)
    }

    companion object {
        private const val MAX_BASE64 = 349_528
        private val receiptPattern = Regex("[A-Za-z0-9_-]{43}")
        private val reviewKeys = setOf("receipt", "designId", "expiresAt", "media")
        private val mediaKeys = setOf(
            "schema", "mime", "payload", "canvasWidth", "canvasHeight", "hotspotX", "hotspotY",
            "frameCount", "cycleMs", "sha256",
        )

        fun parse(data: JSONObject, owner: String, slot: Int, animated: Boolean, now: Instant): ExpertPublishReview {
            require(data.keys().asSequence().toSet() == reviewKeys && slot in 1..10)
            val id = data.getString("designId")
            require(id == "${pathSegment(owner)}_$slot")
            val receipt = data.getString("receipt").also { require(receiptPattern.matches(it)) }
            val expiry = Instant.parse(data.getString("expiresAt"))
            require(now.isBefore(expiry) && expiry <= now.plusSeconds(16 * 60))
            val media = data.getJSONObject("media")
            require(media.keys().asSequence().toSet() == mediaKeys && media.get("schema") == 1)
            val mime = if (animated) "image/gif" else "image/png"
            require(media.getString("mime") == mime)
            val encoded = media.getString("payload").also { require(it.length in 4..MAX_BASE64) }
            val payload = Base64.getDecoder().decode(encoded)
            require(Base64.getEncoder().encodeToString(payload) == encoded)
            val result = CommunityExpertMedia(
                mime, whole(media, "canvasWidth").toInt(), whole(media, "canvasHeight").toInt(),
                (media.get("hotspotX") as Number).toDouble(), (media.get("hotspotY") as Number).toDouble(),
                whole(media, "frameCount").toInt(), whole(media, "cycleMs"), payload,
            )
            require(result.sha256 == media.getString("sha256"))
            return ExpertPublishReview(result, owner, id, receipt, expiry)
        }

        private fun whole(value: JSONObject, key: String): Long {
            val n = value.get(key)
            require(n is Int || n is Long)
            return (n as Number).toLong().also { require(it in 0..12_000) }
        }
    }
}

/** Instantiate only with the trusted static Preview service origin, never a setting or link. */
internal class CanonicalExpertPublication(
    origin: URI,
    private val authenticatedSession: suspend () -> Pair<String, String>,
    private val now: () -> Instant = Instant::now,
) {
    private val base = origin.also {
        require(it.scheme == "https" && !it.host.isNullOrEmpty() && it.port in setOf(-1, 443))
        require(it.rawPath in setOf("", "/") && it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null)
    }

    suspend fun requestReview(slot: Int, recipe: ExpertPublishRecipe): ExpertPublishReview {
        val (uid, token) = authenticatedSession()
        val response = post("generate", token, recipe.body(slot))
        require(authenticatedSession().first == uid)
        return ExpertPublishReview.parse(response, uid, slot, recipe.animated, now())
    }

    suspend fun publish(review: ExpertPublishReview, exactReviewedMedia: CommunityExpertMedia): String {
        val (uid, token) = authenticatedSession()
        val response = post("publish", token, review.confirmation(uid, exactReviewedMedia, now()))
        require(authenticatedSession().first == uid)
        require(response.keys().asSequence().toSet() == setOf("designId"))
        return response.getString("designId").also { require(it == review.designId) }
    }

    suspend fun myCatalog(owner: String, cursor: String?): ExpertPublicCatalogPage {
        val (uid, token) = authenticatedSession()
        require(uid == owner)
        val query = CatalogQuery(
            collection = CatalogCollection.EXPERT,
            creatorId = owner,
        )
        val request = JSONObject().put("limit", 5).apply {
            cursor?.let { put("cursor", it) }
        }
        val response = post("my-catalog", token, request)
        require(authenticatedSession().first == uid)
        return HttpsExpertPublicCatalogSource.parsePage(response, query, cursor)
    }

    private suspend fun post(operation: String, token: String, request: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            require(token.length in 16..8192 && token.none(Char::isWhitespace))
            val connection = base.resolve("/v1/community/expert/$operation").toURL().openConnection() as HttpsURLConnection
            try {
                val data = request.toString().toByteArray(Charsets.UTF_8)
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.connectTimeout = 8_000
                connection.readTimeout = 20_000
                connection.useCaches = false
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", "application/json")
                connection.setFixedLengthStreamingMode(data.size)
                connection.outputStream.use { it.write(data) }
                require(connection.responseCode == 200 && connection.contentType?.substringBefore(';') == "application/json")
                val output = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        require(size > 0 && output.size() + size <= 360_000)
                        output.write(buffer, 0, size)
                    }
                }
                JSONObject(output.toString(Charsets.UTF_8.name()))
            } finally {
                connection.disconnect()
            }
        }
}
