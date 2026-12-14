package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exact owner-media erasure on Spark. Existing Preview Firestore Rules decide
 * authorization from an immutable admin proof; the app never writes a proof.
 * An acknowledged batch is not an absence observation.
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

    suspend fun deleteExact(lease: SparkPrivateBackupErasure.Fence, candidate: Candidate): Boolean {
        require(HEX.matches(candidate.publicationId))
        if (readFenceFromServer() != lease) return false
        val user = checkNotNull(auth.currentUser)
        require(user.isEmailVerified && user.uid == lease.uid && user.metadata?.creationTimestamp == lease.accountCreatedAtMillis)
        val token = checkNotNull(user.getIdToken(true).await().token)
        require(auth.currentUser === user)
        require(token.length in 1..16_384 && token.none(Char::isWhitespace))
        val body = JSONObject().put("writes", exactWrites(candidate))
        return withContext(Dispatchers.IO) {
            val connection = URL("https://firestore.googleapis.com/v1/$DOCUMENTS:commit")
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
                if (connection.responseCode != 200) return@withContext false
                val chars = CharArray(4096)
                val receipt = connection.inputStream.reader(Charsets.UTF_8).use { reader ->
                    val response = StringBuilder()
                    while (true) {
                        val count = reader.read(chars)
                        if (count < 0) break
                        check(response.length + count <= 8192)
                        response.append(chars, 0, count)
                    }
                    JSONObject(response.toString())
                }
                Instant.parse(receipt.getString("commitTime"))
                receipt.getJSONArray("writeResults").length() == body.getJSONArray("writes").length()
            } finally {
                connection.disconnect()
            }
        }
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
