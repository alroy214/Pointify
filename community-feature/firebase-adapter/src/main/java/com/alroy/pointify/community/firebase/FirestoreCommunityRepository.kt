package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.*
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import java.util.Locale

/** Explicitly constructed after opt-in. Server reads only; no durable community cache. */
class FirestoreCommunityRepository(
    app: FirebaseApp,
    environment: FirebaseEnvironment,
) : CommunityCatalogRepository, CommunitySocialRepository, CommunityReportsRepository {
    init {
        require(CommunityAuthPolicy.acceptsAuthProject(environment, app.options.projectId, app.options.applicationId))
    }
    private val auth = FirebaseAuth.getInstance(app)
    private val db = FirebaseFirestore.getInstance(app).also {
        it.firestoreSettings = FirebaseFirestoreSettings.Builder()
            .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
    }
    private val designs get() = db.collection("designs")
    private val profiles get() = db.collection("profiles")
    private fun uid(): String = requireNotNull(auth.currentUser?.uid) { "Authentication required" }
    private fun sameSession(expected: String) {
        check(auth.currentUser?.uid == expected) { "Community session changed" }
    }
    private class Cursor(
        val owner: FirestoreCommunityRepository,
        val uid: String,
        val query: CatalogQuery,
        val last: DocumentSnapshot,
    ) : CatalogCursor

    override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
        val viewer = uid()
        var q: Query = designs.whereEqualTo("status", "published")
        query.category?.let { q = q.whereEqualTo("category", it.name.lowercase(Locale.ROOT)) }
        if (query.order == CatalogOrder.POPULAR) q = q.orderBy("rating", Query.Direction.DESCENDING)
        q = q.orderBy("createdAt", Query.Direction.DESCENDING)
        if (cursor != null) {
            require(cursor is Cursor && cursor.owner === this && cursor.uid == viewer && cursor.query == query)
            q = q.startAfter(cursor.last)
        }
        val docs = q.limit(PAGE_SIZE).get(Source.SERVER).await().documents
        sameSession(viewer)
        val names = mutableMapOf<String, String>()
        val page = docs.map { doc ->
            val creator = requireNotNull(doc.getString("ownerUid"))
            sameSession(viewer)
            val name = names[creator] ?: (loadCreator(creator)?.displayName ?: creator).also { names[creator] = it }
            doc.galleryDesign(name)
        }
        sameSession(viewer)
        return CatalogPage(page, docs.lastOrNull()?.takeIf { docs.size.toLong() == PAGE_SIZE }?.let {
            Cursor(this, viewer, query, it)
        })
    }

    override suspend fun loadCreator(creatorId: String): CreatorProfile? {
        val viewer = uid()
        val doc = profiles.document(pathSegment(creatorId)).get(Source.SERVER).await()
        sameSession(viewer)
        if (!doc.exists()) return null
        return CreatorProfile(doc.id, requireNotNull(doc.getString("displayName")), requireNotNull(doc.getString("bio")))
            .also { require(validCreatorProfile(it)) }
    }

    override suspend fun loadIgnoredCreators(): Set<String> {
        val viewer = uid()
        val base = profiles.document(viewer).collection("blocks").orderBy(com.google.firebase.firestore.FieldPath.documentId())
        val result = linkedSetOf<String>()
        var last: DocumentSnapshot? = null
        while (true) {
            sameSession(viewer)
            val q = last?.let { base.startAfter(it) } ?: base
            val docs = q.limit(PAGE_SIZE).get(Source.SERVER).await().documents
            sameSession(viewer)
            result.addAll(docs.map { it.id })
            if (docs.size.toLong() < PAGE_SIZE) return result
            check(result.size < MAX_IGNORE_SCAN) { "Ignore list exceeds pilot scan limit" }
            last = docs.last()
        }
    }

    override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) {
        val viewer = uid()
        require(creatorId != viewer)
        val ref = profiles.document(viewer).collection("blocks").document(pathSegment(creatorId))
        db.runTransaction { tx ->
            val current = tx.get(ref).exists()
            if (ignored && !current) tx.set(ref, mapOf("createdAt" to FieldValue.serverTimestamp()))
            if (!ignored && current) tx.delete(ref)
        }.await()
        sameSession(viewer)
    }

    override suspend fun loadSocial(designId: String): DesignSocialState {
        val viewer = uid()
        val ref = designs.document(pathSegment(designId))
        val design = ref.get(Source.SERVER).await()
        require(design.getString("status") == "published")
        val starred = ref.collection("stars").document(viewer).get(Source.SERVER).await().exists()
        val comments = ref.collection("comments").orderBy("updatedAt", Query.Direction.DESCENDING)
            .limit(PAGE_SIZE).get(Source.SERVER).await().documents
        sameSession(viewer)
        val names = mutableMapOf<String, String>()
        val mapped = comments.map { comment ->
            sameSession(viewer)
            val name = names[comment.id] ?: (loadCreator(comment.id)?.displayName ?: comment.id).also { names[comment.id] = it }
            CommunityComment(comment.id, name, requireNotNull(comment.getString("text")))
        }
        sameSession(viewer)
        return DesignSocialState(designId, requireNotNull(design.getString("ownerUid")), viewer,
            checkedRating(design.getLong("rating")), starred, mapped)
    }

    override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
        val viewer = uid()
        val design = designs.document(pathSegment(designId))
        val star = design.collection("stars").document(viewer)
        db.runTransaction { tx ->
            val parent = tx.get(design)
            require(parent.getString("status") == "published" && parent.getString("ownerUid") != viewer)
            val current = tx.get(star).exists()
            if (current != starred) {
                if (starred) tx.set(star, mapOf("createdAt" to FieldValue.serverTimestamp()))
                else tx.delete(star)
                tx.update(design, "rating", FieldValue.increment(if (starred) 1L else -1L))
            }
        }.await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun saveComment(designId: String, text: String): DesignSocialState {
        val viewer = uid()
        val valid = requireNotNull(validComment(text))
        designs.document(pathSegment(designId)).collection("comments").document(viewer)
            .set(mapOf("text" to valid, "updatedAt" to FieldValue.serverTimestamp())).await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun deleteOwnComment(designId: String): DesignSocialState {
        val viewer = uid()
        designs.document(pathSegment(designId)).collection("comments").document(viewer).delete().await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun reportDesign(designId: String, reason: ReportReason, details: String) {
        val viewer = uid()
        require(details.length <= 280)
        designs.document(pathSegment(designId)).collection("reports").document(viewer)
            .set(mapOf("reason" to reason.name.lowercase(Locale.ROOT), "details" to details,
                "createdAt" to FieldValue.serverTimestamp())).await()
        sameSession(viewer)
    }

    override suspend fun reportComment(designId: String, authorId: String, reason: ReportReason, details: String) {
        val viewer = uid()
        require(authorId != viewer && reason != ReportReason.UNSAFE_DESIGN && details.length <= 280)
        designs.document(pathSegment(designId)).collection("commentReports").document(viewer)
            .set(mapOf("targetUid" to pathSegment(authorId), "reason" to reason.name.lowercase(Locale.ROOT),
                "details" to details, "createdAt" to FieldValue.serverTimestamp())).await()
        sameSession(viewer)
    }

    private fun DocumentSnapshot.galleryDesign(name: String) = GalleryDesign(
        id, requireNotNull(getString("ownerUid")), name, requireNotNull(getString("title")),
        requireNotNull(getString("description")), CommunityCategory.valueOf(
            requireNotNull(getString("category")).uppercase(Locale.ROOT)), checkedRating(getLong("rating")),
    )

    private companion object {
        const val PAGE_SIZE = 20L
        const val MAX_IGNORE_SCAN = 200
    }
}

internal fun pathSegment(value: String): String {
    require(value.isNotBlank() && '/' !in value && value != "." && value != ".." && value.length <= 256)
    return value
}

internal fun checkedRating(value: Long?): Int {
    require(value != null && value in 0..Int.MAX_VALUE.toLong())
    return value.toInt()
}
