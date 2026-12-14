package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await

/**
 * Actual Preview Firebase constituent stage for a canonical private cloud backup.
 * The complete provider alone supplies the authenticated server fence reader.
 * Never expose this separately as an account-delete action.
 */
internal class FirebaseSparkPrivateBackupStage(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    suspend fun run(expected: SparkPrivateBackupErasure.Fence): SparkPrivateBackupErasure.Phase {
        val port = FirebaseSparkPrivateBackupPort(
            expected,
            readActiveFence = {
                checkBoundOwner(expected)
                readFenceFromServer().also { checkBoundOwner(expected) }
            },
            freshBoundIdToken = { lease ->
                check(lease == expected)
                val user = checkBoundOwner(expected)
                val token = checkNotNull(user.getIdToken(true).await().token)
                check(checkBoundOwner(expected) === user)
                token
            },
        )
        return SparkPrivateBackupErasure(port).run(expected)
    }

    private fun checkBoundOwner(expected: SparkPrivateBackupErasure.Fence) =
        checkNotNull(auth.currentUser).also {
            check(it.isEmailVerified && it.uid == expected.uid &&
                it.metadata?.creationTimestamp == expected.accountCreatedAtMillis)
        }
}
