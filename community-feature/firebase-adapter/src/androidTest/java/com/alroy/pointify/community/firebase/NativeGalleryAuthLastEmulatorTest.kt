package com.alroy.pointify.community.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeGalleryAuthLastEmulatorTest {
    private enum class Case { Complete, Pending, WrongReceipt, Unavailable, StaleContract, SwitchAccount, CachedProof, Legacy }
    @Test fun schema2DeletesAuthOnlyAfterFreshRetirementAndAbsence() = exercise(Case.Complete)
    @Test fun pendingNeverDeletesAuth() = exercise(Case.Pending)
    @Test fun wrongReceiptNeverDeletesAuth() = exercise(Case.WrongReceipt)
    @Test fun unavailableNeverDeletesAuth() = exercise(Case.Unavailable)
    @Test fun changedContractNeverDeletesAuth() = exercise(Case.StaleContract)
    @Test fun switchedAccountNeverDeletesEitherAuth() = exercise(Case.SwitchAccount)
    @Test fun cachedProofNeverDeletesAuth() = exercise(Case.CachedProof)
    @Test fun schema1DoesNotRequireRetirementEndpoint() = exercise(Case.Legacy)

    private fun exercise(case: Case) = runBlocking {
        val owner = DemoAccount.create()
        val peer = DemoAccount.create()
        try {
            val receipt = UUID.randomUUID().toString().replace("-", "").repeat(2)
            val acknowledgement = NativeSparkLocalAuthAcknowledgement(InstrumentationRegistry.getInstrumentation().targetContext)
            assertFalse(acknowledgement.contains(receipt))
            owner.seed(case == Case.Legacy, receipt)
            peer.seed(false, receipt)
            val stages = EmulatorSteps(owner, peer, case, acknowledgement)
            val result = runNativeGalleryErasureProcess(receipt, stages)
            val successful = case == Case.Complete || case == Case.Legacy
            assertEquals(if (successful) NativeSparkWorkOutcome.AuthDeletionAcknowledged
                else NativeSparkWorkOutcome.MoreWorkOrUnresolved, result)
            assertEquals(successful, acknowledgement.contains(receipt))
            verifyStages(case, stages, owner, peer)
        } finally {
            owner.close()
            peer.close()
        }
    }

    private suspend fun verifyStages(case: Case, stages: EmulatorSteps, owner: DemoAccount, peer: DemoAccount) {
        if (case == Case.Complete || case == Case.Legacy) {
            val expected = listOf("snapshot", "contract", "markers", "retirement-1", "slots-delete", "snapshot",
                "contract", "slots-absent", "cleanup", "snapshot", "inventory-absent", "slots-absent",
                "markers", "contract", "retirement-2", "auth-delete", "ack")
            assertEquals(if (case == Case.Legacy) expected.filterNot { it.startsWith("retirement-") } else expected, stages.events)
            assertNull(owner.auth.currentUser)
            assertTrue(stages.deleted)
            val failure = runCatching { owner.auth.signInWithEmailAndPassword(owner.email, PASSWORD).await() }.exceptionOrNull()
            assertTrue(failure is FirebaseAuthInvalidUserException || failure is FirebaseAuthInvalidCredentialsException)
        } else {
            assertFalse(stages.deleted)
            assertFalse(stages.events.contains("auth-delete"))
            assertFalse(stages.events.contains("ack"))
            assertEquals(owner.uid, owner.auth.signInWithEmailAndPassword(owner.email, PASSWORD).await().user?.uid)
        }
        assertEquals(peer.uid, peer.auth.currentUser?.uid)
        assertTrue(peer.doc("inventory").get(Source.SERVER).await().exists())
        assertTrue(peer.doc("slots").get(Source.SERVER).await().exists())
        assertEquals(peer.uid, peer.auth.signInWithEmailAndPassword(peer.email, PASSWORD).await().user?.uid)
    }

    private data class Snapshot(val uid: String, val generation: Long, val receipt: String)

    /** Disposable demo account only. Production port does not expose a configurable URL. */
    private class EmulatorSteps(
        private val owner: DemoAccount,
        private val peer: DemoAccount,
        private val case: Case,
        private val acknowledgement: NativeSparkLocalAuthAcknowledgement,
    ) : NativeGalleryErasureSteps<Snapshot> {
        val events = mutableListOf<String>()
        var deleted = false
            private set
        private var snapshots = 0
        private var retirements = 0

        override suspend fun snapshot(receipt: String): Snapshot? {
            events += "snapshot"
            snapshots++
            val user = owner.auth.currentUser ?: return null
            val observed = owner.db.collection("nativeAuthLastFixtures").document(user.uid).collection("proof").document("receipt")
                .get(Source.SERVER).await()
            if (observed.metadata.isFromCache || observed.getString("receipt") != receipt) return null
            return Snapshot(user.uid, user.metadata?.creationTimestamp ?: return null, receipt)
        }
        override fun sameOwner(first: Snapshot, current: Snapshot) = first == current
        override suspend fun contract(binding: Snapshot): NativeGalleryDeletionContract? {
            events += "contract"
            val source = if (case == Case.CachedProof && snapshots == 3) Source.CACHE else Source.SERVER
            val row = owner.doc("contract").get(source).await()
            if (source == Source.CACHE) assertTrue(row.metadata.isFromCache)
            if (row.metadata.isFromCache) return null
            return nativeGalleryDeletionContract(row.data)
        }
        override suspend fun markers(binding: Snapshot): Boolean {
            events += "markers"
            return owner.doc("markers").get(Source.SERVER).await().let { !it.metadata.isFromCache && it.getBoolean("paired") == true }
        }
        override suspend fun retired(binding: Snapshot, contract: NativeGalleryDeletionContract): Boolean {
            if (contract == NativeGalleryDeletionContract.Legacy) return true
            retirements++
            events += "retirement-$retirements"
            val hash = MessageDigest.getInstance("SHA-256").digest(binding.receipt.toByteArray(Charsets.US_ASCII))
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val response = if (retirements == 2 && case == Case.Pending) "pending" else "complete"
            val digest = if (retirements == 2 && case == Case.WrongReceipt) "0".repeat(64) else hash
            val status = if (retirements == 2 && case == Case.Unavailable) 503 else 200
            return nativeGalleryCompletionMatches(status, "application/json",
                """{"status":"$response","receiptSha256":"$digest"}""".toByteArray(Charsets.US_ASCII), binding.receipt)
        }
        override suspend fun clearSlots(binding: Snapshot): Boolean {
            events += "slots-delete"
            owner.doc("slots").delete().await()
            return true
        }
        override suspend fun slotsAbsent(binding: Snapshot): Boolean {
            events += "slots-absent"
            return owner.doc("slots").get(Source.SERVER).await().let { !it.metadata.isFromCache && !it.exists() }
        }
        override suspend fun cleanInventory(binding: Snapshot, contract: NativeGalleryDeletionContract): Boolean {
            events += "cleanup"
            owner.doc("inventory").delete().await()
            if (case == Case.StaleContract) owner.doc("contract").set(legacyFields()).await()
            if (case == Case.SwitchAccount) owner.auth.signInWithEmailAndPassword(peer.email, PASSWORD).await()
            return true
        }
        override suspend fun inventoryAbsent(binding: Snapshot, contract: NativeGalleryDeletionContract): Boolean {
            events += "inventory-absent"
            val row = owner.doc("inventory").get(Source.SERVER).await()
            return !row.metadata.isFromCache && !row.exists()
        }
        override suspend fun deleteAuthLast(binding: Snapshot): NativeSparkWorkOutcome {
            val user = owner.auth.currentUser ?: return NativeSparkWorkOutcome.MoreWorkOrUnresolved
            if (user.uid != binding.uid || user.metadata?.creationTimestamp != binding.generation) {
                return NativeSparkWorkOutcome.MoreWorkOrUnresolved
            }
            events += "auth-delete"
            user.delete().await()
            deleted = true
            if (!acknowledgement.record(binding.receipt)) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
            events += "ack"
            return NativeSparkWorkOutcome.AuthDeletionAcknowledged
        }
    }

    private class DemoAccount(val app: FirebaseApp, val auth: FirebaseAuth, val db: FirebaseFirestore, val email: String, val uid: String) {
        fun doc(name: String) = db.collection("nativeAuthLastFixtures").document(uid).collection("proof").document(name)
        suspend fun seed(legacy: Boolean, receipt: String) {
            doc("receipt").set(mapOf("receipt" to receipt)).await()
            doc("contract").set(if (legacy) legacyFields() else galleryFields()).await()
            doc("markers").set(mapOf("paired" to true)).await()
            doc("slots").set(mapOf("owned" to true)).await()
            doc("inventory").set(mapOf("owned" to true)).await()
        }
        fun close() = app.delete()
        companion object {
            suspend fun create(): DemoAccount {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val host = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost") ?: "10.0.2.2"
                require(host == "10.0.2.2" || host == "127.0.0.1")
                val id = UUID.randomUUID().toString()
                val app = FirebaseApp.initializeApp(instrumentation.targetContext, FirebaseOptions.Builder()
                    .setProjectId("demo-pointify-native-authlast").setApplicationId("1:1234567890:android:1234567890abcdef")
                    .setApiKey("fake-demo-key").build(), "authlast-$id")
                val auth = FirebaseAuth.getInstance(app).also { it.useEmulator(host, 9099) }
                val db = FirebaseFirestore.getInstance(app).also { it.useEmulator(host, 8080) }
                val email = "$id@demo.invalid"
                val user = requireNotNull(auth.createUserWithEmailAndPassword(email, PASSWORD).await().user)
                return DemoAccount(app, auth, db, email, user.uid)
            }
        }
    }

    companion object {
        private const val PASSWORD = "Demo-Only-Authlast-2027!"
        private fun legacyFields() = mapOf("schema" to 1L, "ownerIndexVersion" to 1L, "writerFenceVersion" to 1L,
            "publicReaderVersion" to 1L)
        private fun galleryFields() = mapOf("schema" to 2L, "ownerIndexVersion" to 1L, "writerFenceVersion" to 2L,
            "publicReaderVersion" to 2L, "galleryRetirementVersion" to 1L)
    }
}
