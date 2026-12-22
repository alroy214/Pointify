package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogCollection
import com.alroy.pointify.community.CatalogOrder
import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityFailure
import com.alroy.pointify.community.CommunityOperationException
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Public listing only. No account credential, prompt, or file travels through this endpoint. */
class HttpsExpertPublicCatalogSource(endpoint: String) : ExpertPublicCatalogSource {
    private val uri = URI(endpoint).also {
        require(it.scheme == "https" && !it.host.isNullOrBlank() && it.port in setOf(-1, 443))
        require(it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null)
        require(it.rawPath == API_PATH && endpoint.length <= 512)
    }

    override suspend fun load(query: CatalogQuery, cursor: String?): ExpertPublicCatalogPage =
        withContext(Dispatchers.IO) {
            require(query.collection == CatalogCollection.EXPERT && query.order == CatalogOrder.NEWEST)
            val body = JSONObject().put("order", "newest").put("limit", LIMIT).apply {
                query.category?.let { put("category", it.name.lowercase(Locale.ROOT)) }
                cursor?.let { put("cursor", checkedCursor(it)) }
            }.toString().toByteArray(Charsets.UTF_8)
            try {
                val conn = uri.toURL().openConnection() as HttpsURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 8_000
                    conn.readTimeout = 8_000
                    conn.useCaches = false
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("Accept", "application/json")
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                    when (conn.responseCode) {
                        200 -> {
                            require(conn.contentType?.substringBefore(';') == "application/json")
                            val bytes = conn.inputStream.use { input ->
                                val output = ByteArrayOutputStream()
                                val buffer = ByteArray(4096)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    require(read > 0 && output.size() + read <= MAX_RESPONSE)
                                    output.write(buffer, 0, read)
                                }
                                output.toByteArray()
                            }
                            parsePage(JSONObject(bytes.toString(Charsets.UTF_8)), query, cursor)
                        }
                        401, 403, 404 -> throw CommunityOperationException(
                            CommunityFailure.ACCESS, IllegalStateException("Expert feed unavailable"),
                        )
                        429 -> throw CommunityOperationException(
                            CommunityFailure.CAPACITY, IllegalStateException("Expert feed at capacity"),
                        )
                        else -> throw IOException("Unexpected Expert feed status")
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: IOException) {
                throw CommunityOperationException(CommunityFailure.CONNECTION, e)
            }
        }

    companion object {
        private const val API_PATH = "/v1/community/expert/catalog"
        private const val LIMIT = 20
        private const val MAX_RESPONSE = 48 * 1024
        private val cursorPattern = Regex("[A-Za-z0-9._~=-]{1,512}")

        private fun checkedCursor(value: String) = value.also { require(cursorPattern.matches(it)) }

        internal fun parsePage(
            data: JSONObject,
            query: CatalogQuery,
            previous: String?,
        ): ExpertPublicCatalogPage {
            require(data.keys().asSequence().toSet() == setOf("items", "nextCursor"))
            val rows = data.getJSONArray("items")
            require(rows.length() <= LIMIT)
            val items = List(rows.length()) { parseItem(rows.getJSONObject(it), query.category, query.creatorId) }
            require(query.creatorId == null || items.all { it.creatorId == query.creatorId })
            require(items.map { it.id }.distinct().size == items.size)
            val next = if (data.isNull("nextCursor")) null else checkedCursor(data.getString("nextCursor"))
            require(next == null || next != previous)
            return ExpertPublicCatalogPage(items, next)
        }

        private fun parseItem(
            data: JSONObject,
            expectedCategory: CommunityCategory?,
            expectedOwner: String?,
        ): GalleryDesign {
            require(data.keys().asSequence().toSet() == setOf(
                "id", "ownerUid", "slot", "title", "description", "category", "version",
                "pointer", "hasImage", "status", "rating", "mime",
            ))
            require(data.getString("status") == "published" && data.get("hasImage") == false)
            require(data.get("version") == 1)
            val creator = pathSegment(data.getString("ownerUid"))
            val slotRaw = data.get("slot")
            require(slotRaw is Int || slotRaw is String)
            val slot = requireNotNull(slotRaw.toString().toIntOrNull())
            require(slot in 1..10 && slotRaw.toString() == slot.toString())
            val id = data.getString("id")
            require(id == "${creator}_$slot")
            val category = CommunityCategory.valueOf(data.getString("category").uppercase(Locale.ROOT))
            require(expectedCategory == null || expectedCategory == category)
            val rating = (data.get("rating") as? Int)?.takeIf { it >= 0 } ?: error("Invalid Expert rating")
            val pointer = data.getJSONObject("pointer")
            require(pointer.keys().asSequence().toSet() == setOf("shape", "fill", "outline", "size", "stroke", "opacity", "x", "y"))
            fun color(name: String): Int =
                (pointer.get(name) as? Int)?.takeIf { it in -16777216..-1 } ?: error("Invalid Expert color")
            fun number(name: String): Double = (pointer.get(name) as Number).toDouble()
            val typed = CommunityPointer(
                pointer.getString("shape"), color("fill"), color("outline"),
                number("size"), number("stroke"), number("opacity"), number("x"), number("y"),
            )
            val mime = data.getString("mime")
            val title = if (expectedOwner != null) data.getString("title")
                else if (mime == "image/gif") "Expert GIF" else "Expert PNG"
            val description = if (expectedOwner != null) data.getString("description") else ""
            return GalleryDesign(id, creator, "", title, description, category, rating, typed, expertMime = mime)
        }
    }
}
