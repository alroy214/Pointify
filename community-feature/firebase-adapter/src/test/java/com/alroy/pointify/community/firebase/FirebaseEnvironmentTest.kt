package com.alroy.pointify.community.firebase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseEnvironmentTest {
    private fun config(env: FirebaseEnvironment) = CommunityFirebaseConfig(
        env.projectId, env.appId, env.senderId, "test-placeholder",
    )

    @Test
    fun bothEnvironmentsMatchOwnPackageAndProject() {
        FirebaseEnvironment.entries.forEach { env ->
            assertTrue(env.accepts(env.packageName, config(env)))
        }
    }

    @Test
    fun previewCannotUseProductionConfiguration() {
        val preview = FirebaseEnvironment.PREVIEW
        assertFalse(preview.accepts(preview.packageName, config(FirebaseEnvironment.PRODUCTION)))
    }

    @Test
    fun productionCannotUsePreviewConfigurationOrPackage() {
        val prod = FirebaseEnvironment.PRODUCTION
        assertFalse(prod.accepts(prod.packageName, config(FirebaseEnvironment.PREVIEW)))
        assertFalse(prod.accepts(FirebaseEnvironment.PREVIEW.packageName, config(prod)))
    }

    @Test
    fun mismatchedApplicationIdSenderAndEmptyKeyAreRejected() {
        val env = FirebaseEnvironment.PREVIEW
        assertFalse(env.accepts(env.packageName, CommunityFirebaseConfig(env.projectId, "wrong", env.senderId, "x")))
        assertFalse(env.accepts(env.packageName, CommunityFirebaseConfig(env.projectId, env.appId, "wrong", "x")))
        assertFalse(env.accepts(env.packageName, CommunityFirebaseConfig(env.projectId, env.appId, env.senderId, "")))
    }
}
