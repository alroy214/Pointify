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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import java.util.Locale

/** Explicitly constructed after opt-in. Server reads only; no durable community cache. */
class FirestoreCommunityRepository internal constructor(
    app: FirebaseApp,
    environment: FirebaseEnvironment?,
    private val db: FirebaseFirestore,
    private val expertCatalogSource: ExpertPublicCatalogSource? = null,
    private val regularPublicationReceiptsEnabled: Boolean = false,
    private val regularFinalizer: ExpertRecipePublicationClient? = null,
    regularHideReceiptsEnabled: Boolean = false,
) : CommunityCatalogRepository, CommunitySocialRepository, CommunityReportsRepository, CommunityTransferRepository, OwnPublicationsRepository, CommunityProfileRepository {
    constructor(app: FirebaseApp, environment: FirebaseEnvironment, expertCatalogSource: ExpertPublicCatalogSource? = null) :
        this(app, environment, memoryFirestore(app, environment), expertCatalogSource)
    internal constructor(
        app: FirebaseApp,
        environment: FirebaseEnvironment,
        expertCatalogSource: ExpertPublicCatalogSource?,
        regularPublicationReceiptsEnabled: Boolean,
        regularFinalizer: ExpertRecipePublicationClient?,
        regularHideReceiptsEnabled: Boolean,
    ) : this(
        app,
        environment,
        memoryFirestore(app, environment),
        expertCatalogSource,
        regularPublicationReceiptsEnabled,
        regularFinalizer,
        regularHideReceiptsEnabled
    )

    private val useRegularHideReceipt = shouldUseRegularHideReceipt(
        isPreview = environment == FirebaseEnvironment.PREVIEW,
        publicationReceiptsEnabled = regularPublicationReceiptsEnabled,
        hideReceiptsEnabled = regularHideReceiptsEnabled
    )

    init {
        require(regularFinalizer == null || environment == FirebaseEnvironment.PREVIEW && regularPublicationReceiptsEnabled)
        if (environment == null) CommunityBuildIsolation.requireDemo(app, db)
        else {
            requireLiveApp(app, environment)
            requireLiveFirestore(db)
        }
    }
    private val auth = FirebaseAuth.getInstance(app)
    private val sessionUid = auth.currentUser?.uid
    private val sessionVerified = auth.currentUser?.isEmailVerified == true
    @Volatile private var closed = false
    private val displayNames = DisplayNameCache()
    private val regularBackground = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun closeSession() {
        closed = true
        regularBackground.cancel()
        displayNames.clear()
    }
    private val designs get() = db.collection("designs")
    private val profiles get() = db.collection("profiles")
    private fun viewer(): String? { sameSession(sessionUid); return sessionUid }
    private fun uid(): String = requireNotNull(viewer()) { "Authentication required" }
    private fun sameSession(expected: String?) {
        check(!closed && expected == sessionUid && auth.currentUser?.uid == expected) { "Community session changed" }
    }
    private class Cursor(
        val owner: FirestoreCommunityRepository,
        val uid: String?,
        val query: CatalogQuery,
        val last: DocumentSnapshot,
    ) : CatalogCursor

    private class ExpertCursor(
        val owner: FirestoreCommunityRepository,
        val uid: String?,
        val query: CatalogQuery,
        val token: String,
    ) : CatalogCursor

    override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
        catalogCall { loadPageInternal(query, cursor) }

    private suspend fun loadPageInternal(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
        val viewer = viewer()
        if (query.collection == CatalogCollection.EXPERT) {
            val source = expertCatalogSource ?: throw CommunityOperationException(CommunityFailure.ACCESS, IllegalStateException("Missing Expert feed"))
            val token = if (cursor == null) null else {
                require(cursor is ExpertCursor && cursor.owner === this && cursor.uid == viewer && cursor.query == query)
                cursor.token
            }
            val page = source.load(query, token)
            sameSession(viewer)
            require(page.designs.size <= PAGE_SIZE && page.designs.all { it.expertMime != null && !it.hasImage })
            val names = mutableMapOf<String, String>()
            val public = page.designs.map { design ->
                val creator = design.creatorId
                sameSession(viewer)
                val name = names[creator] ?: displayName(creator, viewer).also { names[creator] = it }
                design.copy(creatorName = name)
            }
            sameSession(viewer)
            return CatalogPage(public, page.next?.let { ExpertCursor(this, viewer, query, it) })
        }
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
            val name = names[creator] ?: displayName(creator, viewer).also { names[creator] = it }
            doc.galleryDesign(name)
        }
        sameSession(viewer)
        return CatalogPage(page, docs.lastOrNull()?.takeIf { docs.size.toLong() == PAGE_SIZE }?.let {
            Cursor(this, viewer, query, it)
        })
    }

    private suspend fun displayName(creatorId: String, viewer: String?): String {
        sameSession(viewer)
        if (!sessionVerified) return ""
        displayNames.get(creatorId)?.let { return it }
        val profile = try {
            loadCreator(creatorId)
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (e.code != com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
            null
        }
        sameSession(viewer)
        return publicHandle(profile?.handle).also { if (it.isNotBlank()) displayNames.put(creatorId,it) }
    }

    override suspend fun loadCreator(creatorId: String): CreatorProfile? {
        val viewer = viewer()
        val doc = profiles.document(pathSegment(creatorId)).get(Source.SERVER).await()
        sameSession(viewer)
        if (!doc.exists()) return null
        val handle = doc.getString("handle")?.takeIf(::validHandle)
        return CreatorProfile(doc.id, handle ?: "Creator", "", handle, doc.profileAvatar())
            .also { require(validCreatorProfile(it)) }
    }

    override suspend fun loadMyProfile(): ProfileDraft {
        val viewer = uid()
        val doc = profiles.document(viewer).get(Source.SERVER).await()
        sameSession(viewer)
        val handle = doc.getString("handle").orEmpty()
        if (validHandle(handle) && doc.getString("displayName") == handle) {
            return ProfileDraft(handle, handle, doc.profileAvatar())
        }
        // Bootstrap or migrate this account only. Retry known claim collisions,
        // not ambiguous transaction failures or permission errors.
        repeat(12) {
            val generated = generateCommunityHandle()
            writeGeneratedProfile(ProfileDraft(generated, generated), bootstrap = true)?.let { return it }
        }
        error("Unable to allocate a unique generated handle")
    }

    override suspend fun saveMyProfile(profile: ProfileDraft): ProfileDraft =
        requireNotNull(writeGeneratedProfile(profile, bootstrap = false)) { "Handle already taken" }

    private suspend fun writeGeneratedProfile(profile: ProfileDraft, bootstrap: Boolean): ProfileDraft? {
        val viewer = uid()
        require(validHandle(profile.handle))
        val ref = profiles.document(viewer)
        val saved = db.runTransaction<ProfileDraft?> { tx ->
            sameSession(viewer)
            val before = tx.get(ref)
            val previous = before.getString("handle")
            val existing = previous?.takeIf(::validHandle)
            val desired = if (bootstrap) {
                val handle = existing ?: profile.handle
                ProfileDraft(handle, handle, before.profileAvatar())
            } else profile.copy(name = profile.handle)
            if (bootstrap && existing != null && before.getString("displayName") == existing) {
                return@runTransaction desired
            }
            val claim = db.collection("handles").document(desired.handle)
            val target = tx.get(claim)
            if (target.exists() && target.getString("uid") != viewer) return@runTransaction null
            if (!previous.isNullOrEmpty() && previous != desired.handle) {
                tx.delete(db.collection("handles").document(previous))
            }
            if (!target.exists()) tx.set(claim, mapOf("uid" to viewer))
            val fields = mutableMapOf<String, Any?>(
                "displayName" to desired.handle, "handle" to desired.handle,
                "doodle" to desired.avatar.doodle,
                "avatarPointer" to desired.avatar.pointer?.wireMap(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            desired.avatar.backgroundIndex?.let { fields["backgroundIndex"] = it }
            tx.set(ref, fields)
            desired
        }.await()
        sameSession(viewer)
        if (saved != null) displayNames.clear()
        return saved
    }

    private fun CommunityPointer.wireMap() = mapOf(
        "shape" to shape, "fill" to fill, "outline" to outline, "size" to size,
        "stroke" to stroke, "opacity" to opacity, "x" to x, "y" to y,
    )

    private fun DocumentSnapshot.profileAvatar(): CommunityAvatar {
        val doodle = (getLong("doodle") ?: 0L).toInt()
        val raw = get("avatarPointer") as? Map<*, *>
        val background = getLong("backgroundIndex")?.also { require(it in 0L..7L) }?.toInt()
        return CommunityAvatar(doodle, raw?.let(::parsePointer), background)
    }

    override suspend fun loadIgnoredCreators(): Set<String> = catalogCall {
        sameSession(sessionUid)
        if (sessionVerified) loadIgnoredInternal() else emptySet()
    }

    override suspend fun isPublicCatalog(): Boolean = try {
        val viewer = viewer()
        val config = db.collection("config").document("community").get(Source.SERVER).await()
        sameSession(viewer)
        config.getBoolean("enabled") == true && config.getBoolean("publicReadEnabled") == true
    } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
        if (e.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) false else throw e
    }

    private suspend fun loadIgnoredInternal(): Set<String> {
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
            sameSession(viewer)
            val current = tx.get(ref).exists()
            if (ignored && !current) tx.set(ref, mapOf("createdAt" to FieldValue.serverTimestamp()))
            if (!ignored && current) tx.delete(ref)
        }.await()
        sameSession(viewer)
    }

    override suspend fun loadSocial(designId: String): DesignSocialState {
        val viewer = viewer()
        val ref = designs.document(pathSegment(designId))
        val design = ref.get(Source.SERVER).await()
        require(design.getString("status") == "published")
        val participant = viewer.takeIf { sessionVerified }
        val starred = participant != null &&
            ref.collection("stars").document(participant).get(Source.SERVER).await().exists()
        val base = DesignSocialState(designId, requireNotNull(design.getString("ownerUid")), participant,
            checkedRating(design.getLong("rating")), starred)
        sameSession(viewer)
        return if (participant == null) base else readReactions(ref, participant, base)
    }

    private suspend fun readReactions(
        ref: com.google.firebase.firestore.DocumentReference,
        viewer: String,
        base: DesignSocialState,
    ): DesignSocialState {
        // Older deployed pilot rules deny this new collection; retain star functionality.
        val reactions = try {
            ref.collection("reactions").limit(PAGE_SIZE).get(Source.SERVER).await().documents
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (e.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) return base
            throw e
        }
        sameSession(viewer)
        val own = ref.collection("reactions").document(viewer).get(Source.SERVER).await().getString("emoji")
        sameSession(viewer)
        val counts = reactions.mapNotNull { it.getString("emoji")?.takeIf(::validCommunityReaction) }
            .groupingBy { it }.eachCount()
        return base.copy(reaction = own?.takeIf(::validCommunityReaction),
            reactionCounts = counts, reactionsAvailable = true)
    }

    override suspend fun setReaction(designId: String, emoji: String?): DesignSocialState {
        val viewer = uid()
        require(emoji == null || validCommunityReaction(emoji))
        val ref = designs.document(pathSegment(designId)).collection("reactions").document(viewer)
        if (emoji == null) ref.delete().await()
        else ref.set(mapOf("emoji" to emoji, "updatedAt" to FieldValue.serverTimestamp())).await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
        val viewer = uid()
        val design = designs.document(pathSegment(designId))
        val star = design.collection("stars").document(viewer)
        db.runTransaction { tx ->
            sameSession(viewer)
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
        sameSession(viewer)
        error("Free-text comments are disabled")
    }

    override suspend fun deleteOwnComment(designId: String): DesignSocialState {
        val viewer = uid()
        designs.document(pathSegment(designId)).collection("comments").document(viewer).delete().await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun reportDesign(designId: String, reason: ReportReason, details: String) {
        val viewer = uid()
        require(details.isEmpty())
        designs.document(pathSegment(designId)).collection("reports").document(viewer)
            .set(mapOf("reason" to reason.name.lowercase(Locale.ROOT), "details" to details,
                "createdAt" to FieldValue.serverTimestamp())).await()
        sameSession(viewer)
    }

    override suspend fun reportComment(designId: String, authorId: String, reason: ReportReason, details: String) {
        sameSession(uid())
        error("Comment reports are disabled")
    }

    override suspend fun createDraft(slot: Int, request: PublicationRequest, payload: CommunityDesignPayload): String {
        require(!payload.hasCustomImage && payload.expertMedia == null) {
            "Expert media requires the trusted publication gateway"
        }
        val viewer = uid()
        require(slot in 1..10)
        require(request.sourceId.isNotBlank())
        loadMyProfile()
        sameSession(viewer)
        val id = viewer + "_" + slot
        val ref = designs.document(pathSegment(id))
        val p = payload.pointer
        val data = mapOf(
            "ownerUid" to viewer, "slot" to slot.toString(), "title" to publicDesignTitle(slot),
            "description" to "", "category" to request.category.name.lowercase(Locale.ROOT),
            "version" to 1, "pointer" to mapOf("shape" to p.shape, "fill" to p.fill, "outline" to p.outline,
                "size" to p.size, "stroke" to p.stroke, "opacity" to p.opacity, "x" to p.x, "y" to p.y),
            "hasImage" to false, "status" to "draft", "rating" to 0,
            "createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp(),
        )
        // Use a create-only semantic via server rules: an existing draft may never be silently overwritten.
        db.runTransaction { tx ->
            sameSession(viewer)
            check(!tx.get(ref).exists()) { "Design slot already occupied" }
            tx.set(ref, data)
        }.await()
        sameSession(viewer)
        return id
    }

    override suspend fun uploadDraftIcon(id: String, image: ByteArray) {
        throw UnsupportedOperationException("Community publications are vector-only")
    }

    override suspend fun publishDraft(id: String) {
        val viewer = uid()
        if (regularPublicationReceiptsEnabled) {
            val submit = if (regularFinalizer == null) null else ::tryFinalizeRegular
            commitRegularWithFinalization(regularBackground, viewer, submit) { publishDraftWithReceipt(id, viewer) }
        } else {
            designs.document(pathSegment(id)).update(
                mapOf("status" to "published", "updatedAt" to FieldValue.serverTimestamp())
            ).await()
        }
        sameSession(viewer)
    }

    private suspend fun tryFinalizeRegular(
        publication: CommittedRegularPublication,
        owner: String,
    ): RegularFinalizationResult {
        sameSession(owner)
        check(auth.currentUser?.isEmailVerified == true)
        return checkNotNull(regularFinalizer).finalizeRegular(publication, owner)
    }

    private suspend fun publishDraftWithReceipt(id: String, viewer: String): CommittedRegularPublication {
        val marker = designs.document(pathSegment(id))
        val head = db.collection("regularGalleryHeads").document(marker.id)
        val operationId = newRegularPublicationOperationId()
        val receipt = db.collection("regularGalleryOperations").document(operationId)
        val committedSlot = db.runTransaction { tx ->
            sameSession(viewer)
            check(sessionVerified) { "Verified account required" }
            val before = tx.get(marker)
            val slot = requireNotNull(before.getString("slot"))
            check(before.getString("ownerUid") == viewer && id == "${viewer}_$slot")
            val slotNumber = requireNotNull(slot.toIntOrNull())
            check(slotNumber in 1..10 && slot == slotNumber.toString())
            check(before.getLong("version") == 1L && before.getBoolean("hasImage") == false)
            check(before.getString("status") == "draft" && !before.contains("publishedAt"))
            val writes = regularFirstPublicationWrites(
                marker.id,
                operationId,
                FieldValue.serverTimestamp()
            )
            tx.update(marker, writes.marker)
            tx.set(head, writes.head)
            tx.set(receipt, writes.receipt)
            slotNumber
        }.await()
        return CommittedRegularPublication(checkNotNull(committedSlot), operationId)
    }

    override suspend fun loadOwnPublications(): List<OwnPublication> {
        val viewer = uid()
        try {
            val docs = designs.whereEqualTo("ownerUid",viewer)
                .orderBy("createdAt",Query.Direction.DESCENDING).limit(10L).get(Source.SERVER).await().documents
            sameSession(viewer)
            return docs.map { doc ->
                require(doc.getString("ownerUid") == viewer)
                val slot = requireNotNull(doc.getString("slot")).toInt()
                require(doc.id == viewer + "_" + slot)
                OwnPublication(doc.id,slot,publicDesignTitle(slot),
                    PublicationStatus.valueOf(requireNotNull(doc.getString("status")).uppercase(Locale.ROOT)))
            }
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            throw CommunityOperationException(when(e.code) {
                com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE,
                com.google.firebase.firestore.FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> CommunityFailure.CONNECTION
                com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED,
                com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAUTHENTICATED -> CommunityFailure.ACCESS
                com.google.firebase.firestore.FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> CommunityFailure.CAPACITY
                else -> CommunityFailure.UNKNOWN
            },e)
        }
    }

    override suspend fun hideOwnDesign(id: String) {
        val viewer = uid()
        val marker = designs.document(pathSegment(id))
        if (useRegularHideReceipt) {
            hideOwnDesignWithReceipt(marker.id, viewer)
        } else {
            marker.update(mapOf("status" to "hidden", "updatedAt" to FieldValue.serverTimestamp())).await()
        }
        sameSession(viewer)
    }

    private suspend fun hideOwnDesignWithReceipt(id: String, viewer: String) {
        val marker = designs.document(id)
        val head = db.collection("regularGalleryHeads").document(id)
        db.runTransaction { tx ->
            sameSession(viewer)
            check(sessionVerified) { "Verified account required" }
            val before = tx.get(marker)
            val slot = requireNotNull(before.getString("slot"))
            val number = requireNotNull(slot.toIntOrNull())
            check(number in 1..10 && slot == number.toString())
            check(before.getString("ownerUid") == viewer && id == "${viewer}_$slot")
            check(before.getLong("version") == 1L && before.getBoolean("hasImage") == false)
            check(before.getString("status") == "published")
            val publishedAt = requireNotNull(before.getTimestamp("publishedAt"))
            check(before.getTimestamp("updatedAt") == publishedAt)
            val publication = tx.get(head)
            val operationId = requireNotNull(publication.getString("operationId"))
            check(publication.getLong("schema") == 1L && publication.getTimestamp("committedAt") == publishedAt)
            val writes = regularHidePublicationWrites(id, operationId, publishedAt, FieldValue.serverTimestamp())
            tx.update(marker, writes.marker)
            tx.set(db.collection("regularGalleryHideOperations").document(operationId), writes.receipt)
        }.await()
    }

    override suspend fun downloadPublished(id: String): DownloadedDesign {
        val viewer = viewer()
        val ref = designs.document(pathSegment(id))
        val doc = ref.get(Source.SERVER).await()
        require(doc.getString("status") == "published" && doc.getLong("version") == 1L)
        val pointer = doc.communityPointer()
        val image = if (requireNotNull(doc.getBoolean("hasImage"))) {
            sameSession(viewer)
            requireNotNull(ref.collection("payload").document("icon").get(Source.SERVER).await().getBlob("png")).toBytes()
        } else null
        image?.let { withContext(Dispatchers.Default) { CommunityPng.validateDecoded(it) } }
        sameSession(viewer)
        require(ref.get(Source.SERVER).await().getString("status") == "published")
        sameSession(viewer)
        return DownloadedDesign(id, publicDesignTitle(requireNotNull(doc.getString("slot")).toInt()),
            requireNotNull(doc.getString("ownerUid")), CommunityDesignPayload(pointer, image))
    }

    override suspend fun downloadPublishedExpert(id: String): DownloadedDesign = catalogCall {
        if (expertCatalogSource is SparkExpertBoard) return@catalogCall expertCatalogSource.open(id)
        if (expertCatalogSource is LayeredExpertCatalog) {
            expertCatalogSource.openPreset(id)?.let { return@catalogCall it }
        }
        check(expertCatalogSource != null)
        val viewer = viewer()
        val ref = db.collection("expertPublications").document(pathSegment(id))
        val doc = ref.get(Source.SERVER).await()
        require(doc.getString("status") == "published" && doc.getLong("version") == 1L)
        require(doc.getBoolean("hasImage") == false)
        val owner = requireNotNull(doc.getString("ownerUid"))
        val pointer = doc.communityPointer()
        sameSession(viewer)
        val media = ref.collection("media").document("current").get(Source.SERVER).await().safeExpertMedia()
        val current = ref.get(Source.SERVER).await()
        require(current.getString("status") == "published" && current.getLong("version") == 1L)
        require(current.getString("ownerUid") == owner && current.communityPointer() == pointer)
        require(current.getBoolean("hasImage") == false && current.getString("mime") == media.mime)
        sameSession(viewer)
        val title = if (media.mime == "image/gif") "Expert GIF" else "Expert PNG"
        DownloadedDesign(id, title, owner, CommunityDesignPayload(pointer, null, media))
    }

    private fun DocumentSnapshot.galleryDesign(name: String) = GalleryDesign(
        id, requireNotNull(getString("ownerUid")), name, publicDesignTitle(requireNotNull(getString("slot")).toInt()),
        "", CommunityCategory.valueOf(
            requireNotNull(getString("category")).uppercase(Locale.ROOT)), checkedRating(getLong("rating")),
        communityPointer(), requireNotNull(getBoolean("hasImage")),
    )

    private fun DocumentSnapshot.communityPointer(): CommunityPointer {
        return parsePointer(requireNotNull(get("pointer") as? Map<*, *>))
    }

    private fun parsePointer(raw: Map<*, *>): CommunityPointer {
        fun number(key: String) = requireNotNull(raw[key] as? Number).toDouble()
        fun color(key: String): Int {
            val value = requireNotNull(raw[key] as? Long)
            require(value in -16777216L..-1L)
            return value.toInt()
        }
        require(raw.keys == setOf("shape","fill","outline","size","stroke","opacity","x","y"))
        return CommunityPointer(requireNotNull(raw["shape"] as? String), color("fill"), color("outline"),
            number("size"), number("stroke"), number("opacity"), number("x"), number("y"))
    }

    private suspend fun <T> catalogCall(block: suspend () -> T): T = try {
        block()
    } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
        throw CommunityOperationException(when (e.code) {
            com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE,
            com.google.firebase.firestore.FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> CommunityFailure.CONNECTION
            com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED,
            com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAUTHENTICATED -> CommunityFailure.ACCESS
            com.google.firebase.firestore.FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> CommunityFailure.CAPACITY
            else -> CommunityFailure.UNKNOWN
        }, e)
    }

    companion object {
        private val configured = java.util.WeakHashMap<FirebaseFirestore, Boolean>()
        @Synchronized private fun memoryFirestore(app: FirebaseApp, environment: FirebaseEnvironment): FirebaseFirestore {
            requireLiveApp(app, environment)
            val instance = FirebaseFirestore.getInstance(app)
            requireLiveFirestore(instance)
            if (configured[instance] != true) {
                instance.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
                configured[instance] = true
            }
            return instance
        }
        private const val PAGE_SIZE = 20L
        private const val MAX_IGNORE_SCAN = 200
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
