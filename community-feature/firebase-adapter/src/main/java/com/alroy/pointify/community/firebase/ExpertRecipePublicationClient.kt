package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private val expertReceipt = Regex("[0-9a-f]{64}")

data class ExpertRecipeJob(
    val id: String,
    val status: String,
    val publicId: String?,
    val canChangeVisibility: Boolean = false
)

private val awaitingExpertReceipt = setOf("submitted", "queued", "rendering", "waiting_for_retry")

internal class ExpertExactDispatchRejected(val httpCode: Int) :
    IllegalStateException("Exact Expert dispatch rejected")

internal suspend fun refreshPinnedExpertReceipt(
    pinnedId: String,
    current: ExpertRecipeJob,
    dispatch: suspend (String) -> Unit,
    read: suspend () -> ExpertRecipeJob
): ExpertRecipeJob {
    require(current.id == pinnedId)
    if (current.status !in setOf("submitted", "queued", "waiting_for_retry")) return current
    try {
        dispatch(pinnedId)
    } catch (_: IOException) {
        // The request may already have been admitted. Do not send another POST.
    }
    return read().also { require(it.id == pinnedId) }
}

enum class RegularReplacementResponse { Updated, GalleryPending, Conflict, Retry, Unavailable }

@ConsistentCopyVisibility
data class ExpertGuestRecipe internal constructor(
    val id: String,
    val mime: String,
    val digest: String,
    val hotspotX: Double,
    val hotspotY: Double,
    val publicTitle: String? = null,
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
internal fun exactRegularRecoveryBody(slot: Int, incarnation: String): JSONObject {
    require(slot in 1..10 && incarnation.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})")))
    return JSONObject().put("incarnation", incarnation).put("deliveryReceipt", 1)
}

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
    private suspend fun dispatchExact(slot: Int, ownerRequired: String, expectedId: String) {
        require(slot in 1..10)
        val (owner, token) = session()
        require(ownerRequired == owner)
        val job = receipt(expectedId)
        val result = exchange(
            "slots/$slot/dispatch-exact-v1",
            token,
            null,
            "application/json",
            emptyPost = true,
            expectedDispatchId = job
        )
        require(session().first == owner)
        if (result.code !in setOf(200, 202, 503)) throw ExpertExactDispatchRejected(result.code)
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
        require(receipt(data.getString("jobId")) == job)
    }

    suspend fun refreshReceipt(
        slot: Int,
        owner: String,
        pinnedId: String,
        current: ExpertRecipeJob
    ): ExpertRecipeJob = refreshPinnedExpertReceipt(pinnedId, current, {
        dispatchExact(slot, owner, it)
    }, { state(slot, owner) })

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
                    "hidden",
                    "withdrawn",
                    "waiting_for_retry",
                    "expired"
                )
        )
        val published = if (status in
            setOf("published", "hidden")
        ) {
            receipt(data.getString("id"))
        } else {
            null
        }
        return ExpertRecipeJob(
            job,
            status,
            published,
            published != null && data.opt("individualVisibilityEnabled") == true
        )
    }

    suspend fun changePublicationVisibility(
        job: ExpertRecipeJob,
        expectedOwner: String
    ): ExpertRecipeJob {
        require(job.canChangeVisibility)
        require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
        val id = receipt(job.id)
        val publicId = receipt(requireNotNull(job.publicId))
        val (action, expected) = when (job.status) {
            "published" -> "hide" to "hidden"
            "hidden" -> "republish" to "published"
            else -> error("Expert publication is not eligible for a visibility change")
        }
        val (owner, token) = session()
        require(owner == expectedOwner)
        val response =
            exchange("jobs/$id/$action", token, null, "application/json", emptyPost = true)
        require(response.code == 200 && session().first == owner)
        val body = JSONObject(response.bytes.decodeToString())
        require(body.length() == 2 && body.getString("status") == expected)
        require(receipt(body.getString("id")) == publicId)
        return ExpertRecipeJob(id, expected, publicId, canChangeVisibility = true)
    }

    /** Follow one immutable job without dispatching again after the explicit check. */
    suspend fun awaitReview(slot: Int, owner: String, initial: ExpertRecipeJob): ExpertRecipeJob {
        var latest = initial
        withTimeoutOrNull(270_000) {
            while (latest.status in awaitingExpertReceipt) {
                delay(if (latest.status == "rendering") 5_000 else 8_000)
                latest = state(slot, owner).also { require(it.id == initial.id) }
            }
        }
        return latest
    }

    suspend fun review(jobId: String, ownerRequired: String? = null): ExpertRecipeReview {
        val job = receipt(jobId)
        val (owner, data) = authenticated("jobs/$job/review", ownerRequired = ownerRequired)
        require(data.getString("status") == "ready_for_review")
        val mime = data.getString("mime")
        require(mime == "image/png")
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

    suspend fun confirm(item: ExpertRecipeReview, publicArtworkTitle: String? = null): String {
        require(item.mime == "image/png")
        val body = JSONObject().put("confirmed", true).put("reviewedSha256", item.digest)
        if (publicArtworkTitle != null) body.put("publicArtworkTitle", publicArtworkTitle)
        val (owner, data) = authenticated(
            "jobs/${receipt(item.jobId)}/publish",
            body,
            ownerRequired = item.owner
        )
        require(owner == item.owner && data.getString("status") == "published")
        return receipt(data.getString("id"))
    }

    suspend fun recent(): List<ExpertGuestRecipe> =
        decodeExpertRecipeRows(JSONObject(read("catalog", null, null, "application/json").decodeToString()), 20)

    /** Explicit Preview owner read only. No UID or publication command is sent. */
    internal suspend fun myCatalog(owner: String, cursor: String?, includeCredit: Boolean = false): OwnerRecipeCatalogPage {
        require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
        val body = JSONObject().put("limit", OWNER_RECIPE_PAGE_SIZE).apply {
            cursor?.let { put("cursor", receipt(it)) }
            if (includeCredit) put("includeCredit", true)
        }
        val (_, response) = authenticated("my-catalog", body, ownerRequired = owner)
        return decodeOwnerRecipeCatalogPage(response, cursor)
    }

    internal suspend fun publicAvatar(handle: String): ByteArray {
        require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
        require(com.alroy.pointify.community.validHandle(handle))
        return read("profile-avatar/$handle", null, null, "image/png")
    }

    internal suspend fun reviewDurableAvatar(owner: String, slot: String): ByteArray {
        require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
        require(slot.matches(Regex("10|[1-9]")))
        val (uid, token) = session()
        require(uid == owner)
        return read("profile-avatar/durable/$slot/review", token, null, "image/png").also {
            require(session().first == owner)
        }
    }

    internal suspend fun selectPublicAvatar(
        owner: String,
        review: com.alroy.pointify.community.PublicExpertAvatarReview?,
    ) {
        require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
        val body = JSONObject().put("confirmed", true)
            .put("source", review?.source ?: JSONObject.NULL)
            .put("locator", review?.locator ?: JSONObject.NULL)
            .put("sha256", review?.image?.digest ?: JSONObject.NULL)
        val (_, response) = authenticated("profile-avatar", body, ownerRequired = owner)
        require(response.keys().asSequence().toSet() == setOf("selected"))
        require(response.get("selected") == (review != null))
    }

    fun publicMediaLink(record: ExpertGuestRecipe): String =
        base.resolve("/api/expert/v2/public/${receipt(record.id)}").toString()

    suspend fun guest(record: ExpertGuestRecipe): ByteArray =
        guestCatalogMedia(record.id, record.mime, record.digest)

    internal suspend fun guestCatalogMedia(id: String, mime: String, digest: String): ByteArray {
        require(mime in setOf("image/png", "image/gif"))
        val expected = receipt(digest)
        return read("public/${receipt(id)}", null, null, mime).also {
            require(it.isNotEmpty() && hash(it) == expected)
        }
    }

    /** Read-only media lookup for a public ID taken from an authenticated receipt. */
    suspend fun publishedPng(id: String): ByteArray =
        read("public/${receipt(id)}", null, null, "image/png")

    /** Fresh exact public proof for an already-owned, locally reviewed PNG receipt. */
    suspend fun verifyPublishedPng(id: String, digest: String): Boolean {
        val expected = receipt(digest)
        val bytes = read("public/${receipt(id)}", null, null, "image/png")
        return bytes.isNotEmpty() && hash(bytes) == expected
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
        ownerRequired: String
    ): RegularFinalizationResult = submitRegularMutation(
        publication.finalizationPath(),
        publication.finalizationBody(),
        ownerRequired,
        "ready"
    )

    internal suspend fun finalizeRegularReceipt(ownerRequired: String, slot: Int, nonce: String): Boolean {
        val publication = CommittedRegularPublication(slot, nonce)
        val (owner, token) = session()
        require(owner == ownerRequired && token.matches(Regex("[A-Za-z0-9._-]{16,4096}")))
        val response = exchange(
            publication.finalizationPath(), token, publication.finalizationBody().put("deliveryReceipt", 1),
            "application/json", regularMutation = true,
        )
        require(session().first == owner)
        return response.code == 200 && regularFinalizeWakeAccepted(JSONObject(response.bytes.decodeToString()))
    }

    /** Only the exact already-published owner incarnation; no candidate nonce or new write. */
    internal suspend fun recoverRegularReceipt(ownerRequired: String, slot: Int, incarnation: String): Boolean {
        val body = exactRegularRecoveryBody(slot, incarnation)
        val (owner, token) = session()
        require(owner == ownerRequired && token.matches(Regex("[A-Za-z0-9._-]{16,4096}")))
        val response = exchange("regular/slots/$slot/finalize", token, body, "application/json", regularMutation = true)
        require(session().first == owner)
        return response.code == 200 && regularFinalizeWakeAccepted(JSONObject(response.bytes.decodeToString()))
    }

    internal suspend fun reconcileRegularVisibility(
        visibility: CommittedRegularVisibility,
        ownerRequired: String
    ): RegularFinalizationResult = submitRegularMutation(
        visibility.path,
        JSONObject().put("incarnation", visibility.incarnation),
        ownerRequired,
        "reconciled"
    )

    suspend fun regularReplacementRevision(slot: Int, incarnation: String, owner: String): String? {
        val (code, data) = replacementExchange(
            "regular/slots/$slot/replacement-status", JSONObject().put("incarnation", incarnation), owner
        )
        if (code != 200) return null
        require(data.keys().asSequence().toSet() == setOf("status", "revision") && data.get("status") == "updatable")
        return (data.get("revision") as String).also { java.time.Instant.parse(it) }
    }

    suspend fun replaceRegularPointer(
        slot: Int,
        incarnation: String,
        revision: String,
        requestId: String,
        pointer: com.alroy.pointify.community.CommunityPointer,
        owner: String,
    ): RegularReplacementResponse {
        val vector = JSONObject()
            .put("shape", pointer.shape).put("fill", pointer.fill).put("outline", pointer.outline)
            .put("size", pointer.size).put("stroke", pointer.stroke).put("opacity", pointer.opacity)
            .put("x", pointer.x).put("y", pointer.y)
        val body = JSONObject().put("incarnation", incarnation).put("expectedRevision", revision)
            .put("requestId", receipt(requestId)).put("pointer", vector)
        val (code, data) = replacementExchange("regular/slots/$slot/replace", body, owner)
        return when {
            code == 200 && data.length() == 1 && data.opt("status") == "unchanged" ->
                RegularReplacementResponse.Updated
            code == 200 && data.length() == 2 && data.opt("status") == "updated" &&
                data.opt("delivery") == "accepted" -> RegularReplacementResponse.Updated
            code == 200 && data.length() == 2 && data.opt("status") == "updated" &&
                data.opt("delivery") == "pending" -> RegularReplacementResponse.GalleryPending
            code == 409 && data.length() == 1 && data.opt("status") == "revision_conflict" ->
                RegularReplacementResponse.Conflict
            code == 503 && data.length() == 1 && data.opt("status") == "retry_same_request" ->
                RegularReplacementResponse.Retry
            else -> RegularReplacementResponse.Unavailable
        }
    }

    private suspend fun replacementExchange(path: String, body: JSONObject, expectedOwner: String): Pair<Int, JSONObject> {
        val (owner, token) = session()
        require(owner == expectedOwner && token.matches(Regex("[A-Za-z0-9._-]{16,4096}")))
        val reply = exchange(path, token, body, "application/json", regularMutation = true)
        require(session().first == expectedOwner)
        return reply.code to JSONObject(reply.bytes.decodeToString())
    }

    private suspend fun submitRegularMutation(
        path: String,
        body: JSONObject,
        ownerRequired: String,
        successStatus: String
    ): RegularFinalizationResult {
        val (owner, token) = session()
        require(owner == ownerRequired)
        require(token.matches(Regex("[A-Za-z0-9._-]{16,4096}")))
        val reply = exchange(path, token, body, "application/json", regularMutation = true)
        require(session().first == owner)
        if (reply.code !in setOf(200, 503)) return RegularFinalizationResult.STOP
        val data = JSONObject(reply.bytes.decodeToString())
        require(data.length() == 1 && data.has("status"))
        val status = data.getString("status")
        return when {
            reply.code == 200 && status == successStatus -> RegularFinalizationResult.READY
            reply.code == 503 && status == "unavailable" -> RegularFinalizationResult.RETRY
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
        expectedDispatchId: String? = null,
        regularMutation: Boolean = false
    ): WireResponse = withContext(Dispatchers.IO) {
        require(token == null || (token.length in 16..8192 && token.none(Char::isWhitespace)))
        if (regularMutation) {
            require(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
            check(path.matches(Regex("regular/slots/(10|[1-9])/(finalize|reconcile|replacement-status|replace)")))
            check(token != null && body != null && !emptyPost)
        }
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
            if (expectedDispatchId != null) {
                check(base.toString() == "https://pointify-expert-preview-backup.onrender.com")
                check(
                    path.matches(Regex("slots/(10|[1-9])/dispatch-exact-v1")) && emptyPost &&
                        token != null
                )
                conn.setRequestProperty("X-Pointify-Expected-Job", expectedDispatchId)
            }
            if (body != null || emptyPost) {
                val data = body?.toString()?.encodeToByteArray() ?: ByteArray(0)
                conn.doOutput = true
                if (body != null) conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(data.size)
                conn.outputStream.use { it.write(data) }
            }
            val code = conn.responseCode
            if (expectedDispatchId != null && code !in setOf(200, 202, 503)) {
                return@withContext WireResponse(code, ByteArray(0))
            }
            if (regularMutation) {
                if (code !in setOf(200, 503)) return@withContext WireResponse(code, ByteArray(0))
            } else {
                require(if (emptyPost) code in setOf(200, 202, 503) else code == 200)
            }
            require(conn.contentType?.substringBefore(';') == mime)
            val cap = when {
                regularMutation -> 192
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

internal const val OWNER_RECIPE_PAGE_SIZE = 10

internal data class OwnerRecipeCatalogPage(val items: List<ExpertGuestRecipe>, val next: String?)

internal fun decodeOwnerRecipeCatalogPage(data: JSONObject, previous: String?): OwnerRecipeCatalogPage {
    require(data.keys().asSequence().toSet() == setOf("items", "nextCursor"))
    val next = if (data.isNull("nextCursor")) null else
        (data.get("nextCursor") as? String)?.also { require(expertReceipt.matches(it)) }
            ?: error("Malformed Expert owner cursor")
    require(next == null || previous == null || next > previous)
    return OwnerRecipeCatalogPage(decodeExpertRecipeRows(data, OWNER_RECIPE_PAGE_SIZE), next)
}

private fun decodeExpertRecipeRows(data: JSONObject, limit: Int): List<ExpertGuestRecipe> {
    val rows = data.getJSONArray("items")
    require(rows.length() <= limit)
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val keys = setOf("id", "mime", "sha256", "hotspotX", "hotspotY")
        val actual = row.keys().asSequence().toSet()
        require(actual == keys || actual == keys + "publicArtworkTitle")
        val title = if ("publicArtworkTitle" in actual) (row.get("publicArtworkTitle") as? String).also {
            require(it != null && it.isNotBlank() && it.codePointCount(0, it.length) in 1..60 &&
                it == it.trim() && it.none { char -> char.isISOControl() ||
                    Character.getType(char) == Character.FORMAT.toInt() })
        } else null
        val mime = row.get("mime")
        require(mime == "image/png" || mime == "image/gif")
        val x = (row.get("hotspotX") as Number).toDouble()
        val y = (row.get("hotspotY") as Number).toDouble()
        require(x >= 0 && x < 1 && y >= 0 && y < 1)
        val id = row.get("id")
        val digest = row.get("sha256")
        require(id is String && expertReceipt.matches(id))
        require(digest is String && expertReceipt.matches(digest))
        ExpertGuestRecipe(id, mime as String, digest, x, y, title)
    }.also { list -> require(list.distinctBy { it.id }.size == list.size) }
}
