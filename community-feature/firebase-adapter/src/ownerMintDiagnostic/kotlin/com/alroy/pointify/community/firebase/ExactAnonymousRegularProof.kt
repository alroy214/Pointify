package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Same fixed unauthenticated exact-row witness as the existing legacy Regular gallery reader. */
internal suspend fun readExactAnonymousRegular(
    uid: String,
    expected: MintFrameSlot,
    recipe: ApprovedOwnerRecipe,
): Boolean = withContext(Dispatchers.IO) {
    if (!uid.matches(Regex("[A-Za-z0-9_-]{1,128}")) || expected.slot !in 1..10) return@withContext false
    val id = uid + "_" + expected.slot
    val name = "projects/pointify-community-preview/databases/(default)/documents/designs/$id"
    val fields = listOf("ownerUid", "slot", "status", "hasImage", "pointer", "createdAt", "publishedAt")
    val mask = fields.joinToString("&") { "mask.fieldPaths=$it" }
    fun exactTime(value: String, seconds: Long?, nanos: Int?): Boolean {
        val timestamp = Instant.parse(value)
        return timestamp.epochSecond == seconds && timestamp.nano == nanos
    }
    val url = URL("https://firestore.googleapis.com/v1/$name?$mask")
    val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 4_000
        connection.readTimeout = 4_000
        connection.useCaches = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("Cache-Control", "no-store")
        if (connection.responseCode != 200 || connection.contentLength > 16_384 ||
            connection.contentEncoding != null
        ) return@withContext false
        val buffer = ByteArray(16_385)
        val size = connection.inputStream.use { stream ->
            val stop = android.os.SystemClock.elapsedRealtime() + 4_000
            var total = 0
            while (total < buffer.size) {
                if (android.os.SystemClock.elapsedRealtime() >= stop) return@withContext false
                val count = stream.read(buffer, total, buffer.size - total)
                if (count < 0) break
                total += count
            }
            total
        }
        if (size !in 1..16_384) return@withContext false
        val row = JSONObject(buffer.decodeToString(0, size, throwOnInvalidSequence = true))
        val data = row.getJSONObject("fields")
        fun obj(field: String) = data.getJSONObject(field)
        if (row.getString("name") != name || data.keys().asSequence().toSet() != fields.toSet() ||
            obj("ownerUid").getString("stringValue") != uid ||
            obj("slot").getString("stringValue") != expected.slot.toString() ||
            obj("status").getString("stringValue") != "published" ||
            obj("hasImage").getBoolean("booleanValue") ||
            !exactTime(obj("createdAt").getString("timestampValue"), expected.createdSeconds, expected.createdNanos) ||
            !exactTime(obj("publishedAt").getString("timestampValue"), expected.publishedSeconds, expected.publishedNanos)
        ) return@withContext false
        val p = obj("pointer").getJSONObject("mapValue").getJSONObject("fields")
        if (p.keys().asSequence().toSet() != setOf("shape", "fill", "outline", "size", "stroke", "opacity", "x", "y")) {
            return@withContext false
        }
        fun number(key: String): Double {
            val value = p.getJSONObject(key)
            return if (value.has("integerValue")) {
                value.getString("integerValue").toLong().toDouble()
            } else {
                value.getDouble("doubleValue")
            }
        }
        val pointer = CommunityPointer(
            p.getJSONObject("shape").getString("stringValue"),
            p.getJSONObject("fill").getString("integerValue").toInt(),
            p.getJSONObject("outline").getString("integerValue").toInt(),
            number("size"), number("stroke"), number("opacity"), number("x"), number("y")
        )
        recipe.matches(pointer) && pointer == expected.pointer
    } catch (_: Exception) {
        false
    } finally {
        connection.disconnect()
    }
}
