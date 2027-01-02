package com.alroy.pointify.community.firebase

import android.content.Context
import android.util.AtomicFile
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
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
import kotlinx.coroutines.NonCancellable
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
internal class FirebaseSparkNativePreparation(
    context: Context,
    app: FirebaseApp,
    private val includeNamedProfiles: Boolean = false,
) {
    private val auth = FirebaseAuth.getInstance(app)
    private val db = FirebaseFirestore.getInstance(app)
    private val directory = File(context.noBackupFilesDir, "spark-erasure-preparation")
    @Volatile private var galleryClient: NativeGalleryErasureClient? = null

    internal fun configureGalleryRetirement(origin: String?) {
        galleryClient = origin?.takeIf { it == NATIVE_GALLERY_ERASURE_ORIGIN }?.let(::NativeGalleryErasureClient)
    }

    init {
        require(app.options.projectId == PROJECT)
    }

    private data class Binding(val owner: SparkErasureOwner, val receipt: String, val readTime: String)

    private data class Plan(val binding: Binding, val paths: Set<String>)

    private enum class WriteResult { Committed, Denied }

    private enum class Scope {
        ProfileAndHandle,
        VectorRootsAndLeaves,
        AuthoredSocial,
        ExpertPublications,
        ExpertJobsAndQuota,
        CuratedAndVisibility,
        CloudBackup,
    }

    /**
     * The preparing request is itself the durable owner fence. The application
     * owns discovery, execution, retry and Auth-last; it never promotes its own
     * observations into a privileged operator proof.
     */
    suspend fun process(
        receipt: String,
        acknowledgement: NativeSparkLocalAuthAcknowledgement,
    ): NativeSparkWorkOutcome? {
        val binding = currentPreparation(receipt) ?: return null
        val contract = deploymentContract(binding) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (!pairedErasureMarkersPresent(binding) || !galleryRetirementReady(binding, contract)) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        // Remove the bounded owner receipts before pinning the sweep snapshot.
        // Writer rules must already fence new receipts at admission, and the
        // trusted publisher checks the original receipt before storing results.
        val slotPaths = SLOTS.map { "expertRecipeRequests/${binding.owner.uid}/slots/$it" }
        val observedSlots = exact(binding, slotPaths)
        if (deletePaths(binding, observedSlots.sorted()) != WriteResult.Committed) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        val sweep = currentPreparation(receipt) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (deploymentContract(sweep) != contract || exact(sweep, slotPaths).isNotEmpty()) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        val plan = prepare(sweep, contract) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (!clean(plan)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved

        // A new server snapshot, not the original candidate or a write ACK,
        // must find no remaining owned records in any supported scope.
        val verification = currentPreparation(receipt) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        val remaining = prepare(verification, contract) ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (remaining.paths.isNotEmpty() || exact(verification, slotPaths).isNotEmpty() ||
            !pairedErasureMarkersPresent(verification) || deploymentContract(verification) != contract ||
            !galleryRetirementReady(verification, contract)
        ) {
            return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
        checkCurrent(verification)
        val user = auth.currentUser ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        if (requestOwner(user) != verification.owner) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
        try {
            user.delete().await()
        } catch (_: FirebaseAuthRecentLoginRequiredException) {
            return NativeSparkWorkOutcome.NeedsFreshConfirmation
        }
        return if (withContext(NonCancellable) { acknowledgement.record(receipt) }) {
            NativeSparkWorkOutcome.AuthDeletionAcknowledged
        } else {
            NativeSparkWorkOutcome.MoreWorkOrUnresolved
        }
    }

    /**
     * Deployment-wide schema contract, not a user allowlist or approval.
     * The rules, indexes and privileged writers must implement these versions
     * for everyone before Auth-last can rely on the enumerated scopes.
     */
    private suspend fun deploymentContract(binding: Binding): NativeGalleryDeletionContract? {
        checkCurrent(binding)
        val snapshot = db.collection("config").document("nativeAccountDeletion").get(Source.SERVER).await()
        checkCurrent(binding)
        return if (snapshot.metadata.isFromCache) null else nativeGalleryDeletionContract(snapshot.data)
    }

    private suspend fun galleryRetirementReady(binding: Binding, contract: NativeGalleryDeletionContract): Boolean {
        if (contract == NativeGalleryDeletionContract.Legacy) return true
        val client = galleryClient ?: return false
        checkCurrent(binding)
        val user = auth.currentUser ?: return false
        val token = user.getIdToken(false).await().token ?: return false
        checkCurrent(binding)
        if (!client.complete(token, binding.receipt)) return false
        checkCurrent(binding)
        val current = currentPreparation(binding.receipt) ?: return false
        return current.owner == binding.owner && deploymentContract(current) == contract
    }

    private suspend fun pairedErasureMarkersPresent(binding: Binding): Boolean {
        checkCurrent(binding)
        val expected = FirebaseSparkOwnerErasureSession.ERASING_MARKER
        val vector = db.document(binding.owner.vectorErasureMarker).get(Source.SERVER).await()
        checkCurrent(binding)
        val expert = db.document(binding.owner.expertErasureMarker).get(Source.SERVER).await()
        checkCurrent(binding)
        return !vector.metadata.isFromCache && !expert.metadata.isFromCache &&
            vector.data == expected && expert.data == expected
    }

    private suspend fun prepare(binding: Binding, contract: NativeGalleryDeletionContract): Plan? {
        val observations = JSONObject()
        val all = linkedSetOf<String>()
        var unresolved = false
        for (scope in Scope.entries) {
            val result = try {
                val paths = discover(binding, scope)
                checkCurrent(binding)
                all.addAll(paths)
                JSONObject().put("state", "observed").put("paths", JSONArray(paths.sorted()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A denied read is never an empty scope.
                unresolved = true
                JSONObject().put("state", "unresolved")
            }
            observations.put(scope.name, result)
            checkCurrent(binding)
            persist(binding, observations, contract)
        }
        return if (unresolved) null else Plan(binding, all)
    }

    private suspend fun clean(plan: Plan): Boolean {
        val binding = plan.binding
        val paths = plan.paths.toMutableSet()
        // Check all path shapes before touching any data. Rules independently
        // enforce actual ownership and exact paired shared-counter mutations.
        if (!paths.all { supportedPath(binding, it) }) return false

        // Preparing is owner consent, not authoritative generation/fence evidence.
        // A selected public avatar needs independently authorized cleanup before Auth-last.
        if ("expertPublicProfileAvatars/${binding.owner.uid}" in paths) return false

        suspend fun remove(path: String): Boolean {
            if (path !in paths) return true
            val ok = deletePaths(binding, listOf(path)) == WriteResult.Committed
            if (ok) paths.remove(path)
            return ok
        }

        // A later receipt means the admission fence is not established.
        if (paths.any { it.startsWith("expertRecipeRequests/") }) return false

        // Stars are the sole shared counter mutation. Do not read peer reports
        // or a hidden design: rules validate the exact decrement atomically.
        for (path in paths.filter { it.split('/').getOrNull(2) == "stars" }.sorted()) {
            if (!removeStar(binding, path)) return false
            paths.remove(path)
        }

        // Authored social leaves and own payloads precede their roots.
        for (path in paths.filter { it.startsWith("designs/") && it.count { c -> c == '/' } == 3 }.sorted()) {
            if (!remove(path)) return false
        }
        for (path in paths.filter { it.startsWith("designs/") }.sorted()) {
            if (!remove(path)) return false
        }

        // Keep the parent/attribution record until its associated payload
        // and catalog entry can be deleted with it in the same commit.
        val legacyIds = paths.filter {
            it.startsWith("expertPublications/") || it.startsWith("expertCatalog/")
        }.map { it.split('/')[1] }.distinct().sorted()
        for (id in legacyIds) {
            val bundle = paths.filter {
                it == "expertCatalog/$id" || it == "expertPublications/$id" ||
                    it.startsWith("expertPublications/$id/media/")
            }
            if (deletePaths(binding, bundle) != WriteResult.Committed) return false
            paths.removeAll(bundle.toSet())
        }
        // Exact V2 media removal either succeeds independently, or unlinks only
        // its own ID from the shared recent feed in the same commit.
        for (path in paths.filter { it.startsWith("expertV2PublicMedia/") }.sorted()) {
            if (!removeExpertMedia(binding, path)) return false
            paths.remove(path)
        }
        for (path in paths.filter { it.startsWith("accountErasureVerifiedExpertOwnership/") }.sorted()) {
            if (!remove(path)) return false
        }

        // Named data must be gone before legacy preparation or terminal proof can finish.
        if (includeNamedProfiles && !remove("pointifyPrivateBackups/${binding.owner.uid}/snapshots/named")) {
            return false
        }

        // Reviews first, then jobs, then the account-only counters/locks.
        // Shared community quota and curated registry assets never enter the plan.
        val prefixes = listOf(
            "expertV2PrivateReviews/", "expertV2TrustedJobs/", "expertStages/",
            "expertStageLocks/", "expertV2QuotaAccount/", "expertV2PublicationCounts/",
            "expertPresetBoard/", "expertPresetEntitlements/", "pointifyPrivateBackups/",
            "communityVectorOwnerVisibility/", "members/",
        )
        for (prefix in prefixes) {
            for (path in paths.filter { it.startsWith(prefix) }.sortedByDescending { it.length }) {
                if (!remove(path)) return false
            }
        }

        // Block list leaves precede the profile. The active handle and profile
        // are a paired deletion; aliases, if any, are individually owner-scoped.
        for (path in paths.filter { it.startsWith("profiles/") && it.count { c -> c == '/' } == 3 }) {
            if (!remove(path)) return false
        }
        val profilePath = "profiles/${binding.owner.uid}"
        val handles = paths.filter { it.startsWith("handles/") }.sorted()
        if (profilePath in paths) {
            val profile = db.document(profilePath).get(Source.SERVER).await()
            checkCurrent(binding)
            if (profile.metadata.isFromCache || !profile.exists()) return false
            val handle = profile.getString("handle")?.takeIf { it.isNotBlank() }?.let { "handles/$it" }
            val pair = listOf(profilePath) + handles.filter { it == handle }
            // A missing or reassigned legacy handle must not authorize deleting
            // another account's claim. The rules can allow removal of our profile alone.
            if (deletePaths(binding, pair) != WriteResult.Committed) return false
            paths.removeAll(pair.toSet())
        }
        for (path in handles) if (!remove(path)) return false
        return paths.isEmpty()
    }

    private fun supportedPath(binding: Binding, path: String): Boolean {
        val parts = path.split('/')
        if (parts.size !in setOf(2, 4) || !parts.all(SEGMENT::matches)) return false
        val uid = binding.owner.uid
        val key = sha256(uid)
        val root = parts[0]
        val id = parts[1]
        fun ownSlot() = (1..10).any { id == "${uid}_$it" }
        return if (parts.size == 4) {
            when (root) {
                "profiles" -> id == uid && parts[2] == "blocks"
                "designs" -> (ownSlot() && parts[2] == "payload" && parts[3] == "icon") ||
                    (parts[2] in SOCIAL_LEAVES && parts[3] == uid)
                "expertV2Ratings" -> HEX.matches(id) && parts[2] == "stars" && parts[3] == uid
                "expertPublications" -> ownSlot() && parts[2] == "media" && parts[3] == "current"
                "expertRecipeRequests" -> id == uid && parts[2] == "slots" && parts[3] in SLOTS
                "pointifyPrivateBackups" -> id == uid && parts[2] == "snapshots" &&
                    (parts[3] == "current" || (includeNamedProfiles && parts[3] == "named"))
                else -> false
            }
        } else {
            when (root) {
                "profiles", "expertPresetEntitlements", "communityVectorOwnerVisibility",
                "communityVectorAccountVisibility", "expertStageLocks", "members",
                "pointifyPrivateBackups", "expertPublicProfileAvatars" -> id == uid
                "handles" -> HANDLE.matches(id)
                "designs", "expertPublications", "expertCatalog" -> ownSlot()
                "expertV2PublicMedia", "accountErasureVerifiedExpertOwnership", "expertStages" -> HEX.matches(id)
                "expertV2TrustedJobs", "expertV2PrivateReviews" -> id.startsWith("$key-") &&
                    HEX.matches(id.removePrefix("$key-"))
                "expertV2QuotaAccount" -> id.endsWith("-$key") &&
                    DAY.matches(id.removeSuffix("-$key"))
                "expertV2PublicationCounts", "communityAccountVisibility" -> id == key
                "expertPresetBoard" -> BOARD.matches(id)
                else -> false
            }
        }
    }

    private suspend fun deletePaths(binding: Binding, paths: List<String>): WriteResult {
        if (paths.isEmpty()) return WriteResult.Committed
        check(paths.distinct().size == paths.size && paths.size <= 10)
        check(paths.all { supportedPath(binding, it) })
        return commit(binding, JSONArray(paths.map(::deleteWrite)))
    }

    private fun deleteWrite(path: String): JSONObject = JSONObject()
        .put("delete", "$DOCUMENTS/$path")
        .put("currentDocument", JSONObject().put("exists", true))

    private suspend fun removeStar(binding: Binding, path: String): Boolean {
        val first = deletePaths(binding, listOf(path))
        if (first == WriteResult.Committed) return true
        val parent = path.substringBefore("/stars/")
        val decrement = JSONObject().put("transform", JSONObject()
            .put("document", "$DOCUMENTS/$parent")
            .put("fieldTransforms", JSONArray().put(JSONObject()
                .put("fieldPath", "rating")
                .put("increment", JSONObject().put("integerValue", "-1")))))
            .put("currentDocument", JSONObject().put("exists", true))
        return commit(binding, JSONArray().put(decrement).put(deleteWrite(path))) == WriteResult.Committed
    }

    private suspend fun removeExpertMedia(binding: Binding, path: String): Boolean {
        val first = deletePaths(binding, listOf(path))
        if (first == WriteResult.Committed) return true
        val id = path.substringAfterLast('/')
        val unlink = JSONObject().put("transform", JSONObject()
            .put("document", "$DOCUMENTS/expertV2PublicFeed/recent")
            .put("fieldTransforms", JSONArray().put(JSONObject()
                .put("fieldPath", "ids")
                .put("removeAllFromArray", JSONObject().put("values", JSONArray().put(
                    JSONObject().put("stringValue", id),
                ))))))
            .put("currentDocument", JSONObject().put("exists", true))
        return commit(binding, JSONArray().put(unlink).put(deleteWrite(path))) == WriteResult.Committed
    }

    private suspend fun commit(binding: Binding, writes: JSONArray): WriteResult {
        // No automatic replay after an ambiguous network result. WorkManager
        // rediscovers remaining documents before attempting another mutation.
        checkCurrent(binding)
        val reply = request(binding, "documents:commit", JSONObject().put("writes", writes))
        if (reply.status == 403) return WriteResult.Denied
        check(reply.status == 200)
        val response = JSONObject(reply.body)
        check(response.getJSONArray("writeResults").length() == writes.length())
        Instant.parse(response.getString("commitTime"))
        return WriteResult.Committed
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
        val operationName = "$DOCUMENTS/${FirebaseSparkOwnerErasureSession.JOBS}/${owner.operation}"
        val rows = post(provisional, "documents:batchGet", JSONObject()
            .put("documents", JSONArray(listOf(operationName)))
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
                exact(binding, listOf("profiles/$uid", "expertPublicProfileAvatars/$uid")) +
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
                        // The author's own payload and authored leaves only.
                        // Peer interactions belong to their respective authors.
                        addAll(exact(binding, listOf("$root/payload/icon") +
                            SOCIAL_LEAVES.map { "$root/$it/$uid" }))
                    }
                }
            }
            Scope.AuthoredSocial -> buildSet {
                addAll(query(binding, "blocks", parent = "profiles/$uid"))
                // The owner index covers historical and orphaned leaves too.
                // No global scan of other users' private posts/reports.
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
                // Previously unattributed V2 media must use existing trusted
                // ownership records, queryable by their actual owner.
                val legacyProofs = query(binding, "accountErasureVerifiedExpertOwnership",
                    field = "ownerUid", value = uid)
                addAll(legacyProofs)
                addAll(exact(binding, legacyProofs.map {
                    "expertV2PublicMedia/${it.substringAfterLast('/')}"
                }))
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
        val reply = request(binding, endpoint, body)
        check(reply.status == 200)
        return JSONArray(reply.body)
    }

    private data class Reply(val status: Int, val body: String)

    private suspend fun request(binding: Binding, endpoint: String, body: JSONObject): Reply {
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
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val payload = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val output = StringBuilder()
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        output.append(buffer, 0, count)
                        check(output.length <= MAX_RESPONSE)
                    }
                    output.toString()
                }.orEmpty()
                Reply(status, payload)
            } finally {
                connection.disconnect()
            }
        }
        checkCurrent(binding)
        return result
    }

    private suspend fun persist(binding: Binding, observations: JSONObject, contract: NativeGalleryDeletionContract) = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdir() || directory.isDirectory)
        val file = AtomicFile(File(directory, sha256(binding.receipt) + ".json"))
        val plan = JSONObject()
            .put("schema", 1)
            .put("state", "owner_inventory_not_authorization")
            .put("uid", binding.owner.uid)
            .put("createdAtMs", binding.owner.createdAtMs)
            .put("operation", binding.owner.operation)
            .put("clientReceipt", binding.receipt)
            .put("readTime", binding.readTime)
            .put("scopes", observations)
            .put("coverageContract", if (contract == NativeGalleryDeletionContract.Gallery) "nativeAccountDeletion/schema2" else "nativeAccountDeletion/schema1")
        val output = file.startWrite()
        try {
            output.write(plan.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    suspend fun clear(receipt: String) = withContext(Dispatchers.IO) {
        check(NativeSparkErasureWorker.RECEIPT.matches(receipt))
        AtomicFile(File(directory, sha256(receipt) + ".json")).delete()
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
        val SOCIAL_LEAVES = listOf("stars", "reactions", "comments", "reports", "commentReports")
        val SLOTS = (1..10).map(Int::toString)
        val HANDLE = Regex("[a-z0-9_]{3,20}")
        val HEX = Regex("[a-f0-9]{64}")
        val DAY = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val BOARD = Regex("b(?:0[1-9]|10)")
    }
}
