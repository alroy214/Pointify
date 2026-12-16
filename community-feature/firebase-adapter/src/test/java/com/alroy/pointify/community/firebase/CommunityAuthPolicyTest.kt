package com.alroy.pointify.community.firebase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityAuthPolicyTest {
    private val previewClient = "124314541334-m05dmnk99gl0j798e3sdqdic103mgbgm.apps.googleusercontent.com"

    @Test fun onlyExactPreviewWebClientAccepted() {
        assertTrue(CommunityAuthPolicy.acceptsGoogleClient(FirebaseEnvironment.PREVIEW, previewClient))
        assertFalse(CommunityAuthPolicy.acceptsGoogleClient(FirebaseEnvironment.PRODUCTION, previewClient))
        assertFalse(CommunityAuthPolicy.acceptsGoogleClient(FirebaseEnvironment.PREVIEW, ""))
        assertFalse(CommunityAuthPolicy.acceptsGoogleClient(FirebaseEnvironment.PREVIEW, "124314541334-b75i0id8nu1dqfuo66re77olpdk4r9q3.apps.googleusercontent.com"))
    }

    @Test fun namedAppMustMatchEnvironment() {
        FirebaseEnvironment.entries.forEach { env ->
            assertTrue(CommunityAuthPolicy.acceptsAuthProject(env, env.projectId, env.appId))
            assertFalse(CommunityAuthPolicy.acceptsAuthProject(env, null, env.appId))
            assertFalse(CommunityAuthPolicy.acceptsAuthProject(env, env.projectId, "wrong"))
        }
        assertFalse(CommunityAuthPolicy.acceptsAuthProject(
            FirebaseEnvironment.PREVIEW, FirebaseEnvironment.PRODUCTION.projectId, FirebaseEnvironment.PRODUCTION.appId,
        ))
    }
}
