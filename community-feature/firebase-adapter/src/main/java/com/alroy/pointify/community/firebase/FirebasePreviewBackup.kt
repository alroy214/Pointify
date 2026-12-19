package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await

/** Preview-only server backup. The host issues a fresh opaque lease on identity transition. */
class FirebasePreviewBackup internal constructor(
    app: FirebaseApp,
    private val host: VerifiedCommunityBackupLease,
) {
    private val firestore: FirebaseFirestore
    private val auth: FirebaseAuth
    @Volatile private var closed = false
    val identity: StateFlow<VerifiedCommunityBackupIdentity?> get() = host.identity

    init {
        requireLiveApp(app, FirebaseEnvironment.PREVIEW)
        firestore = FirebaseFirestore.getInstance(app)
        requireLiveFirestore(firestore)
        auth = FirebaseAuth.getInstance(app)
    }

    internal fun close() {
        closed = true
    }

    fun isCurrent(identity: VerifiedCommunityBackupIdentity): Boolean =
        !closed && host.isCurrent(identity, auth.currentUser?.let { AccountIdentity(it.uid, it.isEmailVerified) })

    /** Current verified Firebase identity; never derived from user-supplied backup bytes. */
    fun accountIncarnation(session: VerifiedCommunityBackupIdentity): FirebaseBackupAccountIncarnation? {
        val user = auth.currentUser
        val creation = user?.metadata?.creationTimestamp ?: 0L
        return if (user != null && creation > 0L && user.uid == session.uid && isCurrent(session)) {
            FirebaseBackupAccountIncarnation(user.uid, creation)
        } else {
            null
        }
    }

    private fun uid(identity: VerifiedCommunityBackupIdentity): String {
        check(isCurrent(identity)) { "Account changed" }
        return identity.uid
    }

    suspend fun review(session: VerifiedCommunityBackupIdentity): FirebasePreviewBackupSnapshot? {
        val snapshot = target(uid(session)).get(Source.SERVER).await()
        check(isCurrent(session)) { "Account changed" }
        val version = snapshot.version() ?: return null
        val bytes = checkNotNull(snapshot.getBlob("payload")).toBytes()
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        return FirebasePreviewBackupSnapshot(Revision(this, session, version), bytes)
    }

    suspend fun save(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision?,
        bytes: ByteArray
    ) {
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        change(session, expectedRevision, Blob.fromBytes(bytes.copyOf()))
    }

    suspend fun delete(session: VerifiedCommunityBackupIdentity, expectedRevision: FirebasePreviewBackupRevision) {
        change(session, expectedRevision, null)
    }

    private suspend fun change(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision?,
        bytes: Blob?
    ) {
        val expected = expectedRevision?.let {
            check(it is Revision && it.owner === this && it.session === session)
            it.version
        }
        val document = target(uid(session))
        firestore.runTransaction { transaction ->
            check(isCurrent(session)) { "Account changed" }
            val current = transaction.get(document).version()
            check(isCurrent(session)) { "Account changed" }
            check(current == expected) { "Backup changed; review again" }
            if (bytes == null) {
                transaction.delete(document)
            } else {
                transaction.set(
                    document,
                    mapOf(
                        "schema" to 1L,
                        "revision" to Math.addExact(current?.number ?: 0L, 1L),
                        "payload" to bytes,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            true
        }.await()
        check(isCurrent(session)) { "Account changed" }
    }

    private fun target(uid: String) = firestore
        .collection("pointifyPrivateBackups").document(uid)
        .collection("snapshots").document("current")

    private fun DocumentSnapshot.version(): Version? {
        if (!exists()) return null
        require(getLong("schema") == 1L)
        val revision = checkNotNull(getLong("revision"))
        require(revision >= 1)
        return Version(revision, checkNotNull(getTimestamp("updatedAt")))
    }

    private data class Version(val number: Long, val updatedAt: Timestamp)

    private class Revision(
        val owner: FirebasePreviewBackup,
        val session: VerifiedCommunityBackupIdentity,
        val version: Version
    ) : FirebasePreviewBackupRevision
}

const val MAX_CLOUD_BACKUP_BYTES = 768 * 1024

interface FirebasePreviewBackupRevision

data class FirebasePreviewBackupSnapshot(val revision: FirebasePreviewBackupRevision, val bytes: ByteArray)

data class FirebaseBackupAccountIncarnation(val uid: String, val createdAtMillis: Long)
