package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val assetProjectRoot =
    "projects/pointify-community-preview/databases/(default)/documents"
private const val guestAssetCollection = "communityGalleryExpertAssets"
private const val guestAssetLimit = 262_144
private const val guestReplyLimit = 360_000
private val guestAssetId = Regex("[a-f0-9]{64}")
private val guestPngHeader = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

internal data class ExpertGuestProjectionResult(
    val recipe: ExpertGuestRecipe,
    val bytes: ByteArray
)

/** Exact guest reads only. The bounded index contains opaque ids, never ownership or asset bytes. */
suspend fun readExpertGuestCandidates(): List<String> = withContext(Dispatchers.IO) {
    val path = "communityGalleryCandidates/latest"
    val fields = guestFields(path, requireNotNull(readGuestDocument(path, 8_192)))
    require(fields.keys().asSequence().toSet() == setOf("schema", "ids"))
    require(fields.typed("schema", "integerValue") == "1")
    val array = fields.typed("ids", "arrayValue") as JSONObject
    val values = array.optJSONArray("values") ?: JSONArray()
    require(array.length() == 0 || (array.length() == 1 && array.optJSONArray("values") != null))
    require(values.length() <= 24)
    val ids = List(values.length()) { index ->
        val element = values.getJSONObject(index)
        require(element.length() == 1)
        (element.get("stringValue") as String).also { require(guestAssetId.matches(it)) }
    }
    require(ids.toSet().size == ids.size)
    ids
}

data class ExpertGuestImagePage(val ids: List<String>, val next: String?)

private val guestImagePageKey = Regex("[a-f0-9]{32,64}")
private const val guestImagePageSize = 25

suspend fun readExpertGuestImagePage(cursor: String?): ExpertGuestImagePage =
    withContext(Dispatchers.IO) {
        require(cursor == null || guestImagePageKey.matches(cursor))
        val path = "communityGalleryImagePages/${cursor ?: "latest"}"
        decodeExpertGuestImagePage(cursor, requireNotNull(readGuestDocument(path, 8_192)))
    }

internal fun decodeExpertGuestImagePage(cursor: String?, response: ByteArray): ExpertGuestImagePage {
    require(cursor == null || guestImagePageKey.matches(cursor))
    val fields = guestFields("communityGalleryImagePages/${cursor ?: "latest"}", response)
    require(fields.keys().asSequence().toSet() == setOf("schema", "ids", "next"))
    require(fields.typed("schema", "integerValue") == "1")
    val values = requireNotNull(fields.typed("ids", "arrayValue") as? JSONObject)
    val array = values.optJSONArray("values") ?: JSONArray()
    require(values.length() == 0 || (values.length() == 1 && values.optJSONArray("values") != null))
    require(array.length() <= guestImagePageSize)
    val ids = List(array.length()) { index ->
        val id = array.getJSONObject(index)
        require(id.length() == 1)
        requireNotNull(id.get("stringValue") as? String).also { require(guestAssetId.matches(it)) }
    }
    require(ids.toSet().size == ids.size)
    val nextField = fields.getJSONObject("next")
    val next = if (nextField.has("nullValue")) {
        require(fields.typed("next", "nullValue") == JSONObject.NULL)
        null
    } else {
        requireNotNull(fields.typed("next", "stringValue") as? String).also {
            require(guestImagePageKey.matches(it) && it != cursor && ids.size == guestImagePageSize)
        }
    }
    return ExpertGuestImagePage(ids, next)
}

suspend fun readExpertGuestCandidateKind(opaqueId: String): String? = withContext(Dispatchers.IO) {
    require(guestAssetId.matches(opaqueId))
    val path = "communityGalleryEntries/$opaqueId"
    readGuestDocument(path, 2_048, optional = true)?.let { body ->
        val fields = guestFields(path, body)
        require(fields.keys().asSequence().toSet() == setOf("kind", "publishedAt"))
        require(fields.typed("publishedAt", "timestampValue") is String)
        val kind = fields.typed("kind", "stringValue") as String
        require(kind == "vector" || kind == "expert")
        kind
    }
}

/** An individually hidden/erased asset consumes its slot but cannot break an otherwise valid page. */
suspend fun resolveExpertGuestPageAssets(
    opaqueIds: List<String>,
    read: suspend (String) -> ExpertGuestRecipe? = ::readExpertGuestRecipe,
): List<Pair<ExpertGuestRecipe, String>> = coroutineScope {
    require(opaqueIds.size <= guestImagePageSize && opaqueIds.all(guestAssetId::matches))
    require(opaqueIds.toSet().size == opaqueIds.size)
    val verified = opaqueIds.chunked(4).flatMap { group ->
        group.map { opaqueId ->
            async { read(opaqueId)?.let { it to opaqueId } }
        }.awaitAll().filterNotNull()
    }
    require(verified.distinctBy { it.first.id }.size == verified.size)
    verified
}

suspend fun readExpertGuestRecipe(opaqueId: String): ExpertGuestRecipe? =
    readOptionalExpertGuestProjection(opaqueId)?.recipe

suspend fun readExpertGuestPng(opaqueId: String, recipe: ExpertGuestRecipe): ByteArray {
    val projection = requireNotNull(readOptionalExpertGuestProjection(opaqueId))
    require(projection.recipe == recipe)
    return projection.bytes
}

internal suspend fun readExpertGuestProjection(opaqueId: String): ExpertGuestProjectionResult =
    requireNotNull(readOptionalExpertGuestProjection(opaqueId))

private suspend fun readOptionalExpertGuestProjection(opaqueId: String): ExpertGuestProjectionResult? =
    withContext(Dispatchers.IO) {
        require(guestAssetId.matches(opaqueId))
        val path = "$guestAssetCollection/$opaqueId"
        readGuestDocument(path, guestReplyLimit, optional = true)?.let {
            decodeExpertGuestProjection(opaqueId, it)
        }
    }

private fun guestFields(path: String, body: ByteArray): JSONObject =
    JSONObject(body.decodeToString()).let { doc ->
        require(doc.getString("name") == "$assetProjectRoot/$path")
        doc.getJSONObject("fields")
    }

private fun readGuestDocument(path: String, limit: Int, optional: Boolean = false): ByteArray? {
    val endpoint = URI("https://firestore.googleapis.com/v1/$assetProjectRoot/$path").toURL()
    val connection = endpoint.openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 6_000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Cache-Control", "no-cache")
        val status = connection.responseCode
        if (optional && (status == 403 || status == 404)) {
            null
        } else {
            check(status == 200)
            check(connection.contentType?.substringBefore(';') == "application/json")
            connection.inputStream.use { input ->
                val body = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(body.size() + count <= limit)
                    body.write(buffer, 0, count)
                }
                body.toByteArray()
            }
        }
    } finally {
        connection.disconnect()
    }
}

internal fun decodeExpertGuestProjection(
    opaqueId: String,
    response: ByteArray
): ExpertGuestProjectionResult {
    require(guestAssetId.matches(opaqueId) && response.size in 1..guestReplyLimit)
    val doc = JSONObject(response.decodeToString())
    require(doc.getString("name") == "$assetProjectRoot/$guestAssetCollection/$opaqueId")
    val fields = doc.getJSONObject("fields")
    val expected = setOf(
        "schema", "publicationId", "mime", "sha256", "hotspotX", "hotspotY", "payload"
    )
    require(fields.keys().asSequence().toSet() == expected)
    require(fields.typed("schema", "integerValue") == "1")
    val id = fields.typed("publicationId", "stringValue") as? String
    val mime = fields.typed("mime", "stringValue") as? String
    val digest = fields.typed("sha256", "stringValue") as? String
    require(id != null && guestAssetId.matches(id) && mime == "image/png")
    require(digest != null && guestAssetId.matches(digest))
    val x = fields.projectionHotspot("hotspotX")
    val y = fields.projectionHotspot("hotspotY")
    val encoded = fields.typed("payload", "bytesValue") as? String
    require(encoded != null && encoded.length in 1..((guestAssetLimit + 2) / 3 * 4))
    val bytes = Base64.getDecoder().decode(encoded)
    require(bytes.size in guestPngHeader.size..guestAssetLimit)
    require(bytes.copyOfRange(0, guestPngHeader.size).contentEquals(guestPngHeader))
    val received = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    require(received == digest)
    return ExpertGuestProjectionResult(ExpertGuestRecipe(id, "image/png", digest, x, y), bytes)
}

/** Optional Preview-only credit proof. Missing/denied data never changes image availability. */
data class ExpertGuestCredit(val title: String, val creator: String)

private const val guestCreditCollection = "communityGalleryExpertCredits"
private val guestHandle = Regex(
    "@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)" +
        "_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)

suspend fun readExpertGuestCredit(opaqueId: String, recipe: ExpertGuestRecipe): ExpertGuestCredit? =
    withContext(Dispatchers.IO) {
        require(guestAssetId.matches(opaqueId) && recipe.mime == "image/png")
        readGuestDocument("$guestCreditCollection/$opaqueId", 4096, optional = true)?.let {
            decodeExpertGuestCredit(opaqueId, recipe, it)
        }
    }

internal fun decodeExpertGuestCredit(
    opaqueId: String,
    recipe: ExpertGuestRecipe,
    body: ByteArray,
): ExpertGuestCredit {
    require(guestAssetId.matches(opaqueId) && body.size in 1..4096 && recipe.mime == "image/png")
    val fields = guestFields("$guestCreditCollection/$opaqueId", body)
    require(fields.keys().asSequence().toSet() == setOf("schema", "publicationId", "sha256", "title", "creator"))
    require(fields.typed("schema", "integerValue") == "1")
    require(fields.typed("publicationId", "stringValue") == recipe.id && guestAssetId.matches(recipe.id))
    require(fields.typed("sha256", "stringValue") == recipe.digest && guestAssetId.matches(recipe.digest))
    val title = fields.typed("title", "stringValue") as String
    val creator = fields.typed("creator", "stringValue") as String
    require(title.isNotBlank() && title == title.trim() && title.length <= 60)
    require(title.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
    require(guestHandle.matches(creator))
    return ExpertGuestCredit(title, creator)
}

private fun JSONObject.typed(field: String, type: String): Any =
    getJSONObject(field).let { value ->
        require(value.length() == 1)
        value.get(type)
    }

private fun JSONObject.projectionHotspot(field: String): Double {
    val value = getJSONObject(field)
    require(value.length() == 1)
    val number = when {
        value.has("integerValue") -> (value.get("integerValue") as? String)
            ?.toLongOrNull()?.toDouble()
        value.has("doubleValue") -> (value.get("doubleValue") as? Number)?.toDouble()
        else -> null
    }
    require(number != null && number in 0.0..0.99)
    return number
}
