package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.*
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Explicitly constructed after opt-in. Server reads only; no durable community cache. */
class FirestoreCommunityRepository internal constructor(
    app: FirebaseApp,
    environment: FirebaseEnvironment?,
    private val db: FirebaseFirestore,
    private val expertCatalogSource: ExpertPublicCatalogSource? = null,
    private val regularFinalizer: ExpertRecipePublicationClient? = null,
    private val regularHandoff: RegularPublicationHandoff? = null,
    private val ownerExpertCatalog: CanonicalExpertPublication? = null,
    private val nativeOwnerExpertCatalog: ExpertRecipePublicationClient? = null,
    private val publicExpertAvatarEnabled: Boolean = false,
    private val enableReportReceipt: Boolean = false,
) : CommunityCatalogRepository, CommunitySocialRepository, CommunityReportsRepository, CommunityTransferRepository, OwnPublicationsRepository, CommunityProfileRepository {
    constructor(app: FirebaseApp, environment: FirebaseEnvironment, expertCatalogSource: ExpertPublicCatalogSource? = null) :
        this(app, environment, CommunityFirebaseBootstrap.memoryFirestore(app, environment), expertCatalogSource)
    internal constructor(
        app: FirebaseApp,
        environment: FirebaseEnvironment,
        expertCatalogSource: ExpertPublicCatalogSource?,
        regularFinalizer: ExpertRecipePublicationClient,
        regularHandoff: RegularPublicationHandoff? = null,
    ) : this(
        app, environment, CommunityFirebaseBootstrap.memoryFirestore(app, environment),
        expertCatalogSource, regularFinalizer, regularHandoff,
    )

    init {
        require(regularFinalizer == null || environment == FirebaseEnvironment.PREVIEW)
        require(!enableReportReceipt || environment == FirebaseEnvironment.PREVIEW)
        require(regularHandoff == null || regularFinalizer != null)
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

    private class OwnerExpertSourcesCursor(
        val source: FirestoreCommunityRepository,
        val uid: String,
        val durable: String?,
        val nativeRecipe: String?,
    ) : CatalogCursor

    override val supportsOwnerExpertCatalog: Boolean
        get() = sessionVerified && ownerExpertCatalog != null && nativeOwnerExpertCatalog != null

    override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage = catalogCall {
        val account = uid()
        require(supportsOwnerExpertCatalog && owner == account && auth.currentUser?.isEmailVerified == true)
        val previous = cursor?.let {
            require(it is OwnerExpertSourcesCursor && it.source === this && it.uid == account)
            it
        }
        val durable = if (previous == null || previous.durable != null) {
            checkNotNull(ownerExpertCatalog).myCatalog(account, previous?.durable)
        } else null
        sameSession(account)
        val native = if (previous == null || previous.nativeRecipe != null) {
            checkNotNull(nativeOwnerExpertCatalog).myCatalog(account, previous?.nativeRecipe, includeCredit = publicExpertAvatarEnabled)
        } else null
        sameSession(account)
        val name = displayName(account, account)
        sameSession(account)
        require(auth.currentUser?.isEmailVerified == true)
        val nativeItems = native?.items.orEmpty().map { item ->
            val title = item.publicTitle ?: if (item.mime == "image/gif") "Expert GIF" else "Expert PNG"
            GalleryDesign(item.id, account, name, title, "", CommunityCategory.OTHER, 0,
                expertMime = item.mime, nativeExpertDigest = item.digest)
        }
        val items = durable?.designs.orEmpty().map { it.copy(creatorName = name) } + nativeItems
        val next = if (durable?.next != null || native?.next != null) {
            OwnerExpertSourcesCursor(this, account, durable?.next, native?.next)
        } else null
        CatalogPage(items.distinctBy { it.id }, next)
    }

    override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
        catalogCall { loadPageInternal(query, cursor) }

    private suspend fun loadPageInternal(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
        val viewer = viewer()
        val author = query.creatorId?.let(::pathSegment)
        require(author == null || (query.collection == CatalogCollection.DESIGNS &&
            query.category == null && query.order == CatalogOrder.NEWEST))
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
        if (author != null) q = q.whereEqualTo("ownerUid", author)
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
            if (author != null) require(creator == author && doc.getString("status") == "published")
            sameSession(viewer)
            val name = names[creator] ?: displayName(creator, viewer).also { names[creator] = it }
            doc.galleryDesign(name)
        }
        sameSession(viewer)
        return CatalogPage(page, docs.lastOrNull()?.takeIf { docs.size.toLong() == PAGE_SIZE }?.let {
            Cursor(this, viewer, query, it)
        })
    }

    override val supportsPublicExpertAvatar: Boolean
        get() = publicExpertAvatarEnabled && supportsOwnerExpertCatalog

    override suspend fun loadExpertAvatarPage(cursor: CatalogCursor?): CatalogPage {
        check(supportsPublicExpertAvatar)
        return loadOwnerExpertPage(uid(), cursor)
    }

    override suspend fun reviewExpertAvatar(design: GalleryDesign): PublicExpertAvatarReview {
        val owner = uid()
        require(supportsPublicExpertAvatar && design.creatorId == owner && design.expertMime == "image/png" && !design.hasImage)
        val client = checkNotNull(nativeOwnerExpertCatalog)
        val digest = design.nativeExpertDigest
        val locator = if (digest != null) design.id else design.id.removePrefix("${owner}_").also {
            require(design.id == "${owner}_$it" && it.matches(Regex("10|[1-9]")))
        }
        val bytes = if (digest != null) client.guestCatalogMedia(locator, "image/png", digest)
            else client.reviewDurableAvatar(owner, locator)
        sameSession(owner)
        val image = withContext(Dispatchers.Default) { PublicExpertAvatarImage(bytes) }
        sameSession(owner)
        return PublicExpertAvatarReview(if (digest != null) "native" else "durable", locator, image)
    }

    override suspend fun updateExpertAvatar(review: PublicExpertAvatarReview?) {
        val owner = uid()
        check(supportsPublicExpertAvatar)
        checkNotNull(nativeOwnerExpertCatalog).selectPublicAvatar(owner, review)
        sameSession(owner)
    }

    private suspend fun remoteAvatar(handle: String?, viewer: String?): PublicExpertAvatarImage? {
        if (!publicExpertAvatarEnabled || handle == null || !validHandle(handle)) return null
        val client = nativeOwnerExpertCatalog ?: return null
        val image = try {
            val bytes = client.publicAvatar(handle)
            withContext(Dispatchers.Default) { PublicExpertAvatarImage(bytes) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null // Ordinary profile avatar is still the truthful fallback.
        }
        sameSession(viewer)
        return image
    }

    private suspend fun displayName(creatorId: String, viewer: String?): String {
        sameSession(viewer)
        if (!sessionVerified) return ""
        displayNames.get(creatorId)?.let { return it }
        val profile = try {
            profiles.document(pathSegment(creatorId)).get(Source.SERVER).await().getString("handle")
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (e.code != com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
            null
        }
        sameSession(viewer)
        return publicHandle(profile).also { if (it.isNotBlank()) displayNames.put(creatorId,it) }
    }

    override suspend fun loadCreator(creatorId: String): CreatorProfile? {
        val viewer = viewer()
        val doc = profiles.document(pathSegment(creatorId)).get(Source.SERVER).await()
        sameSession(viewer)
        if (!doc.exists()) return null
        val handle = doc.getString("handle")?.takeIf(::validHandle)
        return CreatorProfile(doc.id, handle ?: "Creator", "", handle,
            doc.profileAvatar().copy(publicExpert = remoteAvatar(handle, viewer)))
            .also { require(validCreatorProfile(it)) }
    }

    override suspend fun loadMyProfile(): ProfileDraft {
        val viewer = uid()
        val doc = profiles.document(viewer).get(Source.SERVER).await()
        sameSession(viewer)
        val handle = doc.getString("handle").orEmpty()
        if (validHandle(handle) && doc.getString("displayName") == handle) {
            return ProfileDraft(handle, handle, doc.profileAvatar().copy(publicExpert = remoteAvatar(handle, viewer)))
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
        val base = loadStar(designId)
        val participant = base.viewerId ?: return base
        return readReactions(designs.document(pathSegment(designId)), participant, base)
    }

    override suspend fun loadStar(designId: String): DesignSocialState {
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
        return base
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
        else ref.set(mapOf(
            "actorUid" to viewer, "emoji" to emoji, "updatedAt" to FieldValue.serverTimestamp(),
        )).await()
        sameSession(viewer)
        return loadSocial(designId)
    }

    override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
        val viewer = uid()
        val design = designs.document(pathSegment(designId))
        val star = design.collection("stars").document(viewer)
        val committed = db.runTransaction { tx ->
            sameSession(viewer)
            val parent = tx.get(design)
            require(parent.getString("status") == "published")
            val current = tx.get(star).exists()
            val change = starWriteChange(
                designId, requireNotNull(parent.getString("ownerUid")), viewer,
                checkedRating(parent.getLong("rating")), current, starred,
            )
            if (change.delta != 0L) {
                if (starred) {
                    tx.set(star, mapOf("actorUid" to viewer, "createdAt" to FieldValue.serverTimestamp()))
                } else tx.delete(star)
                tx.update(design, "rating", FieldValue.increment(change.delta))
            }
            change.result
        }.await()
        sameSession(viewer)
        // The successful transaction is the authority. A later read cannot undo this result.
        return committed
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

    override val usesReportReceipt: Boolean get() = enableReportReceipt

    override suspend fun submitDesignReport(
        designId: String,
        reason: ReportReason,
        action: ReportAction
    ): ReportReceipt {
        if (!enableReportReceipt) {
            require(action == ReportAction.SUBMIT)
            reportDesign(designId, reason, "")
            return ReportReceipt.COMPLETED
        }
        val viewer = uid()
        val user = requireNotNull(auth.currentUser)
        require(sessionVerified)
        return pinnedReportReceipt(
            viewer = viewer,
            capturedUid = user.uid,
            capturedVerified = user.isEmailVerified,
            verifySession = {
                sameSession(viewer)
                val current = requireNotNull(auth.currentUser)
                require(current.uid == viewer && current.isEmailVerified)
            },
            readToken = { requireNotNull(user.getIdToken(false).await().token) },
            post = { token -> PreviewReportClient().submit(token, designId, reason, action) },
        )
    }

    override suspend fun reportDesign(designId: String, reason: ReportReason, details: String) {
        val viewer = uid()
        require(details.isEmpty())
        if (enableReportReceipt) {
            val receipt = submitDesignReport(designId, reason, ReportAction.SUBMIT)
            check(receipt == ReportReceipt.COMPLETED)
            return
        }
        designs.document(pathSegment(designId)).collection("reports").document(viewer)
            .set(mapOf("actorUid" to viewer, "reason" to reason.name.lowercase(Locale.ROOT), "details" to details,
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
        if (regularFinalizer != null) {
            publishReviewedDraft(id)
        } else {
            val viewer = uid()
            designs.document(pathSegment(id)).update(firstVectorPublication()).await()
            sameSession(viewer)
        }
    }

    override suspend fun publishDraftWithIncarnation(
        id: String, expected: CommunityPointer,
    ): String = publishReviewedDraft(id, expected = expected)

    private suspend fun publishReviewedDraft(
        id: String,
        expected: CommunityPointer? = null,
        revision: String? = null,
    ): String {
        val viewer = uid()
        val marker = designs.document(pathSegment(id))
        val pending = regularHandoff?.let { handoff ->
            val reviewed = marker.get(Source.SERVER).await()
            sameSession(viewer)
            check(isFirstRegularPublicationDraft(
                reviewed.id, viewer, reviewed.getString("ownerUid"), reviewed.getString("slot"),
                reviewed.getLong("version"), reviewed.getBoolean("hasImage"), reviewed.getString("status"),
                reviewed.contains("publishedAt"),
            ))
            check(revision == null || draftPublishRevision(reviewed) == revision)
            check(expected == null || reviewed.communityPointer() == expected)
            val slot = checkNotNull(reviewed.getString("slot")?.toIntOrNull())
            handoff.remember(viewer, slot, checkNotNull(publicationIncarnation(reviewed)))
        }
        val operationId = pending?.nonce ?: regularFinalizer?.let { newRegularPublicationOperationId() }
        val (incarnation, slotNumber) = db.runTransaction { transaction ->
            sameSession(viewer)
            val draft = transaction.get(marker)
            val slot = checkNotNull(draft.getString("slot"))
            val number = checkNotNull(slot.toIntOrNull())
            check(number in 1..10 && slot == number.toString())
            check(draft.id == viewer + "_" + slot && draft.getString("ownerUid") == viewer)
            val currentRevision = checkNotNull(draftPublishRevision(draft))
            check(revision == null || revision == currentRevision)
            check(expected == null || draft.communityPointer() == expected)
            val created = checkNotNull(publicationIncarnation(draft))
            if (operationId == null) {
                transaction.update(marker, firstVectorPublication())
            } else {
                check(sessionVerified && auth.currentUser?.isEmailVerified == true)
                check(isFirstRegularPublicationDraft(
                    draft.id, viewer, draft.getString("ownerUid"), slot, draft.getLong("version"),
                    draft.getBoolean("hasImage"), draft.getString("status"), draft.contains("publishedAt"),
                ))
                if (pending != null) check(pending.slot == number && pending.incarnation == created)
                val writes = regularFirstPublicationWrites(
                    marker.id, operationId, FieldValue.serverTimestamp(),
                )
                transaction.update(marker, writes.marker)
                val head = db.collection("regularGalleryHeads").document(marker.id)
                transaction.set(head, writes.head)
                transaction.set(
                    db.collection("regularGalleryOperations").document(operationId),
                    writes.receipt,
                )
            }
            created to number
        }.await()
        sameSession(viewer)
        val finalize = regularFinalizer
        if (pending != null) {
            regularHandoff?.wakeAfterCommit(viewer, pending)
        } else if (operationId != null && finalize != null) {
            val committed = CommittedRegularPublication(slotNumber, operationId)
            regularBackground.launch {
                finalizeRegularAfterCommit(
                    committed, viewer,
                    submit = { publication, owner ->
                        sameSession(owner)
                        finalize.finalizeRegular(publication, owner)
                    },
                )
            }
        }
        return incarnation
    }

    // Used only on the first draft-to-public transition. Restore keeps the original values.
    private fun firstVectorPublication() = mapOf(
        "status" to "published",
        "updatedAt" to FieldValue.serverTimestamp(),
        "publishedAt" to FieldValue.serverTimestamp(),
    )

    private fun publicationIncarnation(doc: com.google.firebase.firestore.DocumentSnapshot): String? =
        doc.getTimestamp("createdAt")?.let { "${it.seconds}:${it.nanoseconds}" }

    override suspend fun loadOwnPublications(): List<OwnPublication> {
        val viewer = uid()
        val generation = auth.currentUser?.metadata?.creationTimestamp?.takeIf { it > 0 }
        try {
            val docs = designs.whereEqualTo("ownerUid",viewer)
                .orderBy("createdAt",Query.Direction.DESCENDING).limit(10L).get(Source.SERVER).await().documents
            sameSession(viewer)
            return docs.map { doc ->
                require(doc.getString("ownerUid") == viewer)
                val slot = requireNotNull(doc.getString("slot")).toInt()
                require(doc.id == viewer + "_" + slot)
                val thumbnail = ownVectorThumbnail({ doc.getBoolean("hasImage") }) { doc.communityPointer() }
                OwnPublication(
                    doc.id, slot, publicDesignTitle(slot),
                    when (val status = requireNotNull(doc.getString("status"))) {
                        "account_hidden" -> PublicationStatus.HIDDEN
                        else -> PublicationStatus.valueOf(status.uppercase(Locale.ROOT))
                    },
                    thumbnail = thumbnail,
                    canRestore = manualHidePrior(doc, generation) != null,
                    draftPublishRevision = if (thumbnail != null) draftPublishRevision(doc) else null,
                    incarnation = publicationIncarnation(doc),
                    sourceRevision = doc.getTimestamp("updatedAt")?.let {
                        java.time.Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong()).toString()
                    },
                )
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

    // Existing owned draft → published transition, only after an explicit detail action.
    override suspend fun publishOwnDraft(id: String, revision: String) {
        publishReviewedDraft(id, revision = revision)
    }

    private fun draftPublishRevision(doc: com.google.firebase.firestore.DocumentSnapshot): String? {
        if (doc.getString("status") != "draft" || doc.getBoolean("hasImage") != false ||
            doc.getLong("version") != 1L || doc.get("ownerManualHide") != null
        ) return null
        val created = doc.getTimestamp("createdAt") ?: return null
        val updated = doc.getTimestamp("updatedAt") ?: return null
        return "${created.seconds}:${created.nanoseconds}:${updated.seconds}:${updated.nanoseconds}"
    }

    override suspend fun hideOwnDesign(id: String) = changeOwnDesignVisibility(id, restore = false)

    override suspend fun restoreOwnDesign(id: String) = changeOwnDesignVisibility(id, restore = true)

    override suspend fun hideNewPublication(id: String, incarnation: String, generationMs: Long): Boolean {
        require(generationMs > 0)
        changeOwnDesignVisibility(
            id, restore = false, expectedIncarnation = incarnation, expectedGeneration = generationMs,
        )
        return true
    }

    override suspend fun changeExactLocalVisibility(
        id: String, incarnation: String, generationMs: Long, revision: String, restore: Boolean,
    ) {
        require(generationMs > 0)
        changeOwnDesignVisibility(id, restore, incarnation, generationMs, revision)
    }

    private suspend fun changeOwnDesignVisibility(
        id: String, restore: Boolean, expectedIncarnation: String? = null, expectedGeneration: Long? = null,
        expectedRevision: String? = null,
    ) {
        val viewer = uid()
        val generation = auth.currentUser?.metadata?.creationTimestamp?.takeIf { it > 0 }
        if (expectedIncarnation != null) {
            check(expectedGeneration == generation && sessionVerified)
            check(!restore || expectedRevision != null)
        }
        val ref = designs.document(pathSegment(id))
        val staged = AtomicReference<DocumentSnapshot?>()
        suspend fun attempt(proofGeneration: Long?): CommittedRegularVisibility? =
            db.runTransaction { tx ->
                sameSession(viewer)
                check(auth.currentUser?.metadata?.creationTimestamp?.takeIf { it > 0 } == generation)
                val current = tx.get(ref)
                val slot = current.getString("slot")
                check(slot?.toIntOrNull()?.let { it in 1..10 } == true)
                check(current.id == viewer + "_" + slot && current.getString("ownerUid") == viewer)
                if (expectedIncarnation != null) {
                    check(auth.currentUser?.isEmailVerified == true)
                    check(current.getLong("version") == 1L && current.getBoolean("hasImage") == false)
                    check(publicationIncarnation(current) == expectedIncarnation && current.contains("publishedAt"))
                    if (expectedRevision == null) {
                        if (current.getString("status") == "hidden") return@runTransaction null
                        check(current.getString("status") == "published")
                    } else {
                        val actualRevision = current.getTimestamp("updatedAt")?.let {
                            java.time.Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong()).toString()
                        }
                        check(actualRevision == expectedRevision)
                        check(current.getString("status") == if (restore) "hidden" else "published")
                        if (restore) check(manualHidePrior(current, generation) == "published")
                    }
                }
                val snapshot = manualVisibilitySnapshot(current, generation)
                val mutation = ownerVisibilityWrite(
                    snapshot, restore, proofGeneration,
                    FieldValue.serverTimestamp(), FieldValue.delete(),
                )
                tx.update(ref, mutation)
                // Only a callback that actually passed the exact CAS and staged a write is a witness.
                if (expectedRevision != null) staged.compareAndSet(null, current)
                if (regularFinalizer != null && sessionVerified &&
                    current.getLong("version") == 1L && current.getBoolean("hasImage") == false
                ) {
                    regularVisibilityReconcileHint(
                        slot, snapshot.status, mutation["status"],
                        publicationIncarnation(current),
                    )
                } else {
                    null
                }
            }.await()
        suspend fun compatibleAttempt(): CommittedRegularVisibility? = try {
            attempt(null)
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (restore || generation == null ||
                e.code != com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED
            ) throw e
            sameSession(viewer)
            if (expectedRevision != null) {
                // Retain the older rule-compatible generation proof only after definite denial
                // and a fresh, exactly unchanged source. Never retry an ambiguous mutation.
                val prior = staged.get() ?: throw e
                val server = exactVisibilityServerRow(ref, viewer, generation)
                if (!server.exists() || server.data != prior.data) throw e
                staged.set(null)
            }
            attempt(generation)
        }
        val result = resolveExactVisibilityAcknowledgement(
            write = { compatibleAttempt() },
            staged = { staged.get() },
            confirm = { before ->
                val exactGeneration = checkNotNull(generation)
                confirmExactVisibilityTarget(ref, viewer, exactGeneration, before, restore)
            },
        )
        // The confirmed-current result is not a claim that this client performed the write.
        // The caller already re-reads authoritative owner status before presenting a label.
        val committed = result.hint
        sameSession(viewer)
        if (expectedIncarnation != null) {
            check(auth.currentUser?.metadata?.creationTimestamp == expectedGeneration)
        }
        val finalize = regularFinalizer
        if (committed != null && finalize != null) {
            regularBackground.launch {
                settleRegularMutation {
                    sameSession(viewer)
                    check(auth.currentUser?.metadata?.creationTimestamp?.takeIf { it > 0 } == generation)
                    finalize.reconcileRegularVisibility(committed, viewer)
                }
            }
        }
    }

    private suspend fun exactVisibilityServerRow(
        ref: DocumentReference, viewer: String, generation: Long,
    ): DocumentSnapshot {
        sameSession(viewer)
        check(sessionVerified && auth.currentUser?.isEmailVerified == true)
        check(auth.currentUser?.metadata?.creationTimestamp == generation)
        val row = ref.get(Source.SERVER).await()
        sameSession(viewer)
        check(auth.currentUser?.isEmailVerified == true)
        check(auth.currentUser?.metadata?.creationTimestamp == generation)
        check(!row.metadata.isFromCache && !row.metadata.hasPendingWrites())
        return row
    }

    private suspend fun confirmExactVisibilityTarget(
        ref: DocumentReference, viewer: String, generation: Long, before: DocumentSnapshot,
        restore: Boolean,
    ): ExactVisibilityAcknowledgement.ConfirmedCurrent<CommittedRegularVisibility?>? {
        val current = exactVisibilityServerRow(ref, viewer, generation)
        val slot = before.getString("slot") ?: return null
        if (slot.toIntOrNull()?.let { it in 1..10 && it.toString() == slot } != true) return null
        val sameOwner = current.id == viewer + "_" + slot && current.getString("ownerUid") == viewer
        val oldRevision = before.getTimestamp("updatedAt") ?: return null
        val newRevision = current.getTimestamp("updatedAt") ?: return null
        val mutableFields = setOf("status", "ownerManualHide", "updatedAt")
        val priorData = before.data ?: return null
        val currentData = current.data ?: return null
        val unchangedSource = priorData.filterKeys { it !in mutableFields } ==
            currentData.filterKeys { it !in mutableFields } &&
            before.communityPointer() == current.communityPointer()
        if (before.getTimestamp("publishedAt") == null ||
            (restore && current.contains("ownerManualHide"))
        ) {
            return null
        }
        val observed = ExactVisibilityObservation(
            manualVisibilitySnapshot(current, generation),
            sameOwner,
            unchangedSource,
            newRevision.compareTo(oldRevision) > 0,
        )
        val prior = manualVisibilitySnapshot(before, generation)
        if (!confirmsExactVisibilityTarget(prior, observed, restore)) return null
        val hint = if (regularFinalizer != null) {
            regularVisibilityReconcileHint(
                slot, prior.status, observed.snapshot.status, publicationIncarnation(current),
            )
        } else null
        return ExactVisibilityAcknowledgement.ConfirmedCurrent(hint)
    }

    private fun manualHidePrior(current: DocumentSnapshot, generation: Long?): String? =
        ownerVisibilityRestorePrior(manualVisibilitySnapshot(current, generation))

    private fun manualVisibilitySnapshot(
        current: DocumentSnapshot,
        generation: Long?,
    ): OwnerVisibilitySnapshot {
        val stored = current.get("ownerManualHide")
        val fields = stored as? Map<*, *>
        val proof = if (fields != null && fields.keys == setOf("prior", "generationMs", "incarnation", "hiddenAt")) {
            val prior = fields["prior"] as? String
            val bound = fields["generationMs"]
            val incarnation = fields["incarnation"] as? com.google.firebase.Timestamp
            val hiddenAt = fields["hiddenAt"] as? com.google.firebase.Timestamp
            if (prior != null && (bound == null || bound is Long) && incarnation != null && hiddenAt != null
            ) {
                OwnerVisibilityProof(prior, bound as Long?, incarnation, hiddenAt)
            } else null
        } else null
        return OwnerVisibilitySnapshot(
            current.getString("status"), generation,
            current.get("createdAt") as? com.google.firebase.Timestamp,
            current.get("updatedAt") as? com.google.firebase.Timestamp,
            stored != null, proof,
        )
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

/** Distinguishes a transaction acknowledgement from read-only confirmation of its target state. */
internal sealed interface ExactVisibilityAcknowledgement<out T> {
    val hint: T
    data class Acknowledged<T>(override val hint: T) : ExactVisibilityAcknowledgement<T>
    data class ConfirmedCurrent<T>(override val hint: T) : ExactVisibilityAcknowledgement<T>
}

/** No mutation retry: only a genuinely staged attempt may be resolved by current evidence. */
internal suspend fun <W : Any, T> resolveExactVisibilityAcknowledgement(
    write: suspend () -> T,
    staged: () -> W?,
    confirm: suspend (W) -> ExactVisibilityAcknowledgement.ConfirmedCurrent<T>?,
): ExactVisibilityAcknowledgement<T> = try {
    ExactVisibilityAcknowledgement.Acknowledged(write())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    val before = staged() ?: throw failure
    val verified = try {
        confirm(before)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    verified ?: throw failure
}

internal data class ExactVisibilityObservation(
    val snapshot: OwnerVisibilitySnapshot,
    val sameOwner: Boolean,
    val unchangedSource: Boolean,
    val newerRevision: Boolean,
)

internal fun confirmsExactVisibilityTarget(
    before: OwnerVisibilitySnapshot,
    observed: ExactVisibilityObservation,
    restore: Boolean,
): Boolean {
    val after = observed.snapshot
    if (!observed.sameOwner || !observed.unchangedSource || !observed.newerRevision ||
        before.generationMs == null || before.generationMs != after.generationMs ||
        before.incarnation == null || before.incarnation != after.incarnation ||
        before.updatedAt == null || after.updatedAt == null
    ) return false
    return if (restore) {
        ownerVisibilityRestorePrior(before) == "published" &&
            after.status == "published" && !after.proofPresent
    } else {
        before.status == "published" && !before.proofPresent &&
            ownerVisibilityRestorePrior(after) == "published"
    }
}
