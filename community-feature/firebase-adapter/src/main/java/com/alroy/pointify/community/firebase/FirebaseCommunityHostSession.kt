package com.alroy.pointify.community.firebase

import android.app.Activity
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.CommunityViewModel
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import java.net.URI
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import com.alroy.pointify.community.CommunityAccountPrivacyGateway
import com.alroy.pointify.community.CommunityAccountPrivacyState
import com.alroy.pointify.community.CommunityVisibilityReview

/**
 * One visible Preview host, main-thread confined. Created only after explicit
 * opt-in and approved Preview configuration. A verified account opens the catalog only
 * inside this explicitly visible host; access remains subject to server rules.
 */
class FirebaseCommunityHostSession(
    private val activity: Activity,
    config: CommunityFirebaseConfig,
    webClientId: String?,
    enableCloudBackup: Boolean = false,
    expertCatalogSource: ExpertPublicCatalogSource? = null,
    sparkAssetIds: List<String> = emptyList(),
    expertPublicationOrigin: String? = null,
    private val nativeSparkErasure: ((FirebaseAuth, String) -> NativeSparkErasureSession?)? = null,
    private val nativeSparkApplication: FirebaseSparkApplicationErasure? = null,
    regularPublicationOrigin: String? = null,
    enableRegularDurableWake: Boolean = false,
    enableOwnerExpertCatalog: Boolean = false,
    ownerExpertReadOrigin: String? = null,
    enablePublicExpertAvatar: Boolean = false,
    enableReportReceipt: Boolean = false,
    private val onSessionInvalidated: () -> Unit
) {
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val appContext = activity.applicationContext
    private val environment = FirebaseEnvironment.PREVIEW
    private val app = CommunityFirebaseBootstrap.initialize(activity, environment, config)
    private val auth = FirebaseAuth.getInstance(app)
    private val expertService = expertPublicationOrigin?.let { origin ->
        CanonicalExpertPublication(URI(origin), ::publicationSession)
    }
    private val regularFinalizer = regularPublicationOrigin?.let { origin ->
        ExpertRecipePublicationClient(URI(origin), ::publicationSession)
    }
    private val regularHandoff = if (enableRegularDurableWake) {
        val origin = requireNotNull(regularPublicationOrigin)
        require(origin == "https://pointify-expert-preview-backup.onrender.com")
        val client = ExpertRecipePublicationClient(URI(origin)) {
            publicationSession().also { check(verifiedViewerOwns(it.first)) }
        }
        RegularPublicationHandoff(appContext.noBackupFilesDir, cleanupScope, ::verifiedViewerOwns) { uid, slot, nonce ->
            client.finalizeRegularReceipt(uid, slot, nonce)
        }
    } else null
    private val ownerExpertSources = ownerExpertReadOrigin?.takeIf { enableOwnerExpertCatalog }?.let { origin ->
        require(origin == "https://pointify-expert-preview-backup.onrender.com")
        val uri = URI(origin)
        CanonicalExpertPublication(uri, ::publicationSession) to
            ExpertRecipePublicationClient(uri, ::publicationSession)
    }
    private val session = FirebaseCommunitySession(
        app, environment, expertCatalogSource, sparkAssetIds, regularFinalizer, regularHandoff,
        ownerExpertSources?.first, ownerExpertSources?.second,
        publicExpertAvatarEnabled = enablePublicExpertAvatar && ownerExpertSources != null,
        enableReportReceipt = enableReportReceipt,
    )
    private val recipeQueue by lazy {
        FirebaseExpertRecipeQueue(FirebaseFirestore.getInstance(app))
    }

    @Volatile private var closed = false

    @Volatile private var observedIdentity: AccountIdentity? = null
    private val gateway =
        FirebaseAccountGateway(CommunityAuth(app, environment), { activity }, webClientId) {
            !mutableDeletionInProcess.value
        }

    private val mutablePrivacy = MutableStateFlow<CommunityAccountPrivacyGateway?>(null)
    val accountVisibility = mutablePrivacy.asStateFlow()
    private val mutableDeletionInProcess = MutableStateFlow(false)
    val deletionInProcess = mutableDeletionInProcess.asStateFlow()
    val deletionNeedsReauthentication = nativeSparkApplication?.deletionNeedsReauthentication
        ?: MutableStateFlow(false).asStateFlow()

    fun pendingDeletionRequiresPassword(): Boolean =
        nativeSparkApplication?.pendingRequiresPassword() == true

    suspend fun resumePendingDeletion(password: String?): Boolean {
        if (closed || !mutableDeletionInProcess.value) return false
        val receipt = foregroundDeletionReceipt ?: return false
        return nativeSparkApplication?.resumePendingDeletion(receipt, password) == true
    }
    @Volatile private var accountFencedForErasure: String? = null
    private var foregroundDeletionReceipt: String? = null
    private var checkedPendingUid: String? = null
    private var privacyForeground = false

    fun setAccountVisibilityForeground(value: Boolean) {
        if (privacyForeground == value) return
        privacyForeground = value
        mountShapePrivacy()
    }

    private fun mountShapePrivacy() {
        mutablePrivacy.value = null
        val uid = observedIdentity?.uid ?: return
        fun ownsAccount(): Boolean = !closed && accountFencedForErasure != uid &&
            observedIdentity?.uid == uid && auth.currentUser?.uid == uid
        if (!privacyForeground || !ownsAccount()) return
        var active: CommunityAccountPrivacyGateway? = null
        val isCurrent = {
            active != null && mutablePrivacy.value === active && privacyForeground && ownsAccount()
        }
        val shape: CommunityAccountPrivacyGateway = if (verifiedViewerOwns(uid)) {
            FirebaseShapePrivacyGateway(
                FirebaseVectorAccountVisibility(FirebaseFirestore.getInstance(app), auth, uid, isCurrent),
                isCurrent,
            )
        } else {
            object : CommunityAccountPrivacyGateway {
                override val state = MutableStateFlow(CommunityAccountPrivacyState())
                override suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean) = false
                override suspend fun reauthenticateForDeletion() = null
            }
        }
        val spark = if (appContext is NativeSparkErasureWorkerOwner) {
            nativeSparkApplication?.sessionFor(app, uid) ?: nativeSparkErasure?.invoke(auth, uid)
        } else null
        if (spark == null && !verifiedViewerOwns(uid)) return
        active = if (spark == null) shape else NativeSparkErasureGateway(shape, spark) { receipt ->
            foregroundDeletionReceipt = receipt
            val erasure = nativeSparkApplication
            if (erasure != null) erasure.enqueueAccepted(receipt)
            else NativeSparkErasureWorker.enqueue(appContext, receipt)
        }
        mutablePrivacy.value = active
        val native = active as? NativeSparkErasureGateway
        if (native != null) cleanupScope.launch {
            try {
                if (isCurrent()) native.recoverAccepted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // No offline/readiness guessing. The persisted work still owns retries.
            }
        }
    }

    private val backupLease = VerifiedCommunityBackupLease()
    val backup = if (enableCloudBackup) FirebasePreviewBackup(app, backupLease) else null

    val account = CommunityAccountController(gateway) { updateIdentity(it) }
    val googleAvailable = webClientId?.let {
        CommunityAuthPolicy.acceptsGoogleClient(environment, it)
    } == true

    private val listener = FirebaseAuth.AuthStateListener {
        if (!closed) {
            // Close the old repository immediately even while account UI is busy.
            val identity = gateway.currentIdentity()
            if (checkedPendingUid != identity?.uid) {
                checkedPendingUid = identity?.uid
                cleanupScope.launch { reconcileAcceptedDeletion() }
            }
            updateIdentity(identity)
            account.syncIdentity()
            if (identity == null) {
                completeForegroundDeletion(nativeSparkApplication?.completedDeletionReceipt?.value)
            }
        }
    }

    init {
        nativeSparkApplication?.attachForeground(activity) {
            auth.currentUser?.uid?.let(::applyAcceptedDeletion)
        }
        auth.addAuthStateListener(listener)
        nativeSparkApplication?.let { erasure ->
            cleanupScope.launch {
                erasure.completedDeletionReceipt.collect(::completeForegroundDeletion)
            }
        }
    }

    /** Server-only recovery; no deletion readiness or completion inferred on missing/offline. */
    suspend fun reconcileAcceptedDeletion() {
        val uid = auth.currentUser?.uid ?: return
        if (closed) return
        // Reconcile even after local UI fencing; a prior enqueue may have failed.
        nativeSparkApplication?.recoverAcceptedFor(app, uid) { receipt ->
            foregroundDeletionReceipt = receipt
            applyAcceptedDeletion(uid)
        }
    }

    private fun completeForegroundDeletion(receipt: String?) {
        if (closed || receipt == null || foregroundDeletionReceipt != receipt ||
            auth.currentUser != null
        ) return
        foregroundDeletionReceipt = null
        mutableDeletionInProcess.value = false
        account.syncIdentity()
        onSessionInvalidated()
    }

    private fun applyAcceptedDeletion(uid: String) {
        if (closed || accountFencedForErasure == uid || auth.currentUser?.uid != uid) return
        accountFencedForErasure = uid
        mutableDeletionInProcess.value = true
        updateIdentity(null)
        account.syncIdentity()
        session.close()
        onSessionInvalidated()
    }

    private fun updateIdentity(next: AccountIdentity?) {
        if (closed) return
        val permitted = next?.takeUnless { it.uid == accountFencedForErasure }
        if (observedIdentity == permitted) return
        observedIdentity = permitted
        mountShapePrivacy()
        backupLease.reconcile(permitted)
        session.identityChanged(permitted)
        onSessionInvalidated()
    }

    fun openGallery(): CommunityViewModel {
        check(!closed && !mutableDeletionInProcess.value)
        updateIdentity(gateway.currentIdentity())
        return session.open()
    }

    fun openGallery(studio: CommunityStudioBridge): CommunityHostControllers {
        check(!closed && !mutableDeletionInProcess.value)
        updateIdentity(gateway.currentIdentity())
        return session.openHost(studio)
    }

    suspend fun nativeOwnerCatalogMedia(design: com.alroy.pointify.community.GalleryDesign): ByteArray {
        check(verifiedViewerOwns(design.creatorId))
        val bytes = checkNotNull(ownerExpertSources).second.guestCatalogMedia(
            design.id, requireNotNull(design.expertMime), requireNotNull(design.nativeExpertDigest),
        )
        check(verifiedViewerOwns(design.creatorId))
        return bytes
    }

    fun expertPreviewPublisher(): ExpertPreviewPublisher? {
        if (closed || observedIdentity?.verified != true) return null
        return expertService?.let { session.expertPreviewPublisher(it) }
    }

    fun recipePublicationClient(origin: String): ExpertRecipePublicationClient? =
        if (canSubmitExpertRecipe()) {
            ExpertRecipePublicationClient(
                URI(origin),
                ::publicationSession
            )
        } else {
            null
        }

    fun canSubmitExpertRecipe(): Boolean = !closed && observedIdentity?.verified == true

    fun expertSubmissionOwner(): String? = observedIdentity?.uid?.takeIf(::verifiedViewerOwns)

    suspend fun submitExpertRecipe(recipe: ExpertRecipeSubmission, expectedOwner: String? = null): SubmittedExpertSlot {
        val (uid, _) = publicationSession()
        check(expectedOwner == null || uid == expectedOwner)
        val slot = recipeQueue.submit(uid, recipe) { ownsExpertSlot(uid) }
        check(ownsExpertSlot(uid))
        return SubmittedExpertSlot(slot, uid)
    }

    fun expertImageStars(uid: String): FirebaseExpertImageStars? =
        if (verifiedViewerOwns(uid) && !deletionInProcess.value) {
            FirebaseExpertImageStars(FirebaseFirestore.getInstance(app), uid) {
                verifiedViewerOwns(uid) && !deletionInProcess.value
            }
        } else {
            null
        }

    fun expertPublicationVisibility(uid: String): FirebaseExpertPublicationVisibility? =
        if (verifiedViewerOwns(uid) && !deletionInProcess.value) {
            FirebaseExpertPublicationVisibility(FirebaseFirestore.getInstance(app), uid) {
                verifiedViewerOwns(uid) && !deletionInProcess.value
            }
        } else {
            null
        }

    /** Exact owner-bound gallery wake status; not proof that the public image is visible. */
    suspend fun regularGalleryDeliveryStatus(slot: Int, incarnation: String): RegularGalleryDelivery {
        val uid = observedIdentity?.uid?.takeIf(::verifiedViewerOwns) ?: return RegularGalleryDelivery.Unknown
        val status = regularHandoff?.deliveryStatus(uid, slot, incarnation) ?: RegularGalleryDelivery.Unknown
        return if (verifiedViewerOwns(uid)) status else RegularGalleryDelivery.Unknown
    }

    fun regularReplacementClient(uid: String): ExpertRecipePublicationClient? =
        regularFinalizer.takeIf { verifiedViewerOwns(uid) }

    fun ownsExpertSlot(uid: String): Boolean = verifiedViewerOwns(uid)

    fun shareOwnerGeneration(uid: String): Long? = auth.currentUser?.metadata?.creationTimestamp
        ?.takeIf { it > 0 && verifiedViewerOwns(uid) }

    fun verifiedViewerOwns(uid: String): Boolean =
        accountFencedForErasure != uid && !closed && observedIdentity?.uid == uid && auth.currentUser?.uid == uid &&
            auth.currentUser?.isEmailVerified == true

    private suspend fun publicationSession(): Pair<String, String> {
        check(!closed)
        val user = checkNotNull(auth.currentUser)
        check(user.uid == observedIdentity?.uid && user.isEmailVerified)
        val token = checkNotNull(user.getIdToken(false).await().token)
        check(!closed && auth.currentUser?.uid == user.uid && observedIdentity?.uid == user.uid)
        return user.uid to token
    }

    fun closeGallery() {
        if (!closed) {
            session.close()
            onSessionInvalidated()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        nativeSparkApplication?.detachForeground(activity)
        cleanupScope.cancel()
        mutablePrivacy.value = null
        backupLease.reconcile(null)
        backup?.close()
        auth.removeAuthStateListener(listener)
        account.close()
        session.identityChanged(null)
        session.close()
        observedIdentity = null
        onSessionInvalidated()
    }
}
