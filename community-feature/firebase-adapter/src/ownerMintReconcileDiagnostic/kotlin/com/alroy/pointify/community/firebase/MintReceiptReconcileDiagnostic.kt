package com.alroy.pointify.community.firebase

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** Debug-only one-shot recovery for the already-public Mint receipt. No Studio or owner writes. */
object MintReceiptReconcileDiagnostic {
    private const val SLOT = "5"
    private const val HANDLE = "pixel_otter_0260"
    private const val ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
    private val fields = setOf("shape", "fill", "outline", "size", "stroke", "opacity", "x", "y")

    private fun exactVector(row: DocumentSnapshot): Boolean {
        val pointer = row.get("pointer") as? Map<*, *> ?: return false
        fun number(key: String): Number? = pointer[key] as? Number
        return pointer.keys == fields && pointer["shape"] == "ClassicArrow" &&
            number("fill")?.toLong() == 0xff222b30.toInt().toLong() &&
            number("outline")?.toLong() == 0xff86c8ab.toInt().toLong() &&
            number("size")?.toFloat() == 34f && number("stroke")?.toFloat() == 2.4f &&
            number("opacity")?.toFloat() == 1f && number("x")?.toFloat() == 0.18f &&
            number("y")?.toFloat() == 0.10f
    }

    suspend fun reconcileExistingMint(target: Context, config: CommunityFirebaseConfig) {
        var stage = "session"
        try {
            val environment = FirebaseEnvironment.PREVIEW
            check(target.packageName == environment.packageName)
            val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
            check(app.options.projectId == "pointify-community-preview")
            val auth = FirebaseAuth.getInstance(app)
            val owner = checkNotNull(auth.currentUser)
            val uid = owner.uid
            val generation = checkNotNull(owner.metadata).creationTimestamp
            check(generation > 0 && owner.isEmailVerified)
            fun sameOwner() {
                val current = checkNotNull(auth.currentUser)
                check(current.uid == uid && current.isEmailVerified &&
                    current.metadata?.creationTimestamp == generation)
            }
            val db = FirebaseFirestore.getInstance(app)
            val profile = db.collection("profiles").document(uid).get(Source.SERVER).await()
            check(profile.exists() && !profile.metadata.isFromCache && !profile.metadata.hasPendingWrites())
            check(profile.getString("handle") == HANDLE && profile.getString("displayName") == HANDLE)
            sameOwner()
            stage = "public-proof"
            suspend fun publishedRow(): DocumentSnapshot {
                // The query is limited to this verified owner's exact public Regular slot;
                // it cannot select a hidden or draft record, nor read any owner inventory.
                val rows = db.collection("designs").whereEqualTo("status", "published")
                    .whereEqualTo("ownerUid", uid).whereEqualTo("slot", SLOT)
                    .whereEqualTo("hasImage", false).limit(2).get(Source.SERVER).await()
                check(!rows.metadata.isFromCache && !rows.metadata.hasPendingWrites())
                val row = rows.documents.single()
                check(row.exists() && !row.metadata.isFromCache && !row.metadata.hasPendingWrites())
                check(row.id == uid + "_" + SLOT && row.getString("ownerUid") == uid &&
                    row.getString("status") == "published" && row.getString("slot") == SLOT &&
                    row.getBoolean("hasImage") == false && row.getLong("version") == 1L &&
                    row.getTimestamp("publishedAt") != null && exactVector(row))
                sameOwner()
                return row
            }
            val before = publishedRow()
            val created = checkNotNull(before.getTimestamp("createdAt"))
            val incarnation = "${created.seconds}:${created.nanoseconds}"
            check(incarnation.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})")))
            val beforeData = checkNotNull(before.data)
            println("mint-reconcile-public-proof=verified")
            stage = "owner-reconcile"
            val client = ExpertRecipePublicationClient(URI(ORIGIN)) {
                sameOwner()
                val current = checkNotNull(auth.currentUser)
                val token = checkNotNull(current.getIdToken(false).await().token)
                sameOwner()
                uid to token
            }
            // Exactly one existing-owner delivery reconcile. No finalize, create, hide, restore or retry.
            val result = client.reconcileRegularVisibility(CommittedRegularVisibility(SLOT.toInt(), incarnation), uid)
            sameOwner()
            println("mint-reconcile-route=" + when (result) {
                RegularFinalizationResult.READY -> "ready"
                RegularFinalizationResult.RETRY -> "retry"
                RegularFinalizationResult.STOP -> "stop"
            })
            stage = "public-reread"
            val after = publishedRow()
            check(after.id == before.id && after.getTimestamp("createdAt") == created && after.data == beforeData)
            println("mint-reconcile-public-row=unchanged")
            check(result == RegularFinalizationResult.READY)
            // READY is route reconciliation only; actual dispatch acceptance is the Render diagnostic.
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error("Mint existing receipt diagnostic stopped at " + stage + "; no cursor publish or visibility action.")
        }
    }
}
