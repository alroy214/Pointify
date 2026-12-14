package com.alroy.pointify.community.firebase

import android.content.Context
import android.util.AtomicFile
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-owned preparation for the durable consent operation. Discover actual
 * Firebase paths using only the signed-in owner's token; never mint a trusted
 * inventory, writer-fence attestation or terminal proof from these observations.
 *
 * Each scope is recorded independently. A denied or interrupted read is not an
 * empty scope. This inventory is a cleanup plan, not permission to delete.
 */
internal class FirebaseSparkNativePreparation(context: Context, app: FirebaseApp) {
    private val auth = FirebaseAuth.getInstance(app)
    private val db = FirebaseFirestore.getInstance(app)
    private val directory = File(context.noBackupFilesDir, "spark-erasure-preparation")

    init {
        require(app.options.projectId == PROJECT)
    }

    private data class Binding(val owner: SparkErasureOwner, val receipt: String, val readTime: String)

    internal enum class Result { NotPreparing, Observed, Unresolved }

    private enum class Scope {
        ProfileAndHandle,
        VectorRootsAndLeaves,
        AuthoredSocial,
        ExpertPublications,
        ExpertJobsAndQuota,
        CuratedAndVisibility,
        CloudBackup,
    }

    suspend fun prepare(receipt: String): Result {
        val binding = currentPreparation(receipt) ?: return Result.NotPreparing
        val observations = JSONObject()
        var unresolved = false
        for (scope in Scope.entries) {
            val result = try {
                val paths = discover(binding, scope)
                checkCurrent(binding)
                JSONObject().put("state", "observed").put("paths", JSONArray(paths.sorted()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Do not store a provider error body, token or a guessed empty inventory.
                unresolved = true
                JSONObject().put("state", "unresolved")
            }
            observations.put(scope.name, result)
            checkCurrent(binding)
            persist(binding, observations)
        }
        return if (unresolved) Result.Unresolved else Result.Observed
    }

    private suspend fun currentPreparation(receipt: String): Binding? {
        if (!NativeSparkErasureWorker.RECEIPT.matches(receipt)) return null
        val owner = auth.currentUser?.let(::requestOwner) ?: return null
        val operation = db.collection(FirebaseSparkOwnerErasureSession.JOBS)
            .document(owner.operation).get(Source.SERVER).await()
        if (operation.metadata.isFromCache || operation.getLong("schema") != 1L ||
            operation.getString("uid") != owner.uid || operation.getLong("createdAtMs") != owner.createdAtMs ||
            operation.getString("clientReceipt") != receipt || operation.getString("state") != "preparing"
        ) return null
        val receiptRow = db.collection(FirebaseSparkOwnerErasureSession.RECEIPTS)
            .document(receipt).get(Source.SERVER).await()
        if (receiptRow.metadata.isFromCache || receiptRow.data != mapOf("state" to "in_process") ||
            auth.currentUser?.let(::requestOwner) != owner
        ) return null
        // Pin all discovery queries to the same server snapshot. A local clock
        // or a mix of pages from different snapshots cannot define an inventory.
        val provisional = Binding(owner, receipt, "")
        val rows = post(provisional, "documents:batchGet", JSONObject()
            .put("documents", JSONArray(listOf("$DOCUMENTS/${FirebaseSparkOwnerErasureSession.JOBS}/${owner.operation}")))
            .put("mask", JSONObject().put("fieldPaths", JSONArray(listOf("state", "clientReceipt")))))
        check(rows.length() == 1)
        val row = rows.getJSONObject(0)
        val found = row.getJSONObject("found")
        check(found.getString("name") == "$DOCUMENTS/${FirebaseSparkOwnerErasureSession.JOBS}/${owner.operation}")
        val fields = found.getJSONObject("fields")
        check(fields.getJSONObject("state").getString("stringValue") == "preparing")
        check(fields.getJSONObject("clientReceipt").getString("stringValue") == receipt)
        val readTime = row.getString("readTime")
        Instant.parse(readTime)
        return provisional.copy(readTime = readTime)
    }

    private fun checkCurrent(binding: Binding) {
        check(auth.currentUser?.let(::requestOwner) == binding.owner)
    }

    private suspend fun discover(binding: Binding, scope: Scope): Set<String> {
        val uid = binding.owner.uid
        val ownerKey = sha256(uid)
        return when (scope) {
            Scope.ProfileAndHandle ->
                exact(binding, listOf("profiles/$uid")) +
                    query(binding, "handles", field = "uid", value = uid)
            Scope.VectorRootsAndLeaves -> {
                val canonical = (1..10).map { "designs/${uid}_$it" }
                val roots = query(binding, "designs", field = "ownerUid", value = uid)
                val present = exact(binding, canonical)
                // A canonical key with mismatched attribution is not ours to delete.
                check(roots.containsAll(present))
                buildSet {
                    addAll(roots)
                    // Include exact canonical parents even when the parent document
                    // is missing: Firestore does not cascade deletes to children.
                    for (root in (roots + canonical).sorted()) {
                        for (collection in VECTOR_LEAVES) {
                            // Only descendants of the owner's own publication.
                            addAll(query(binding, collection, parent = root))
                        }
                    }
                }
            }
            Scope.AuthoredSocial -> buildSet {
                addAll(query(binding, "blocks", parent = "profiles/$uid"))
                // Legacy stars/reactions/reports are keyed by the actor UID,
                // and their documents do not contain actorUid. Enumerate only
                // design root names, then read the current owner's exact leaves.
                // If the owner-scoped rules deny a root scan or exact leaf read,
                // keep this scope unresolved rather than treat it as empty.
                val roots = query(binding, "designs")
                for (root in roots) {
                    addAll(exact(binding, SOCIAL_LEAVES.map { "$root/$it/$uid" }))
                }
                // New indexed leaves also cover orphaned parents once that
                // ownership contract is deployed and legacy rows are migrated.
                for (collection in SOCIAL_LEAVES) {
                    addAll(query(binding, collection, field = "actorUid", value = uid, descendants = true))
                }
            }
            Scope.ExpertPublications -> buildSet {
                val legacy = query(binding, "expertPublications", field = "ownerUid", value = uid)
                addAll(legacy)
                val catalog = query(binding, "expertCatalog", field = "ownerUid", value = uid)
                addAll(catalog)
                val canonical = (1..10).map { "expertPublications/${uid}_$it" }
                val canonicalCatalog = (1..10).map { "expertCatalog/${uid}_$it" }
                check(legacy.containsAll(exact(binding, canonical)))
                check(catalog.containsAll(exact(binding, canonicalCatalog)))
                for (root in (legacy + canonical).sorted()) {
                    addAll(query(binding, "media", parent = root))
                }
                addAll(query(binding, "expertV2PublicMedia", field = "ownerKey", value = ownerKey))
            }
            Scope.ExpertJobsAndQuota -> buildSet {
                addAll(query(binding, "slots", parent = "expertRecipeRequests/$uid"))
                addAll(query(binding, "expertV2TrustedJobs", field = "owner", value = ownerKey))
                addAll(query(binding, "expertV2PrivateReviews", field = "ownerUid", value = uid))
                addAll(query(binding, "expertStages", field = "ownerUid", value = uid))
                addAll(exact(binding, listOf("expertV2PublicationCounts/$ownerKey", "expertStageLocks/$uid")))
                // Day-first quota keys do not expose ownerUid as a query field.
                // Enumerate the whole account lifetime, not a fixed pilot window.
                val first = Instant.ofEpochMilli(binding.owner.createdAtMs).atZone(ZoneOffset.UTC).toLocalDate()
                val last = Instant.parse(binding.readTime).atZone(ZoneOffset.UTC).toLocalDate()
                check(!first.isAfter(last))
                var day = first
                while (!day.isAfter(last)) {
                    val chunk = mutableListOf<String>()
                    repeat(BATCH_SIZE) {
                        if (!day.isAfter(last)) {
                            chunk += "expertV2QuotaAccount/$day-$ownerKey"
                            day = day.plusDays(1)
                        }
                    }
                    addAll(exact(binding, chunk))
                }
            }
            Scope.CuratedAndVisibility ->
                query(binding, "expertPresetBoard", field = "ownerUid", value = uid) +
                    exact(binding, listOf(
                        "expertPresetEntitlements/$uid",
                        "communityVectorOwnerVisibility/$uid",
                        "communityAccountVisibility/$ownerKey",
                        "members/$uid",
                    ))
            Scope.CloudBackup ->
                exact(binding, listOf("pointifyPrivateBackups/$uid")) +
                    query(binding, "snapshots", parent = "pointifyPrivateBackups/$uid")
        }
    }

    /**
     * Firestore REST supports a projection; only path/owner metadata is read.
     * The query is authorized by Firebase rules, never by a local client flag.
     */
    private suspend fun query(
        binding: Binding,
        collection: String,
        parent: String? = null,
        field: String? = null,
        value: String? = null,
        descendants: Boolean = false,
    ): Set<String> {
        check((field == null) == (value == null))
        check(!descendants || parent == null)
        val found = linkedSetOf<String>()
        var after: String? = null
        do {
            val select = JSONObject().put("fields", JSONArray().put(
                JSONObject().put("fieldPath", field ?: "__name__"),
            ))
            val structured = JSONObject()
                .put("from", JSONArray().put(JSONObject()
                    .put("collectionId", collection).put("allDescendants", descendants)))
                .put("select", select)
                .put("orderBy", JSONArray().put(JSONObject()
                    .put("field", JSONObject().put("fieldPath", "__name__")).put("direction", "ASCENDING")))
                .put("limit", PAGE_SIZE)
            if (field != null) {
                structured.put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", field))
                    .put("op", "EQUAL").put("value", JSONObject().put("stringValue", value))))
            }
            if (after != null) {
                structured.put("startAt", JSONObject().put("before", false)
                    .put("values", JSONArray().put(JSONObject().put("referenceValue", after))))
            }
            val endpoint = if (parent == null) "documents:runQuery" else "documents/$parent:runQuery"
            val rows = post(binding, endpoint, JSONObject()
                .put("structuredQuery", structured).put("readTime", binding.readTime))
            var readTime = false
            var count = 0
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.has("readTime")) {
                    check(Instant.parse(row.getString("readTime")) == Instant.parse(binding.readTime))
                    readTime = true
                }
                val doc = row.optJSONObject("document") ?: continue
                val name = doc.getString("name")
                val path = documentPath(name)
                val parts = path.split('/')
                if (descendants) {
                    check(parts.size >= 2 && parts[parts.size - 2] == collection)
                    check(parts.last() == binding.owner.uid)
                } else {
                    val expected = if (parent == null) collection else "$parent/$collection"
                    check(path.substringBeforeLast('/') == expected)
                }
                if (field != null) {
                    check(doc.getJSONObject("fields").getJSONObject(field).getString("stringValue") == value)
                }
                check(found.add(path))
                after = name
                count++
            }
            check(readTime && count <= PAGE_SIZE)
        } while (count == PAGE_SIZE)
        return found
    }

    private suspend fun exact(binding: Binding, paths: List<String>): Set<String> {
        val found = linkedSetOf<String>()
        for (group in paths.chunked(BATCH_SIZE)) {
            val expected = group.toSet()
            check(expected.size == group.size)
            val response = post(binding, "documents:batchGet", JSONObject()
                .put("documents", JSONArray(group.map { "$DOCUMENTS/$it" }))
                .put("mask", JSONObject().put("fieldPaths", JSONArray().put("__name__")))
                .put("readTime", binding.readTime))
            val seen = mutableSetOf<String>()
            for (i in 0 until response.length()) {
                val row = response.getJSONObject(i)
                check(Instant.parse(row.getString("readTime")) == Instant.parse(binding.readTime))
                val doc = row.optJSONObject("found")
                val path = documentPath(doc?.getString("name") ?: row.getString("missing"))
                check(path in expected && seen.add(path))
                if (doc != null) found += path
            }
            check(seen == expected)
        }
        return found
    }

    private fun documentPath(name: String): String {
        check(name.startsWith("$DOCUMENTS/"))
        val path = name.removePrefix("$DOCUMENTS/")
        val parts = path.split('/')
        check(parts.size % 2 == 0 && parts.all(SEGMENT::matches))
        return path
    }

    private suspend fun post(binding: Binding, endpoint: String, body: JSONObject): JSONArray {
        checkCurrent(binding)
        val user = checkNotNull(auth.currentUser)
        val token = checkNotNull(user.getIdToken(false).await().token)
        checkCurrent(binding)
        val result = withContext(Dispatchers.IO) {
            val connection = URL("https://firestore.googleapis.com/v1/$DATABASE/$endpoint")
                .openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.requestMethod = "POST"
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Cache-Control", "no-store")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                check(connection.responseCode == 200)
                val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val output = StringBuilder()
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        output.append(buffer, 0, count)
                        check(output.length <= MAX_RESPONSE)
                    }
                    output.toString()
                }
                JSONArray(payload)
            } finally {
                connection.disconnect()
            }
        }
        checkCurrent(binding)
        return result
    }

    private suspend fun persist(binding: Binding, observations: JSONObject) = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdir() || directory.isDirectory)
        val file = AtomicFile(File(directory, sha256(binding.receipt) + ".json"))
        val plan = JSONObject()
            .put("schema", 1)
            .put("state", "candidate_inventory_not_authorization")
            .put("uid", binding.owner.uid)
            .put("createdAtMs", binding.owner.createdAtMs)
            .put("operation", binding.owner.operation)
            .put("clientReceipt", binding.receipt)
            .put("readTime", binding.readTime)
            .put("scopes", observations)
            .put("coverageUnresolved", JSONArray(listOf(
                "historical_social_owner_index",
                "unattributed_legacy_expert_lineage",
                "orphaned_and_historical_namespaces",
                "all_writer_fences_and_independent_absence",
            )))
        val output = file.startWrite()
        try {
            output.write(plan.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private companion object {
        const val PROJECT = "pointify-community-preview"
        const val DATABASE = "projects/$PROJECT/databases/(default)"
        const val DOCUMENTS = "$DATABASE/documents"
        const val PAGE_SIZE = 100
        const val BATCH_SIZE = 10
        const val MAX_RESPONSE = 512 * 1024
        val SEGMENT = Regex("[A-Za-z0-9_-]{1,256}")
        val SOCIAL_LEAVES = listOf("stars", "reactions", "comments", "reports")
        val VECTOR_LEAVES = listOf("payload") + SOCIAL_LEAVES
    }
}
