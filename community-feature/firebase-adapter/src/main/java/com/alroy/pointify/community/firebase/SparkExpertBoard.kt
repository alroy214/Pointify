package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogCollection
import com.alroy.pointify.community.CatalogOrder
import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await

/** Spark-only public board. Exact GETs only, no uploads and no paid service. */
internal class SparkExpertBoard(
    private val database: FirebaseFirestore,
    private val currentViewer: () -> String?,
) : ExpertPublicCatalogSource {
    private val board get() = database.collection("expertPresetBoard")
    private val registry get() = database.collection("expertPresetRegistry")
    private val entitlements get() = database.collection("expertPresetEntitlements")

    override suspend fun load(query: CatalogQuery, cursor: String?): ExpertPublicCatalogPage = coroutineScope {
        require(query.collection == CatalogCollection.EXPERT && query.order == CatalogOrder.NEWEST)
        require(cursor == null)
        if (query.category != null && query.category != CommunityCategory.OTHER) {
            return@coroutineScope ExpertPublicCatalogPage(emptyList(), null)
        }
        val captured = currentViewer()
        val placements = SLOTS.chunked(4).flatMap { slots ->
            slots.map { slot ->
                async { publicReference(slot) }
            }.awaitAll().filterNotNull()
        }
        val mimeByAsset = mutableMapOf<String, String?>()
        val result = placements.sortedByDescending { it.updatedAtMillis }.mapNotNull { row ->
            val mime = if (mimeByAsset.containsKey(row.assetId)) mimeByAsset[row.assetId] else {
                approvedMime(row.assetId).also { mimeByAsset[row.assetId] = it }
            }
            mime?.let {
                GalleryDesign(
                    row.slot, row.owner, "", title(it), "", CommunityCategory.OTHER, 0,
                    expertMime = it,
                )
            }
        }
        check(currentViewer() == captured)
        ExpertPublicCatalogPage(result, null)
    }

    suspend fun open(slot: String): DownloadedDesign {
        val captured = currentViewer()
        val row = checkNotNull(publicReference(slot)) { "Expert post is unavailable" }
        val mime = checkNotNull(approvedMime(row.assetId)) { "Expert media is unavailable" }
        val media = registry.document(row.assetId).collection("payload").document("current")
            .get(Source.SERVER).await().safeSparkPresetMedia()
        require(media.sha256 == row.assetId && media.mime == mime)
        // A hide, entitlement change or replacement that happens while the file loads invalidates the preview.
        check(publicReference(slot) == row && currentViewer() == captured)
        val pointer = CommunityPointer("Arrow", -1, -16777216, 32.0, 1.5, 1.0, media.hotspotX, media.hotspotY)
        return DownloadedDesign(
            slot, title(mime), row.owner, CommunityDesignPayload(pointer, null, media),
        )
    }

    suspend fun entitledSlot(): String? {
        val owner = currentViewer() ?: return null
        val entitlement = maybePublic { entitlements.document(pathSegment(owner)).get(Source.SERVER).await() }
        check(currentViewer() == owner)
        return entitlement?.takeIf { it.getBoolean("enabled") == true }?.getString("slot")
            ?.takeIf { it in SLOTS }
    }

    suspend fun curatedAsset(assetId: String): CommunityDesignPayload? {
        val owner = currentViewer() ?: return null
        if (entitledSlot() == null) return null
        val mime = approvedMime(assetId) ?: return null
        val media = registry.document(assetId).collection("payload").document("current")
            .get(Source.SERVER).await().safeSparkPresetMedia()
        require(media.sha256 == assetId && media.mime == mime)
        check(currentViewer() == owner)
        val pointer = CommunityPointer("Arrow", -1, -16777216, 32.0, 1.5, 1.0, media.hotspotX, media.hotspotY)
        return CommunityDesignPayload(pointer, null, media)
    }

    suspend fun publishReviewedReference(assetId: String, expectedSlot: Int): String {
        val owner = requireNotNull(currentViewer()) { "Verified account required" }
        require(ASSET_ID.matches(assetId))
        val entitlement = entitlements.document(pathSegment(owner)).get(Source.SERVER).await()
        require(entitlement.exists() && entitlement.getBoolean("enabled") == true)
        val slot = requireNotNull(entitlement.getString("slot"))
        require(slot in SLOTS && slot.drop(1).toInt() == expectedSlot)
        require(approvedMime(assetId) == "image/png")
        check(currentViewer() == owner)
        // Security Rules recheck the canonical preset, entitlement, account hold, and cooldown atomically.
        // Only a content address is sent, never the raster or user-provided metadata.
        board.document(slot).set(
            mapOf(
                "ownerUid" to owner,
                "assetId" to assetId,
                "status" to "published",
                "updatedAt" to FieldValue.serverTimestamp(),
            ),
        ).await()
        check(currentViewer() == owner)
        return slot
    }

    suspend fun retract(slot: String) {
        val owner = requireNotNull(currentViewer()) { "Verified account required" }
        require(slot in SLOTS)
        // Rules confirm ownership even when the entitlement was revoked and the row cannot be read.
        board.document(slot).update(
            mapOf("status" to "hidden", "updatedAt" to FieldValue.serverTimestamp()),
        ).await()
        check(currentViewer() == owner)
    }

    private suspend fun publicReference(slot: String): Reference? {
        require(slot in SLOTS)
        return maybePublic { board.document(slot).get(Source.SERVER).await() }?.let { doc ->
            if (doc.getString("status") != "published") return@let null
            val owner = pathSegment(requireNotNull(doc.getString("ownerUid")))
            val digest = requireNotNull(doc.getString("assetId"))
            require(ASSET_ID.matches(digest))
            Reference(slot, owner, digest, requireNotNull(doc.getTimestamp("updatedAt")).toDate().time)
        }
    }

    private suspend fun approvedMime(assetId: String): String? {
        require(ASSET_ID.matches(assetId))
        return maybePublic { registry.document(assetId).get(Source.SERVER).await() }?.let { doc ->
            if (doc.getBoolean("approved") != true) return@let null
            doc.getString("mime")?.takeIf { it in setOf("image/png", "image/gif") }
        }
    }

    private suspend fun maybePublic(read: suspend () -> DocumentSnapshot): DocumentSnapshot? = try {
        read().takeIf { it.exists() }
    } catch (error: FirebaseFirestoreException) {
        if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) null else throw error
    }

    private data class Reference(val slot: String, val owner: String, val assetId: String, val updatedAtMillis: Long)

    companion object {
        private val SLOTS = (1..10).map { "b" + it.toString().padStart(2, '0') }
        private val ASSET_ID = Regex("[0-9a-f]{64}")
        private fun title(mime: String) = if (mime == "image/gif") "Expert GIF" else "Expert PNG"
    }
}
