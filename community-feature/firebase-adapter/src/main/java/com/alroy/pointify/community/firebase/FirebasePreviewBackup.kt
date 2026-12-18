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
    private val host: VerifiedCommunityBackupLease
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

    fun isCurrent(identity: VerifiedCommunityBackupIdentity): Boolean = !closed &&
        host.isCurrent(
            identity,
            auth.currentUser?.let {
                AccountIdentity(it.uid, it.isEmailVerified)
            }
        )

    /** Current verified Firebase identity; never derived from user-supplied backup bytes. */
    fun accountIncarnation(
        session: VerifiedCommunityBackupIdentity
    ): FirebaseBackupAccountIncarnation? {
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

    suspend fun review(session: VerifiedCommunityBackupIdentity): FirebasePreviewBackupSnapshot? =
        reviewLeaf(session, FirebaseBackupLeaf.Current)

    suspend fun reviewNamedProfiles(
        session: VerifiedCommunityBackupIdentity
    ): FirebasePreviewBackupSnapshot? = reviewLeaf(session, FirebaseBackupLeaf.Named)

    /** Called only after the owner explicitly starts named sync and a server review found no bank. */
    suspend fun enrollNamedProfiles(session: VerifiedCommunityBackupIdentity): Boolean {
        val user = auth.currentUser ?: return false
        val generation = accountIncarnation(session) ?: return false
        fun current() = auth.currentUser === user && isCurrent(session) && accountIncarnation(session) == generation
        val token = user.getIdToken(true).await().token
        return token != null && current() && PreviewNamedGenerationEnrollment().enroll(token, ::current)
    }

    private suspend fun reviewLeaf(
        session: VerifiedCommunityBackupIdentity,
        leaf: FirebaseBackupLeaf
    ): FirebasePreviewBackupSnapshot? {
        val createdAt = createdAt(session, leaf)
        val snapshot = target(uid(session), leaf).get(Source.SERVER).await()
        check(isCurrent(session)) { "Account changed" }
        val version = snapshot.version(leaf, createdAt) ?: return null
        val bytes = checkNotNull(snapshot.getBlob("payload")).toBytes()
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        return FirebasePreviewBackupSnapshot(Revision(this, session, leaf, version), bytes)
    }

    suspend fun save(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision?,
        bytes: ByteArray
    ) {
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        change(
            session,
            expectedRevision,
            Blob.fromBytes(bytes.copyOf()),
            FirebaseBackupLeaf.Current
        )
    }

    suspend fun saveNamedProfiles(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision?,
        bytes: ByteArray,
        stillSelected: () -> Boolean
    ) {
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        change(
            session,
            expectedRevision,
            Blob.fromBytes(bytes.copyOf()),
            FirebaseBackupLeaf.Named,
            stillSelected
        )
    }

    suspend fun delete(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision
    ) {
        change(session, expectedRevision, null, FirebaseBackupLeaf.Current)
    }

    private suspend fun change(
        session: VerifiedCommunityBackupIdentity,
        expectedRevision: FirebasePreviewBackupRevision?,
        bytes: Blob?,
        leaf: FirebaseBackupLeaf,
        stillSelected: () -> Boolean = { true }
    ) {
        val expected = expectedRevision?.let {
            check(it is Revision && it.owner === this && it.session === session && it.leaf == leaf)
            it.version
        }
        val createdAt = createdAt(session, leaf)
        val document = target(uid(session), leaf)
        firestore.runTransaction { transaction ->
            check(isCurrent(session) && stillSelected()) { "Account or profile changed" }
            val current = transaction.get(document).version(leaf, createdAt)
            check(isCurrent(session) && stillSelected()) { "Account or profile changed" }
            if (current != expected) throw FirebaseBackupRevisionConflict()
            if (bytes == null) {
                transaction.delete(document)
            } else {
                transaction.set(
                    document,
                    buildMap {
                        put("schema", leaf.schema)
                        put("revision", Math.addExact(current?.number ?: 0L, 1L))
                        put("payload", bytes)
                        put("updatedAt", FieldValue.serverTimestamp())
                        createdAt?.let { put("accountCreatedAtMs", it) }
                    }
                )
            }
            true
        }.await()
        check(isCurrent(session)) { "Account changed" }
    }

    private fun target(uid: String, leaf: FirebaseBackupLeaf) = firestore
        .collection("pointifyPrivateBackups").document(uid)
        .collection("snapshots").document(leaf.path)

    private fun createdAt(
        session: VerifiedCommunityBackupIdentity,
        leaf: FirebaseBackupLeaf
    ): Long? = if (leaf ==
        FirebaseBackupLeaf.Named
    ) {
        checkNotNull(accountIncarnation(session)).createdAtMillis
    } else {
        null
    }

    private fun DocumentSnapshot.version(leaf: FirebaseBackupLeaf, creation: Long?): Version? {
        if (!exists()) return null
        require(getLong("schema") == leaf.schema && getLong("accountCreatedAtMs") == creation)
        val revision = checkNotNull(getLong("revision"))
        require(revision >= 1)
        return Version(revision, checkNotNull(getTimestamp("updatedAt")))
    }

    private data class Version(val number: Long, val updatedAt: Timestamp)

    private class Revision(
        val owner: FirebasePreviewBackup,
        val session: VerifiedCommunityBackupIdentity,
        val leaf: FirebaseBackupLeaf,
        val version: Version
    ) : FirebasePreviewBackupRevision
}

internal enum class FirebaseBackupLeaf(val path: String, val schema: Long) {
    Current("current", 1L),
    Named("named", 2L)
}

const val MAX_CLOUD_BACKUP_BYTES = 768 * 1024

interface FirebasePreviewBackupRevision

data class FirebasePreviewBackupSnapshot(
    val revision: FirebasePreviewBackupRevision,
    val bytes: ByteArray
)

data class FirebaseBackupAccountIncarnation(val uid: String, val createdAtMillis: Long)

class FirebaseBackupRevisionConflict internal constructor() : IllegalStateException("Backup changed; review again")
