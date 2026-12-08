package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CommunityProfileController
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
    private var host: CommunityHostControllers? = null

    fun identityChanged(next: AccountIdentity?) {
        if (next == identity) return
        close()
        identity = next
    }

    /** Explicit entry only. A verified email does not imply server-side membership. */
    fun open(): CommunityViewModel {
        val current = com.google.firebase.auth.FirebaseAuth.getInstance(app).currentUser
        require(current == null && identity == null ||
            identity?.verified == true && current?.uid == identity?.uid && current?.isEmailVerified == true) {
            "Verified identity or signed-out guest required"
        }
        viewModel?.let { return it }
        val next = FirestoreCommunityRepository(app, environment)
        repository = next
        return CommunityViewModel(next, next, canInteract = identity?.verified == true).also { viewModel = it }
    }

    /** Explicit host entry; all controllers share the same authenticated repository. */
    fun openHost(studio: CommunityStudioBridge): CommunityHostControllers {
        val gallery = open()
        host?.let { return it }
        val remote = checkNotNull(repository)
        return CommunityHostControllers(
            gallery,
            CommunityTransferController(gallery, studio, remote, remote),
            OwnPublicationsController(remote),
            CommunityModerationController(gallery, remote, remote, remote, identity?.uid.orEmpty()),
            if (identity?.verified == true) CommunityProfileController(remote, studio) else null,
            guest = identity == null,
        ).also { host = it }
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
        viewModel = null
        // Retain only the identity marker so an explicit re-entry can recreate the session.
        // open() verifies that it still matches Firebase Auth. identityChanged(null) clears it on logout.
    }
}

