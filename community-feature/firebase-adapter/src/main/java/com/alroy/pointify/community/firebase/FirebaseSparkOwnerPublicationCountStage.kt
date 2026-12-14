package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import kotlinx.coroutines.tasks.await

/** The private publisher count is separate from every shared daily/community counter. */
internal class FirebaseSparkOwnerPublicationCountStage(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
    private val currentMedia: FirebaseSparkExactExpertCommit,
    private val reviewedExpert: FirebaseSparkExpertPublicationStage.Inventory,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)

    suspend fun run(fence: SparkPrivateBackupErasure.Fence, readOnly: Boolean = false): Boolean {
        if (!UID.matches(fence.uid) || fence.accountCreatedAtMillis <= 0L || readFenceFromServer() != fence) return false
        checkOwner(fence)
        if (!verifyExpertAbsent(fence)) return false
        val ownerKey = MessageDigest.getInstance("SHA-256")
            .digest(fence.uid.toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val ref = db.collection("expertV2PublicationCounts").document(ownerKey)
        val removed = readOnly || db.runTransaction { tx ->
            checkOwner(fence)
            val count = tx.get(ref)
            if (!count.exists()) return@runTransaction true
            if (count.data?.keys != setOf("active") || count.getLong("active")?.let { it >= 0 } != true) {
                return@runTransaction false
            }
            tx.delete(ref)
            true
        }.await()
        if (!removed) return false
        checkOwner(fence)
        val after = ref.get(Source.SERVER).await()
        if (after.exists() || after.metadata.isFromCache || !verifyExpertAbsent(fence) ||
            readFenceFromServer() != fence
        ) return false
        checkOwner(fence)
        return true
    }

    private suspend fun verifyExpertAbsent(fence: SparkPrivateBackupErasure.Fence): Boolean =
        currentMedia.readAttributed(fence) == FirebaseSparkExactExpertCommit.OwnerResult.Empty &&
            reviewedExpert.independentlyVerifyLegacyPublicationAbsence(fence)

    private fun checkOwner(fence: SparkPrivateBackupErasure.Fence) {
        val user = checkNotNull(auth.currentUser)
        check(user.isEmailVerified && user.uid == fence.uid &&
            user.metadata?.creationTimestamp == fence.accountCreatedAtMillis)
    }

    private companion object {
        val UID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
