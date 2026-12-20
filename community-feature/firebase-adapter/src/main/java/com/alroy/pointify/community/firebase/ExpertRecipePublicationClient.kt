package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private val expertReceipt = Regex("[0-9a-f]{64}")

data class ExpertRecipeJob(val id: String, val status: String, val publicId: String?)

@ConsistentCopyVisibility
data class ExpertGuestRecipe internal constructor(
    val id: String,
    val mime: String,
    val digest: String,
    val hotspotX: Double,
    val hotspotY: Double
)

class ExpertRecipeReview internal constructor(
    internal val jobId: String,
    internal val owner: String,
    val mime: String,
    val digest: String,
    val hotspotX: Double,
    val hotspotY: Double,
    private val contents: ByteArray
) {
    fun bytes(): ByteArray = contents.copyOf()
}

/** A trusted Preview origin, never a link or a user setting. */
class ExpertRecipePublicationClient(
    origin: URI,
    private val session: suspend () -> Pair<String, String>
) {
    private val base = origin.also {
        require(it.scheme == "https" && !it.host.isNullOrEmpty() && it.port in setOf(-1, 443))
        require(
            it.rawPath in setOf("", "/") && it.rawUserInfo == null && it.rawQuery == null &&
                it.rawFragment == null
        )
    }

    /**
     * Wake the trusted Preview dispatcher for the existing receipt. GET state remains authoritative.
     * This command never supplies a provider, recipe, user ID or a confirmation.
     */
    suspend fun dispatch(slot: Int, ownerRequired: String? = null) {
        require(slot in 1..10)
        val (owner, token) = session()
        require(ownerRequired == null || ownerRequired == owner)
        val result =
            exchange("slots/$slot/dispatch", token, null, "application/json", emptyPost = true)
        require(session().first == owner)
        val data = JSONObject(result.bytes.decodeToString())
        val status = data.getString("status")
        val expected = when (result.code) {
            200 -> setOf("ready_for_review")
            202 -> setOf(
                "rendering",
                "backup_queued",
                "wait_for_primary",
                "ready_for_review",
                "published",
                "expired"
            )
            503 -> setOf("queued")
            else -> emptySet()
        }
        require(status in expected)
        receipt(data.getString("jobId"))
    }

    suspend fun state(slot: Int, ownerRequired: String? = null): ExpertRecipeJob {
        require(slot in 1..10)
        val data = authenticated("slots/$slot", ownerRequired = ownerRequired).second
        val job = receipt(data.getString("jobId"))
        val status = data.getString("status")
        require(
            status in
                setOf(
                    "submitted",
                    "queued",
                    "rendering",
                    "ready_for_review",
                    "published",
                    "waiting_for_retry",
                    "expired"
                )
        )
        val published = if (status == "published") receipt(data.getString("id")) else null
        return ExpertRecipeJob(job, status, published)
    }

    /** Follow one immutable job; the server alone decides if a retry may switch providers. */
    suspend fun awaitReview(slot: Int, owner: String, initial: ExpertRecipeJob): ExpertRecipeJob {
        var latest = initial
        var attempts = 0
        withTimeoutOrNull(270_000) {
            while (latest.status in setOf("submitted", "queued", "rendering", "waiting_for_retry")) {
                if (latest.status != "rendering" && attempts < 4) {
                    attempts++
                    try {
                        dispatch(slot, owner)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // A transport failure can occur after admission. Read state before deciding.
                    }
                }
                delay(if (latest.status == "rendering") 5_000 else 8_000)
                latest = state(slot, owner).also { require(it.id == initial.id) }
            }
        }
        return latest
    }

    suspend fun review(jobId: String): ExpertRecipeReview {
        val job = receipt(jobId)
        val (owner, data) = authenticated("jobs/$job/review")
        require(data.getString("status") == "ready_for_review")
        val mime = data.getString("mime")
        require(mime in setOf("image/png", "image/gif"))
        val encoded = data.getString("payloadBase64")
        require(encoded.length in 4..349_528)
        val bytes = Base64.getDecoder().decode(encoded)
        val digest = receipt(data.getString("sha256"))
        require(bytes.size in 1..262_144 && Base64.getEncoder().encodeToString(bytes) == encoded)
        require(hash(bytes) == digest)
        val x = data.getDouble("hotspotX")
        val y = data.getDouble("hotspotY")
        require(x >= 0 && x < 1 && y >= 0 && y < 1)
        return ExpertRecipeReview(job, owner, mime, digest, x, y, bytes)
    }

    suspend fun confirm(item: ExpertRecipeReview): String {
        val (owner, data) = authenticated(
            "jobs/${receipt(item.jobId)}/publish",
            JSONObject().put("confirmed", true).put("reviewedSha256", item.digest),
            ownerRequired = item.owner
        )
        require(owner == item.owner && data.getString("status") == "published")
        return receipt(data.getString("id"))
    }

    suspend fun recent(): List<ExpertGuestRecipe> {
        val rows = JSONObject(
            read("catalog", null, null, "application/json").decodeToString()
        ).getJSONArray("items")
        require(rows.length() <= 20)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            require(
                row.keys().asSequence().toSet() ==
                    setOf("id", "mime", "sha256", "hotspotX", "hotspotY")
            )
            val mime = row.getString("mime")
            require(mime in setOf("image/png", "image/gif"))
            val x = row.getDouble("hotspotX")
            val y = row.getDouble("hotspotY")
            require(x >= 0 && x < 1 && y >= 0 && y < 1)
            ExpertGuestRecipe(
                receipt(row.getString("id")),
                mime,
                receipt(row.getString("sha256")),
                x,
                y
            )
        }.also { list -> require(list.distinctBy { it.id }.size == list.size) }
    }

    suspend fun guest(record: ExpertGuestRecipe): ByteArray {
        require(record.mime in setOf("image/png", "image/gif"))
        return read("public/${receipt(record.id)}", null, null, record.mime).also {
            require(it.isNotEmpty() && hash(it) == record.digest)
        }
    }

    private suspend fun authenticated(
        path: String,
        body: JSONObject? = null,
        ownerRequired: String? = null
    ): Pair<String, JSONObject> {
        val (owner, token) = session()
        require(ownerRequired == null || ownerRequired == owner)
        val response = read(path, token, body, "application/json")
        require(session().first == owner)
        return owner to JSONObject(response.decodeToString())
    }

    internal suspend fun finalizeRegular(
        publication: CommittedRegularPublication,
        ownerRequired: String,
    ): RegularFinalizationResult {
        val (owner, token) = session()
        require(owner == ownerRequired)
        require(token.matches(Regex("[A-Za-z0-9._-]{16,4096}")))
        val reply = exchange(
            publication.finalizationPath(),
            token,
            publication.finalizationBody(),
            "application/json",
            regularFinalize = true,
        )
        val data = JSONObject(reply.bytes.decodeToString())
        require(data.length() == 1 && data.has("status"))
        return when {
            reply.code == 200 && data.getString("status") == "ready" -> RegularFinalizationResult.READY
            reply.code == 503 && data.getString("status") == "unavailable" -> RegularFinalizationResult.RETRY
            else -> RegularFinalizationResult.STOP
        }
    }

    private data class WireResponse(val code: Int, val bytes: ByteArray)

    private suspend fun read(
        path: String,
        token: String?,
        body: JSONObject?,
        mime: String
    ): ByteArray {
        val response = exchange(path, token, body, mime)
        require(response.code == 200)
        return response.bytes
    }

    private suspend fun exchange(
        path: String,
        token: String?,
        body: JSONObject?,
        mime: String,
        emptyPost: Boolean = false,
        regularFinalize: Boolean = false,
    ): WireResponse = withContext(Dispatchers.IO) {
        require(token == null || (token.length in 16..8192 && token.none(Char::isWhitespace)))
        val conn = base.resolve(
            "/api/expert/v2/$path"
        ).toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = if (body == null && !emptyPost) "GET" else "POST"
            conn.connectTimeout = 8_000
            conn.readTimeout = 20_000
            conn.useCaches = false
            conn.setRequestProperty("Accept", mime)
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null || emptyPost) {
                val data = body?.toString()?.encodeToByteArray() ?: ByteArray(0)
                conn.doOutput = true
                if (body != null) conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(data.size)
                conn.outputStream.use { it.write(data) }
            }
            val code = conn.responseCode
            require(when {
                regularFinalize -> code in setOf(200, 503) // 409/403/404 never retry.
                emptyPost -> code in setOf(200, 202, 503)
                else -> code == 200
            })
            require(conn.contentType?.substringBefore(';') == mime)
            val cap = when {
                regularFinalize -> 192
                emptyPost -> 1024
                path == "catalog" -> 8192
                mime == "application/json" -> 360_000
                else -> 262_144
            }
            ByteArrayOutputStream().use { result ->
                val stream = if (code == 503) conn.errorStream else conn.inputStream
                requireNotNull(stream).use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        require(size > 0 && result.size() + size <= cap)
                        result.write(buffer, 0, size)
                    }
                }
                WireResponse(code, result.toByteArray())
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun receipt(value: String): String = value.also { require(expertReceipt.matches(it)) }
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
