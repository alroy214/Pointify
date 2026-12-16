package com.alroy.pointify.community.firebase

/** OAuth client ID is public configuration, not a secret or an access-control boundary. */
object CommunityAuthPolicy {
    fun acceptsGoogleClient(environment: FirebaseEnvironment, clientId: String): Boolean =
        environment == FirebaseEnvironment.PREVIEW &&
            clientId == "124314541334-m05dmnk99gl0j798e3sdqdic103mgbgm.apps.googleusercontent.com"

    fun acceptsAuthProject(environment: FirebaseEnvironment, projectId: String?, appId: String?): Boolean =
        environment.projectId == projectId && environment.appId == appId
}

data class CommunityIdentity(val uid: String, val emailVerified: Boolean)
