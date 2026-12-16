package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Guest round trip to the exact Preview surfaces, with no Firebase or browser credentials. */
internal class FirebaseSparkGuestExpertObserver(
    origins: Set<URI>,
) {
    private val approved = origins.toSet().also { roots ->
        require(roots.isNotEmpty())
        require(roots.all {
            it.scheme == "https" && it.host != null && it.rawUserInfo == null && it.port == -1 &&
                it.rawPath.orEmpty() in setOf("", "/") && it.rawQuery == null && it.rawFragment == null
        })
    }

    /** Must receive a complete inventory from the reviewed same-generation closure, not recent feed IDs. */
    suspend fun exactReviewedMediaAbsent(publicationIds: Set<String>): Boolean = withContext(Dispatchers.IO) {
        if (publicationIds.size > 40 || !publicationIds.all(FirebaseSparkOwnerErasureSession.HEX::matches)) {
            return@withContext false
        }
        approved.all { root ->
            // A routed and healthy 200 catalog distinguishes product 404s from generic preview protection.
            val catalog = get(root, "catalog", 32_768) ?: return@all false
            if (catalog.status != 200 || !catalog.noStore || !catalog.json) return@all false
            val seen = runCatching {
                val items = JSONObject(catalog.body).getJSONArray("items")
                require(items.length() <= 20)
                (0 until items.length()).map { items.getJSONObject(it).getString("id") }.toSet()
            }.getOrNull() ?: return@all false
            if (seen.any { it in publicationIds }) return@all false
            publicationIds.all directProbe@ { id ->
                val direct = get(root, "public/$id", 512) ?: return@directProbe false
                direct.status == 404 && direct.noStore && direct.json && runCatching {
                    val body = JSONObject(direct.body)
                    body.keys().asSequence().toSet() == setOf("status") && body.getString("status") == "not_found"
                }.getOrDefault(false)
            }
        }
    }

    private fun get(root: URI, path: String, maxBytes: Int): Reply? {
        val url = root.resolve("/v2/community/expert/$path").toURL()
        val connection = url.openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("Cache-Control", "no-cache")
            val status = connection.responseCode
            if (status != 200 && status != 404) return null
            val header = connection.getHeaderField("Cache-Control").orEmpty()
            val noStore = header.split(',').any { it.trim().equals("no-store", ignoreCase = true) }
            val json = connection.contentType.orEmpty().substringBefore(';').trim().equals(
                "application/json", ignoreCase = true,
            )
            if (!json || !noStore) return null
            val body = (if (status == 404) connection.errorStream else connection.inputStream) ?: return null
            body.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(512)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (output.size() + count > maxBytes) return null
                    output.write(buffer, 0, count)
                }
                Reply(status, noStore, json, output.toString(Charsets.UTF_8.name()))
            }
        } catch (_: java.io.IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private data class Reply(val status: Int, val noStore: Boolean, val json: Boolean, val body: String)
}
