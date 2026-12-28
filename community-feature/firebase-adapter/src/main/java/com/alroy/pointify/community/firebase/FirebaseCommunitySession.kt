package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CommunityProfileController
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.CommunityTransferController
import com.alroy.pointify.community.CommunityModerationController
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityExpertMedia
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.community.TrustedExpertMediaPublication
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.alroy.pointify.community.OwnExpertCatalogController
import com.alroy.pointify.community.OwnPublicationsController
import com.alroy.pointify.community.OwnGalleryDelivery
import com.google.firebase.FirebaseApp

/** Main-thread owned session holder; close on exit and rebuild on account changes. */
class FirebaseCommunitySession internal constructor(
    private val app: FirebaseApp,
    private val environment: FirebaseEnvironment,
    private val expertCatalogSource: ExpertPublicCatalogSource? = null,
    private val sparkAssetIds: List<String> = emptyList(),
    private val regularFinalizer: ExpertRecipePublicationClient? = null,
    private val regularHandoff: RegularPublicationHandoff? = null,
    private val ownerExpertCatalog: CanonicalExpertPublication? = null,
    private val nativeOwnerExpertCatalog: ExpertRecipePublicationClient? = null,
    private val publicExpertAvatarEnabled: Boolean = false,
    private val enableReportReceipt: Boolean = false,
) {
    private var identity: AccountIdentity? = null
    private var repository: FirestoreCommunityRepository? = null
    private var viewModel: CommunityViewModel? = null
    private var host: CommunityHostControllers? = null
    private var sparkBoard: SparkExpertBoard? = null

    fun identityChanged(next: AccountIdentity?) {
        if (next == identity) return
        close()
        identity = next
    }

    /** Open the catalog for the current account or a signed-out viewer. */
    fun open(): CommunityViewModel {
        val current = com.google.firebase.auth.FirebaseAuth.getInstance(app).currentUser
        require(current?.uid == identity?.uid && current?.isEmailVerified == identity?.verified) {
            "Community account changed"
        }
        viewModel?.let { return it }
        sparkBoard = sparkAssetIds.takeIf { it.isNotEmpty() && environment == FirebaseEnvironment.PREVIEW }?.let {
            SparkExpertBoard(FirebaseFirestore.getInstance(app)) { FirebaseAuth.getInstance(app).currentUser?.uid }
        }
        val presets = sparkBoard
        val source = if (presets != null && expertCatalogSource != null) {
            LayeredExpertCatalog(presets, expertCatalogSource)
        } else {
            presets ?: expertCatalogSource
        }
        val next = FirestoreCommunityRepository(
            app, environment, CommunityFirebaseBootstrap.memoryFirestore(app, environment),
            source, regularFinalizer, regularHandoff, ownerExpertCatalog,
            nativeOwnerExpertCatalog, publicExpertAvatarEnabled, enableReportReceipt,
        )
        repository = next
        identity?.takeIf { it.verified }?.let { regularHandoff?.replayOnHostOpen(it.uid) }
        return CommunityViewModel(
            next, next, canInteract = identity?.verified == true, canBrowseExpert = source != null,
        ).also { viewModel = it }
    }

    /** Explicit host entry; all controllers share the same authenticated repository. */
    fun openHost(studio: CommunityStudioBridge): CommunityHostControllers {
        val gallery = open()
        host?.let { return it }
        val remote = checkNotNull(repository)
        val verifiedOwner = identity?.takeIf { it.verified }?.uid
        val expert = verifiedOwner?.takeIf { remote.supportsOwnerExpertCatalog }?.let { uid ->
            OwnExpertCatalogController(remote, uid)
        }
        val own = OwnPublicationsController(
            remote,
            expert,
            expertCatalogExpected = verifiedOwner != null && environment == FirebaseEnvironment.PREVIEW,
            recoverRegularGallery = if (verifiedOwner != null && regularHandoff != null && regularFinalizer != null) {
                { item ->
                    when (regularHandoff.recoverExact(verifiedOwner, item.slot, checkNotNull(item.incarnation),
                        regularFinalizer::recoverRegularReceipt)) {
                        RegularGalleryDelivery.Accepted -> OwnGalleryDelivery.Accepted
                        RegularGalleryDelivery.Pending -> OwnGalleryDelivery.Pending
                        RegularGalleryDelivery.Unknown -> OwnGalleryDelivery.Unknown
                    }
                }
            } else null,
        )
        val board = sparkBoard
        val picker = board?.let { SparkPresetPicker(studio, it, sparkAssetIds) } ?: studio
        val publisher = board?.let { SparkPresetPublication(it, sparkAssetIds.toSet()) }
        return CommunityHostControllers(
            gallery,
            CommunityTransferController(gallery, picker, remote, remote, own::publicationsChanged, publisher),
            own,
            CommunityModerationController(gallery, remote, remote, remote, identity?.uid.orEmpty()),
            identity?.takeIf { it.verified }?.let {
                CommunityProfileController(remote, studio)
            },
        ).also { host = it }
    }

    internal fun expertPreviewPublisher(
        service: CanonicalExpertPublication
    ): ExpertPreviewPublisher? {
        if (identity?.verified != true) return null
        val activeHost = host ?: return null
        val remote = repository ?: return null
        val flow = CanonicalExpertPublishFlow(remote, service::requestReview, service::publish)
        return ExpertPreviewPublisher(remote, flow) {
            if (host === activeHost) {
                activeHost.ownPublications.publicationsChanged()
                activeHost.gallery.refresh()
            }
        }
    }

    fun close() {
        repository?.closeSession()
        host?.transfer?.close()
        host?.ownPublications?.close()
        host?.moderation?.close()
        host?.profile?.close()
        host = null
        viewModel?.close()
        repository = null
        sparkBoard = null
        viewModel = null
        // Retain only the identity marker so an explicit re-entry can recreate the session.
        // open() verifies that it still matches Firebase Auth. identityChanged(null) clears it on logout.
    }
}


private class SparkPresetPicker(
    private val studio: CommunityStudioBridge,
    private val board: SparkExpertBoard,
    private val ids: List<String>,
) : CommunityStudioBridge {
    override suspend fun listSources(): List<LocalPublicationSource> {
        // For a Spark-only pilot, only curated immutable references enter Expert review.
        val vectors = studio.listSources().filter { it.expertReview == null }
        if (board.entitledSlot() == null) return vectors
        return vectors + ids.mapNotNull { id ->
            val media = board.curatedAsset(id)?.expertMedia ?: return@mapNotNull null
            if (media.mime != "image/png") return@mapNotNull null
            LocalPublicationSource("expert-preset:$id", "Expert PNG", media)
        }
    }

    override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload {
        if (!sourceId.startsWith("expert-preset:")) return studio.resolveReviewedSource(sourceId).also {
            require(it.expertMedia == null)
        }
        val id = sourceId.removePrefix("expert-preset:")
        require(id in ids)
        return checkNotNull(board.curatedAsset(id)) { "Approved preset is unavailable" }
    }

    override suspend fun openValidatedPreview(design: DownloadedDesign) = studio.openValidatedPreview(design)
}

private class SparkPresetPublication(
    private val board: SparkExpertBoard,
    private val ids: Set<String>,
) : TrustedExpertMediaPublication {
    override val requiresFixedSlot: Boolean get() = true

    override suspend fun fixedSlot(): Int? = board.entitledSlot()?.drop(1)?.toIntOrNull()

    override suspend fun publish(
        slot: Int,
        category: CommunityCategory,
        pointer: CommunityPointer,
        media: CommunityExpertMedia,
    ): String {
        require(media.sha256 in ids)
        val canonical = checkNotNull(board.curatedAsset(media.sha256))
        require(canonical.pointer == pointer && canonical.expertMedia?.matches(media) == true)
        return board.publishReviewedReference(media.sha256, slot)
    }
}
