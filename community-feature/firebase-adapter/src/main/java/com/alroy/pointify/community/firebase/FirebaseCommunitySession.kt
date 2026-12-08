package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.CommunityTransferController
import com.alroy.pointify.community.CommunityModerationController
import com.alroy.pointify.community.OwnPublicationsController
import com.google.firebase.FirebaseApp

/** Main-thread owned session holder; close on exit and rebuild on account changes. */
class FirebaseCommunitySession(
    private val app: FirebaseApp,
    private val environment: FirebaseEnvironment,
) {
    private var identity: AccountIdentity? = null
    private var repository: FirestoreCommunityRepository? = null
    private var viewModel: CommunityViewModel? = null
    private var host: FirebaseGalleryControllers? = null

    fun identityChanged(next: AccountIdentity?) {
        if (next == identity) return
        close()
        identity = next
    }

    /** Explicit entry only. A verified email does not imply server-side membership. */
    fun open(): CommunityViewModel {
        val current = com.google.firebase.auth.FirebaseAuth.getInstance(app).currentUser
        require(identity?.verified == true && current?.uid == identity?.uid && current?.isEmailVerified == true) { "Verified identity required" }
        viewModel?.let { return it }
        val next = FirestoreCommunityRepository(app, environment)
        repository = next
        return CommunityViewModel(next, next).also { viewModel = it }
    }

    /** Explicit host entry; all controllers share the same authenticated repository. */
    fun openHost(studio: CommunityStudioBridge): FirebaseGalleryControllers {
        val gallery = open()
        host?.let { return it }
        val remote = checkNotNull(repository)
        return FirebaseGalleryControllers(
            gallery,
            CommunityTransferController(gallery, studio, remote, remote),
            OwnPublicationsController(remote),
            CommunityModerationController(gallery, remote, remote, remote, checkNotNull(identity).uid),
        ).also { host = it }
    }

    fun close() {
        repository?.closeSession()
        host?.transfer?.close()
        host?.ownPublications?.close()
        host?.moderation?.close()
        host = null
        viewModel?.close()
        repository = null
        viewModel = null
        // Retain only the identity marker so an explicit re-entry can recreate the session.
        // open() verifies that it still matches Firebase Auth. identityChanged(null) clears it on logout.
    }
}

/** UI controllers only. Their owner is responsible for terminal disposal. */
class FirebaseGalleryControllers internal constructor(
    val gallery: CommunityViewModel,
    val transfer: CommunityTransferController,
    val ownPublications: OwnPublicationsController,
    val moderation: CommunityModerationController,
)
