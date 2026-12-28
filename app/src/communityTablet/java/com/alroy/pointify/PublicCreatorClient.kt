package com.alroy.pointify

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal enum class PublicCreatorKind(val wire: String) {
    Regular("regular"),
    Expert("expert")
}

internal data class PublicCreatorMarker(
    val id: String,
    val kind: PublicCreatorKind,
    val title: String,
    val imageDigest: String
)

internal data class PublicCreatorPage(
    val alias: String,
    val name: String,
    val kind: PublicCreatorKind,
    val revision: String,
    val markers: List<PublicCreatorMarker>,
    val next: String?,
    val visited: Set<String> = emptySet()
)

internal data class PublicCreatorPortfolio(
    val regular: PublicCreatorPage,
    val expert: PublicCreatorPage
) {
    init {
        require(
            regular.kind == PublicCreatorKind.Regular && expert.kind == PublicCreatorKind.Expert
        )
        require(
            regular.alias == expert.alias && regular.name == expert.name &&
                regular.revision == expert.revision
        )
        require(regular.markers.isNotEmpty() || expert.markers.isNotEmpty())
        require(
            regular.markers.map {
                it.id
            }.toSet().intersect(expert.markers.map { it.id }.toSet()).isEmpty()
        )
    }

    val name: String get() = regular.name
    fun section(kind: PublicCreatorKind): PublicCreatorPage =
        if (kind == PublicCreatorKind.Regular) regular else expert

    fun append(
        kind: PublicCreatorKind,
        cursor: String,
        next: PublicCreatorPage
    ): PublicCreatorPortfolio {
        val current = section(kind)
        require(
            cursor == current.next && next.alias == current.alias && next.kind == kind &&
                next.name == current.name && next.revision == current.revision
        )
        require(
            cursor !in current.visited &&
                (next.next == null || next.next !in (current.visited + cursor))
        )
        val merged = current.markers + next.markers
        require(merged.map { it.id }.distinct().size == merged.size && merged.size <= MAX_MARKERS)
        val page = current.copy(
            markers = merged,
            next = next.next,
            visited =
            current.visited + cursor
        )
        return if (kind == PublicCreatorKind.Regular) copy(regular = page) else copy(expert = page)
    }
}

private const val ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
private const val ENDPOINT = "/api/expert/v2/creator"
private const val PAGE_SIZE = 10
private const val MAX_MARKERS = 24
private const val MAX_JSON_BYTES = 32_768
private const val MAX_SOURCE_CREATOR_BYTES = 1_024
private const val MAX_PNG_BYTES = 262_144
private const val MAX_LABEL_LENGTH = 80
private const val UNSIGNED_BYTE_MASK = 0xff
private const val TIMEOUT_MS = 24_000
private const val CREATOR_RETRY_DELAY_MS = 12_000L
private val opaque = Regex("[0-9a-f]{32}")
private val digestFormat = Regex("[0-9a-f]{64}")
private val pngHeader = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

internal class PublicCreatorClient {
    fun first(alias: String): PublicCreatorPortfolio = PublicCreatorPortfolio(
        page(alias, PublicCreatorKind.Regular, null),
        page(alias, PublicCreatorKind.Expert, null)
    )

    fun page(alias: String, kind: PublicCreatorKind, cursor: String?): PublicCreatorPage {
        require(opaque.matches(alias) && (cursor == null || opaque.matches(cursor)))
        val raw = fetch(path(alias, kind, cursor ?: "latest"), "application/json", MAX_JSON_BYTES)
        val wire = JSONObject(raw.decodeToString(throwOnInvalidSequence = true))
        return decodePublicCreatorPage(wire, alias, kind, cursor)
    }

    fun expertSourceCreator(publicationId: String, digest: String): ExpertSourceCreator {
        require(digestFormat.matches(publicationId) && digestFormat.matches(digest))
        val path = "$ENDPOINT/source/expert/$publicationId/$digest"
        val raw = fetch(path, "application/json", MAX_SOURCE_CREATOR_BYTES, sourceCreator = true)
        val wire = JSONObject(raw.decodeToString(throwOnInvalidSequence = true))
        return decodeExpertSourceCreator(wire, publicationId, digest)
    }

    fun png(alias: String, marker: PublicCreatorMarker): ByteArray {
        require(opaque.matches(alias) && opaque.matches(marker.id))
        val raw = fetch(path(alias, marker.kind, marker.id + ".png"), "image/png", MAX_PNG_BYTES)
        require(verifiedPublicCreatorPng(raw, marker.imageDigest))
        return raw
    }

    private fun path(alias: String, kind: PublicCreatorKind, leaf: String): String =
        "$ENDPOINT/$alias/${kind.wire}/$leaf"

    private fun fetch(
        path: String,
        mime: String,
        cap: Int,
        sourceCreator: Boolean = false
    ): ByteArray {
        val connection = URI.create(ORIGIN + path).toURL().openConnection() as HttpURLConnection
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", mime)
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            val contentType = connection.contentType?.substringBefore(';')?.trim()
            if (sourceCreator && transientCreatorResponse(status, contentType)) {
                throw ExpertCreatorTemporarilyUnavailable()
            }
            require(status == HttpURLConnection.HTTP_OK)
            require(contentType == mime)
            require(connection.contentEncoding == null)
            val expected = creatorContentLength(connection.headerFields, cap)
            return connection.inputStream.use { input ->
                readBoundedCreatorBody(input, expected, cap) {
                    android.os.SystemClock.elapsedRealtime() - started <= TIMEOUT_MS
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}

internal class ExpertCreatorTemporarilyUnavailable : IOException("Creator service is waking")

internal fun transientCreatorResponse(status: Int, contentType: String?): Boolean =
    status == HttpURLConnection.HTTP_BAD_GATEWAY ||
        status == HttpURLConnection.HTTP_UNAVAILABLE ||
        status == HttpURLConnection.HTTP_GATEWAY_TIMEOUT ||
        (status == HttpURLConnection.HTTP_OK && contentType in setOf("text/html", "text/plain"))

internal data class ExpertSourceCreator(
    val publicationId: String,
    val digest: String,
    val alias: String,
    val name: String
) {
    fun matches(id: String, sha256: String): Boolean = publicationId == id && digest == sha256 &&
        PublicCreatorLink.validOpaqueId(alias) && expertCreatorName.matches(name)
}

// Match the finite canonical enrollment handle grammar, not an arbitrary display title.
private val expertCreatorName = Regex(
    "@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|" +
        "velvet)_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|" +
        "quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)

internal fun decodeExpertSourceCreator(
    wire: JSONObject,
    publicationId: String,
    digest: String
): ExpertSourceCreator {
    require(wire.keys().asSequence().toSet() == setOf("publicationId", "sha256", "alias", "name"))
    require(digestFormat.matches(publicationId) && wire.get("publicationId") == publicationId)
    require(digestFormat.matches(digest) && wire.get("sha256") == digest)
    val alias = wire.get("alias") as? String ?: error("Invalid creator alias")
    val name = wire.get("name") as? String ?: error("Invalid creator name")
    require(PublicCreatorLink.validOpaqueId(alias) && expertCreatorName.matches(name))
    return ExpertSourceCreator(publicationId, digest, alias, name)
}

/** The exact currently active verified PNG projection is the only source of selectors. */
internal suspend fun exactActiveExpertCreator(
    mime: String,
    publicationId: String,
    digest: String,
    activeProjection: () -> String?,
    lookup: suspend (String, String) -> ExpertSourceCreator
): ExpertSourceCreator? = exactActiveExpertCreatorWithRetry(
    mime,
    publicationId,
    digest,
    activeProjection,
    { delay(CREATOR_RETRY_DELAY_MS) },
    lookup
)

internal suspend fun exactActiveExpertCreatorWithRetry(
    mime: String,
    publicationId: String,
    digest: String,
    activeProjection: () -> String?,
    waitBeforeRetry: suspend () -> Unit,
    lookup: suspend (String, String) -> ExpertSourceCreator
): ExpertSourceCreator? {
    val validSelector = mime == "image/png" &&
        digestFormat.matches(publicationId) && digestFormat.matches(digest)
    val source = if (validSelector) activeProjection()?.takeIf(digestFormat::matches) else null
    if (source == null) return null
    val creator = try {
        lookup(publicationId, digest)
    } catch (error: IOException) {
        if (error !is ExpertCreatorTemporarilyUnavailable && error !is SocketTimeoutException) {
            throw error
        }
        retryCreatorIfActive(source, activeProjection, waitBeforeRetry) { lookup(publicationId, digest) }
    }
    currentCoroutineContext().ensureActive()
    return creator?.takeIf { activeProjection() == source && it.matches(publicationId, digest) }
}

private suspend fun retryCreatorIfActive(
    source: String,
    activeProjection: () -> String?,
    waitBeforeRetry: suspend () -> Unit,
    lookup: suspend () -> ExpertSourceCreator
): ExpertSourceCreator? {
    currentCoroutineContext().ensureActive()
    if (activeProjection() != source) return null
    waitBeforeRetry()
    currentCoroutineContext().ensureActive()
    return if (activeProjection() == source) lookup() else null
}

internal fun creatorContentLength(headers: Map<String?, List<String>>, cap: Int): Int? {
    val lengths = headers.entries.filter { it.key.equals("Content-Length", ignoreCase = true) }
        .flatMap { it.value }
    val encodings = headers.entries.filter { it.key.equals("Transfer-Encoding", ignoreCase = true) }
        .flatMap { it.value }
    val chunked = encodings.singleOrNull().equals("chunked", ignoreCase = true)
    require(encodings.isEmpty() || (chunked && lengths.isEmpty()))
    if (lengths.isEmpty()) return null
    val declared = lengths.single()
    require(declared.isNotEmpty() && declared.all { it in '0'..'9' })
    return requireNotNull(declared.toIntOrNull()?.takeIf { it in 1..cap })
}

internal fun readBoundedCreatorBody(
    input: InputStream,
    expected: Int?,
    cap: Int,
    withinDeadline: () -> Boolean
): ByteArray {
    require(cap > 0 && (expected == null || expected in 1..cap))
    val limit = expected ?: cap
    val result = ByteArrayOutputStream(minOf(limit, 8_192))
    val buffer = ByteArray(8_192)
    while (true) {
        require(withinDeadline())
        val count = input.read(buffer, 0, minOf(buffer.size, limit - result.size() + 1))
        require(withinDeadline())
        if (count < 0) break
        require(count > 0 && count <= limit - result.size())
        result.write(buffer, 0, count)
    }
    require(result.size() > 0 && (expected == null || result.size() == expected))
    return result.toByteArray()
}

internal fun decodePublicCreatorPage(
    root: JSONObject,
    alias: String,
    kind: PublicCreatorKind,
    cursor: String?
): PublicCreatorPage {
    require(
        root.keys().asSequence().toSet() ==
            setOf("alias", "name", "kind", "cursor", "revision", "items", "next")
    )
    require(opaque.matches(alias) && root.get("alias") == alias && root.get("kind") == kind.wire)
    require(root.nullableOpaque("cursor") == cursor)
    val name = (root.get("name") as String).also {
        require(it.startsWith("@") && publicCreatorLabel(it))
    }
    val revision = requireNotNull(root.nullableOpaque("revision"))
    val items = root.getJSONArray("items")
    val markers = decodeMarkers(items, kind)
    val next = root.nullableOpaque("next")
    require(next == null || (next != cursor && markers.size == PAGE_SIZE))
    require(cursor == null || markers.isNotEmpty())
    return PublicCreatorPage(alias, name, kind, revision, markers, next)
}

private fun decodeMarkers(items: JSONArray, kind: PublicCreatorKind): List<PublicCreatorMarker> {
    require(items.length() <= PAGE_SIZE)
    return List(items.length()) { index ->
        val entry = items.getJSONObject(index)
        require(
            entry.keys().asSequence().toSet() ==
                setOf("id", "kind", "title", "publishedAt", "imageSha256")
        )
        val id = requireNotNull(entry.nullableOpaque("id"))
        require(entry.get("kind") == kind.wire)
        val title = (entry.get("title") as String).also { require(publicCreatorLabel(it)) }
        if (!entry.isNull("publishedAt")) {
            Instant.parse(entry.get("publishedAt") as String)
        }
        val hash = (entry.get("imageSha256") as String).also { require(digestFormat.matches(it)) }
        PublicCreatorMarker(id, kind, title, hash)
    }.also { require(it.map(PublicCreatorMarker::id).distinct().size == it.size) }
}

private fun JSONObject.nullableOpaque(name: String): String? = get(name).let { value ->
    if (value ===
        JSONObject.NULL
    ) {
        null
    } else {
        (value as String).also { require(opaque.matches(it)) }
    }
}

private fun publicCreatorLabel(value: String): Boolean =
    value.length in 1..MAX_LABEL_LENGTH && value == value.trim() &&
        value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

internal fun verifiedPublicCreatorPng(bytes: ByteArray, digest: String): Boolean {
    val sizeValid = bytes.size in pngHeader.size..MAX_PNG_BYTES
    val headerValid = sizeValid && bytes.copyOfRange(0, pngHeader.size).contentEquals(pngHeader)
    if (!headerValid || !digestFormat.matches(digest)) return false
    val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it.toInt() and UNSIGNED_BYTE_MASK)
    }
    return actual == digest
}
