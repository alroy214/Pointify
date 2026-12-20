package com.alroy.pointify.community.firebase

import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Spark REST transport for one private backup document; not mounted in UI. */
internal class FirebaseSparkPrivateBackupPort(
    private val expected: SparkPrivateBackupErasure.Fence,
    private val readActiveFence: suspend () -> SparkPrivateBackupErasure.Fence,
    private val freshBoundIdToken: suspend (SparkPrivateBackupErasure.Fence) -> String,
    private val leaf: FirebaseBackupLeaf = FirebaseBackupLeaf.Current,
) : SparkPrivateBackupErasure.Port {
    init {
        require(Regex("[A-Za-z0-9_-]{1,128}").matches(expected.uid))
    }

    private val document =
        "projects/pointify-community-preview/databases/(default)/documents/" +
            "pointifyPrivateBackups/${expected.uid}/snapshots/${leaf.path}"

    override suspend fun readFence(): SparkPrivateBackupErasure.Fence = readActiveFence()

    override suspend fun readBackupVersion(): Instant? {
        // Do not fetch the user's private backup bytes to prove its absence.
        val response = request("GET", "mask.fieldPaths=schema")
        if (response.status == 404 &&
            JSONObject(response.body).optJSONObject("error")?.optString("status") == "NOT_FOUND"
        ) return null
        check(response.status == 200)
        val json = JSONObject(response.body)
        check(json.getString("name") == document)
        val schema = json.getJSONObject("fields").getJSONObject("schema").getString("integerValue")
        check(if (leaf == FirebaseBackupLeaf.Named) schema == "2" else isErasablePrivateBackupSchema(schema))
        return Instant.parse(json.getString("updateTime"))
    }

    override suspend fun removeBackup(version: Instant) {
        val versionText = URLEncoder.encode(version.toString(), StandardCharsets.UTF_8.name())
        val response = request("DELETE", "currentDocument.updateTime=$versionText")
        check(response.status == 200 && JSONObject(response.body).length() == 0)
    }

    private data class Response(val status: Int, val body: String)

    private suspend fun request(method: String, query: String): Response {
        val token = freshBoundIdToken(expected)
        check(token.isNotBlank() && token.length <= 16_384 && token.none { it.isWhitespace() })
        return withContext(Dispatchers.IO) {
            val connection = URL("https://firestore.googleapis.com/v1/$document?$query")
                .openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.requestMethod = method
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Cache-Control", "no-store")
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.reader(StandardCharsets.UTF_8)?.use { reader ->
                    val chars = CharArray(2048)
                    val builder = StringBuilder()
                    while (true) {
                        val count = reader.read(chars)
                        if (count == -1) break
                        check(builder.length + count <= 8192)
                        builder.append(chars, 0, count)
                    }
                    builder.toString()
                }.orEmpty()
                Response(code, body)
            } finally {
                connection.disconnect()
            }
        }
    }
}

/** Metadata-only recognition; deletion still requires the same authenticated fence and CAS. */
internal fun isErasablePrivateBackupSchema(schema: String): Boolean = schema == "1" || schema == "2"
