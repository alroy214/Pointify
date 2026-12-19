package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/** Review-only exact guest fetch; no authentication, list, canonical path or fallback. */
internal suspend fun readExpertGuestProjection(opaqueId: String): ExpertGuestProjectionResult =
    withContext(Dispatchers.IO) {
        require(guestAssetId.matches(opaqueId))
        val path = "$assetProjectRoot/$guestAssetCollection/$opaqueId"
        val endpoint = URI("https://firestore.googleapis.com/v1/$path").toURL()
        val connection = endpoint.openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            check(connection.responseCode == 200)
            check(connection.contentType?.substringBefore(';') == "application/json")
            decodeExpertGuestProjection(opaqueId, connection.inputStream.use { input ->
                val body = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(body.size() + count <= guestReplyLimit)
                    body.write(buffer, 0, count)
                }
                body.toByteArray()
            })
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
