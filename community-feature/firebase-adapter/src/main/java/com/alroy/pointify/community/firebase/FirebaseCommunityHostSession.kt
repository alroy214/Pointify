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

/**
 * One visible Preview host, main-thread confined. Created only after explicit
 * opt-in and approved Preview configuration. A verified account opens the catalog only
 * inside this explicitly visible host; access remains subject to server rules.
 */
class FirebaseCommunityHostSession(
    activity: Activity,
    config: CommunityFirebaseConfig,
    webClientId: String?,
    enableCloudBackup: Boolean = false,
    expertCatalogSource: ExpertPublicCatalogSource? = null,
    sparkAssetIds: List<String> = emptyList(),
    expertPublicationOrigin: String? = null,
    approvedPreviewVisibility: ApprovedNativePreviewVisibility? = null,
    private val onSessionInvalidated: () -> Unit
) {
    private val environment = FirebaseEnvironment.PREVIEW
    private val app = CommunityFirebaseBootstrap.initialize(activity, environment, config)
    private val auth = FirebaseAuth.getInstance(app)
    private val expertService = expertPublicationOrigin?.let { origin ->
        CanonicalExpertPublication(URI(origin), ::publicationSession)
    }
    private val session =
        FirebaseCommunitySession(app, environment, expertCatalogSource, sparkAssetIds)
    private val recipeQueue by lazy {
        FirebaseExpertRecipeQueue(FirebaseFirestore.getInstance(app))
    }

    @Volatile private var closed = false

    @Volatile private var observedIdentity: AccountIdentity? = null
    private val gateway =
        FirebaseAccountGateway(CommunityAuth(app, environment), { activity }, webClientId)

    private val visibility = NativePreviewVisibilityMount(
        approvedPreviewVisibility,
        currentUser = {
            auth.currentUser?.takeIf { user ->
                !closed && observedIdentity?.verified == true && observedIdentity?.uid == user.uid && user.isEmailVerified
            }
        },
        readToken = { user -> user.getIdToken(false).await().token }
    )
    val accountVisibility = visibility.gateway

    fun setAccountVisibilityForeground(value: Boolean) = visibility.setForeground(value)

    private val backupLease = VerifiedCommunityBackupLease()
    val backup = if (enableCloudBackup) FirebasePreviewBackup(app, backupLease) else null

    val account = CommunityAccountController(gateway) { updateIdentity(it) }
    val googleAvailable = webClientId?.let {
        CommunityAuthPolicy.acceptsGoogleClient(environment, it)
    } == true

    private val listener = FirebaseAuth.AuthStateListener {
        if (!closed) {
            // Close the old repository immediately even while account UI is busy.
            visibility.invalidate()
            updateIdentity(gateway.currentIdentity())
            visibility.reconcile()
            account.syncIdentity()
        }
    }

    init {
        auth.addAuthStateListener(listener)
    }

    private fun updateIdentity(next: AccountIdentity?) {
        if (closed || observedIdentity == next) return
        visibility.invalidate()
        observedIdentity = next
        visibility.reconcile()
        backupLease.reconcile(next)
        session.identityChanged(next)
        onSessionInvalidated()
    }

    fun openGallery(): CommunityViewModel {
        check(!closed)
        updateIdentity(gateway.currentIdentity())
        return session.open()
    }

    fun openGallery(studio: CommunityStudioBridge): CommunityHostControllers {
        check(!closed)
        updateIdentity(gateway.currentIdentity())
        return session.openHost(studio)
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

    suspend fun submitExpertRecipe(recipe: ExpertRecipeSubmission): SubmittedExpertSlot {
        val (uid, _) = publicationSession()
        val slot = recipeQueue.submit(uid, recipe) { ownsExpertSlot(uid) }
        check(ownsExpertSlot(uid))
        return SubmittedExpertSlot(slot, uid)
    }

    fun ownsExpertSlot(uid: String): Boolean = verifiedViewerOwns(uid)

    fun verifiedViewerOwns(uid: String): Boolean =
        !closed && observedIdentity?.uid == uid && auth.currentUser?.uid == uid &&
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
        visibility.close()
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
