package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.tasks.await

/** Actual owner-scoped Firestore intake; never mount without the complete Preview Worker. */
internal class FirebaseSparkOwnerErasureSession(
    app: FirebaseApp,
    private val reauthenticateUser: suspend (FirebaseUser) -> Boolean,
    private val fenceCommunityAccess: () -> Unit,
    private val credentialReauthentication: FirebaseSparkCredentialReauthentication? = null,
    private val inventory: FirebaseSparkSealedDeletionInventory? = null,
) : NativeSparkErasureSession {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)
    private val random = SecureRandom()
    private val v2Freeze = FirebaseSparkV2IntakeFreeze(db)

    override val requiresDeletionPassword: Boolean
        get() = auth.currentUser?.let { credentialReauthentication?.method(it) } ==
            FirebaseSparkCredentialReauthentication.Method.Password

    override suspend fun readyForDeletion(): Boolean {
        val user = auth.currentUser ?: return false
        val binding = requestOwner(user) ?: return false
        return credentialReauthentication?.method(user) != null &&
            auth.currentUser?.let(::requestOwner) == binding
    }

    override suspend fun reauthenticate(): NativeSparkFreshConsent? = reauthenticate(null)

    override suspend fun reauthenticate(password: String?): NativeSparkFreshConsent? {
        val user = auth.currentUser ?: return null
        val binding = requestOwner(user) ?: return null
        val deviceAuth = credentialReauthentication
        val reauthenticated = if (deviceAuth != null) deviceAuth.authenticate(user, password)
            else password == null && reauthenticateUser(user)
        if (!reauthenticated) return null
        val current = auth.currentUser ?: return null
        if (requestOwner(current) != binding) return null
        val token = current.getIdToken(true).await()
        if (auth.currentUser?.let(::requestOwner) != binding || token.authTimestamp <= 0) return null
        return NativeSparkFreshConsent { accept(current, binding) }
    }

    private fun sameRequestOwner(user: FirebaseUser, binding: SparkErasureOwner): Boolean =
        auth.currentUser === user && requestOwner(user) == binding

    private suspend fun accept(user: FirebaseUser, binding: SparkErasureOwner): NativeSparkAcceptedErasure? {
        if (!sameRequestOwner(user, binding)) return null
        // Preserve the already-prepared path, but missing trusted evidence must
        // never prevent an authenticated owner from submitting consent.
        val prepared = if (owner(user) == binding) {
            try {
                acceptPrepared(user, binding)
            } catch (failure: FirebaseFirestoreException) {
                if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED &&
                    failure.code != FirebaseFirestoreException.Code.FAILED_PRECONDITION
                ) throw failure
                null
            }
        } else null
        val accepted = prepared ?: acceptForPreparation(user, binding) ?: return null
        if (!sameRequestOwner(user, binding)) return null
        val job = db.collection(JOBS).document(binding.operation).get(Source.SERVER).await()
        val observed = readPending(job, binding)
        val receipt = db.collection(RECEIPTS).document(accepted.receipt).get(Source.SERVER).await()
        return if (observed == accepted && sameRequestOwner(user, binding) &&
            !receipt.metadata.isFromCache && receipt.data == mapOf("state" to "in_process")
        ) accepted else null
    }

    private suspend fun acceptPrepared(
        user: FirebaseUser,
        binding: SparkErasureOwner,
    ): NativeSparkAcceptedErasure? {
        val ref = db.collection(JOBS).document(binding.operation)
        val opaque = ByteArray(32).also(random::nextBytes).toHex()
        val receiptWrite = db.collection(RECEIPTS).document(opaque)
        return db.runTransaction { tx ->
            check(sameRequestOwner(user, binding))
            val existing = tx.get(ref)
            if (existing.exists()) return@runTransaction readPending(existing, binding)
            if (!sealedReady(tx.get(readinessRef(binding)), binding)) return@runTransaction null
            val inventoryRevision = inventory?.reviewedRevision(tx, binding) ?: return@runTransaction null
            val freeze = v2Freeze.inspect(tx, binding) ?: return@runTransaction null
            v2Freeze.apply(tx, binding, freeze)
            tx.set(ref, mapOf(
                "schema" to 1L,
                "uid" to binding.uid,
                "createdAtMs" to binding.createdAtMs,
                "clientReceipt" to opaque,
                "state" to "requested",
                "requestedAt" to FieldValue.serverTimestamp(),
                "v2FreezeRevision" to freeze.revision,
                "inventoryRevision" to inventoryRevision,
            ))
            tx.set(receiptWrite, mapOf("state" to "in_process"))
            NativeSparkAcceptedErasure(opaque)
        }.await()
    }

    private suspend fun acceptForPreparation(
        user: FirebaseUser,
        binding: SparkErasureOwner,
    ): NativeSparkAcceptedErasure? {
        val ref = db.collection(JOBS).document(binding.operation)
        val opaque = ByteArray(32).also(random::nextBytes).toHex()
        val receiptWrite = db.collection(RECEIPTS).document(opaque)
        return db.runTransaction { tx ->
            check(sameRequestOwner(user, binding))
            val existing = tx.get(ref)
            if (existing.exists()) return@runTransaction readPending(existing, binding)
            // A preparing record is durable consent, not a cleanup authorization.
            // Only a trusted processor can validate Auth generation and promote it.
            tx.set(ref, mapOf(
                "schema" to 1L,
                "uid" to binding.uid,
                "createdAtMs" to binding.createdAtMs,
                "clientReceipt" to opaque,
                "state" to "preparing",
                "requestedAt" to FieldValue.serverTimestamp(),
            ))
            tx.set(receiptWrite, mapOf("state" to "in_process"))
            NativeSparkAcceptedErasure(opaque)
        }.await()
    }

    override suspend fun readCurrentPending(): NativeSparkAcceptedErasure? {
        val user = auth.currentUser ?: return null
        val binding = requestOwner(user) ?: return null
        val live = db.collection(JOBS).document(binding.operation).get(Source.SERVER).await()
        val accepted = readPending(live, binding) ?: return null
        val receipt = db.collection(RECEIPTS).document(accepted.receipt).get(Source.SERVER).await()
        return accepted.takeIf {
            sameRequestOwner(user, binding) &&
                !receipt.metadata.isFromCache && receipt.data == mapOf("state" to "in_process")
        }
    }

    override fun fenceOrdinaryUse() = fenceCommunityAccess()

    private fun readPending(snapshot: DocumentSnapshot, owner: SparkErasureOwner): NativeSparkAcceptedErasure? {
        if (!snapshot.exists() || snapshot.metadata.isFromCache || snapshot.id != owner.operation ||
            snapshot.getLong("schema") != 1L || snapshot.getString("uid") != owner.uid ||
            snapshot.getLong("createdAtMs") != owner.createdAtMs ||
            snapshot.getString("state") !in setOf("preparing", "requested", "active")
        ) return null
        return snapshot.getString("clientReceipt")?.takeIf(HEX::matches)?.let(::NativeSparkAcceptedErasure)
    }

    private fun readinessRef(binding: SparkErasureOwner) =
        db.collection(FirebaseSparkOwnerProgress.FENCES).document(binding.operation)

    private fun sealedReady(document: DocumentSnapshot, binding: SparkErasureOwner): Boolean =
        document.exists() && !document.metadata.isFromCache &&
            document.getLong("schema") == 1L &&
            document.getString("uid") == binding.uid &&
            document.getLong("createdAtMs") == binding.createdAtMs &&
            document.getString("operation") == binding.operation &&
            document.getString("state") == "ready" &&
            document.getString("writerFenceContract") == "pointify-native-erasure-all-writers-v1"

    internal companion object {
        const val JOBS = "communityAccountErasureOperations"
        const val RECEIPTS = "communityAccountErasureClientReceipts"
        val HEX = Regex("[a-f0-9]{64}")
    }
}

internal data class SparkErasureOwner(val uid: String, val createdAtMs: Long) {
    val operation: String get() = MessageDigest.getInstance("SHA-256")
        .digest("pointify-preview-erasure:$uid".toByteArray(Charsets.US_ASCII)).toHex()
}

// Consent is available to every authenticated account, including unverified email.
internal fun requestOwner(user: FirebaseUser): SparkErasureOwner? {
    val time = user.metadata?.creationTimestamp ?: return null
    if (time <= 0L || !Regex("[A-Za-z0-9_-]{1,128}").matches(user.uid)) return null
    return SparkErasureOwner(user.uid, time)
}

// Existing privileged cleanup stages retain the verified owner requirement.
internal fun owner(user: FirebaseUser): SparkErasureOwner? =
    if (user.isEmailVerified) requestOwner(user) else null

private fun ByteArray.toHex() =
    joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
