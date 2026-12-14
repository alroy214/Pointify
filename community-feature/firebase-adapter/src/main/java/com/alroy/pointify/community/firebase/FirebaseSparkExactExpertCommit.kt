package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exact owner-media erasure on Spark. Current attributed rows can be queried
 * by exact ownerKey. Legacy rows are supplied by a separately sealed review.
 * Acknowledgement or the absence of a local Firebase session is never proof.
 */
internal class FirebaseSparkExactExpertCommit(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    data class Candidate(
        val publicationId: String,
        val reviewedUpdateTime: Instant,
        val reviewedInRecentFeed: Boolean,
    )

    internal data class Attributed(
        val publicationId: String,
        val updateTime: Instant,
        val mediaSha256: String,
    )

    internal sealed interface OwnerResult {
        data object Empty : OwnerResult
        data object Unknown : OwnerResult
        data class Present(val value: Attributed) : OwnerResult
    }

    internal enum class CommitOutcome { Acknowledged, Denied, Unknown }

    /** Independently query one current attributed owned row, or one exact reviewed ID. */
    suspend fun readAttributed(
        lease: SparkPrivateBackupErasure.Fence,
        publicationId: String? = null,
    ): OwnerResult {
        require(publicationId == null || HEX.matches(publicationId))
        val ownerKey = MessageDigest.getInstance("SHA-256")
            .digest(lease.uid.toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        fun equal(field: String, wireValue: JSONObject) = JSONObject().put(
            "fieldFilter", JSONObject().put("field", JSONObject().put("fieldPath", field))
                .put("op", "EQUAL").put("value", wireValue),
        )
        val ownerFilter = equal("ownerKey", JSONObject().put("stringValue", ownerKey))
        val where = if (publicationId == null) ownerFilter else JSONObject().put(
            "compositeFilter", JSONObject().put("op", "AND").put("filters", JSONArray()
                .put(ownerFilter)
                .put(equal("__name__", JSONObject().put("referenceValue", "$DOCUMENTS/expertV2PublicMedia/$publicationId")))),
        )
        val select = JSONArray().put(JSONObject().put("fieldPath", "ownerKey"))
            .put(JSONObject().put("fieldPath", "status"))
            .put(JSONObject().put("fieldPath", "sha256"))
        val query = JSONObject().put("structuredQuery", JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", "expertV2PublicMedia")))
            .put("where", where)
            .put("select", JSONObject().put("fields", select))
            .put("limit", 1))
        val response = request(lease, Rpc.Query, query) ?: return OwnerResult.Unknown
        if (response.status != 200) return OwnerResult.Unknown
        return try {
            decodeOwnerRows(response.body, ownerKey, publicationId)
        } catch (_: Exception) {
            OwnerResult.Unknown
        }
    }

    suspend fun deleteExact(lease: SparkPrivateBackupErasure.Fence, candidate: Candidate): Boolean =
        commitExact(lease, candidate) == CommitOutcome.Acknowledged

    suspend fun commitExact(lease: SparkPrivateBackupErasure.Fence, candidate: Candidate): CommitOutcome {
        require(HEX.matches(candidate.publicationId))
        val body = JSONObject().put("writes", exactWrites(candidate))
        val response = request(lease, Rpc.Commit, body) ?: return CommitOutcome.Unknown
        return try {
            val result = JSONObject(response.body)
            if (response.status == 403 && result.optJSONObject("error")?.optString("status") == "PERMISSION_DENIED") {
                CommitOutcome.Denied
            } else if (response.status == 200 &&
                result.getJSONArray("writeResults").length() == body.getJSONArray("writes").length()
            ) {
                Instant.parse(result.getString("commitTime"))
                CommitOutcome.Acknowledged
            } else {
                CommitOutcome.Unknown
            }
        } catch (_: Exception) {
            CommitOutcome.Unknown
        }
    }

    private fun decodeOwnerRows(payload: String, ownerKey: String, exactId: String?): OwnerResult {
        val rows = JSONArray(payload)
        var readTimeSeen = false
        var found: Attributed? = null
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            if (row.has("readTime")) {
                Instant.parse(row.getString("readTime"))
                readTimeSeen = true
            }
            if (!row.has("document")) continue
            if (found != null) return OwnerResult.Unknown
            val doc = row.getJSONObject("document")
            val name = doc.getString("name")
            val prefix = "$DOCUMENTS/expertV2PublicMedia/"
            if (!name.startsWith(prefix)) return OwnerResult.Unknown
            val id = name.removePrefix(prefix)
            if (!HEX.matches(id) || exactId != null && id != exactId) return OwnerResult.Unknown
            val fields = doc.getJSONObject("fields")
            if (fields.getJSONObject("ownerKey").getString("stringValue") != ownerKey ||
                fields.getJSONObject("status").getString("stringValue") != "published"
            ) return OwnerResult.Unknown
            val digest = fields.getJSONObject("sha256").getString("stringValue")
            if (!HEX.matches(digest)) return OwnerResult.Unknown
            found = Attributed(id, Instant.parse(doc.getString("updateTime")), digest)
        }
        if (!readTimeSeen) return OwnerResult.Unknown
        return found?.let { OwnerResult.Present(it) } ?: OwnerResult.Empty
    }

    private enum class Rpc(val route: String) { Query("runQuery"), Commit("commit") }
    private data class Response(val status: Int, val body: String)

    private suspend fun request(
        lease: SparkPrivateBackupErasure.Fence,
        rpc: Rpc,
        body: JSONObject,
    ): Response? {
        if (readFenceFromServer() != lease) return null
        val user = checkNotNull(auth.currentUser)
        require(user.isEmailVerified && user.uid == lease.uid &&
            user.metadata?.creationTimestamp == lease.accountCreatedAtMillis)
        val token = checkNotNull(user.getIdToken(false).await().token)
        require(auth.currentUser === user)
        require(token.length in 1..16_384 && token.none(Char::isWhitespace))
        val response = withContext(Dispatchers.IO) {
            val connection = URL("https://firestore.googleapis.com/v1/$DOCUMENTS:${rpc.route}")
                .openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.requestMethod = "POST"
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Cache-Control", "no-store")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val input = if (status in 200..299) connection.inputStream else connection.errorStream
                val content = input?.reader(Charsets.UTF_8)?.use { reader ->
                    val chars = CharArray(4096)
                    val text = StringBuilder()
                    while (true) {
                        val count = reader.read(chars)
                        if (count < 0) break
                        check(text.length + count <= 16_384)
                        text.append(chars, 0, count)
                    }
                    text.toString()
                }.orEmpty()
                Response(status, content)
            } finally {
                connection.disconnect()
            }
        }
        return response.takeIf { auth.currentUser === user }
    }

    private fun exactWrites(candidate: Candidate): JSONArray {
        val id = candidate.publicationId
        val writes = JSONArray()
        if (candidate.reviewedInRecentFeed) {
            val remove = JSONObject().put("fieldPath", "ids").put(
                "removeAllFromArray", JSONObject().put("values", JSONArray().put(JSONObject().put("stringValue", id))),
            )
            writes.put(JSONObject().put(
                "transform", JSONObject().put("document", "$DOCUMENTS/expertV2PublicFeed/recent")
                    .put("fieldTransforms", JSONArray().put(remove)),
            ).put("currentDocument", JSONObject().put("exists", true)))
        }
        writes.put(JSONObject().put("delete", "$DOCUMENTS/expertV2PublicMedia/$id").put(
            "currentDocument", JSONObject().put("updateTime", candidate.reviewedUpdateTime.toString()),
        ))
        return writes
    }

    private companion object {
        const val DOCUMENTS = "projects/pointify-community-preview/databases/(default)/documents"
        val HEX = Regex("[a-f0-9]{64}")
    }
}
