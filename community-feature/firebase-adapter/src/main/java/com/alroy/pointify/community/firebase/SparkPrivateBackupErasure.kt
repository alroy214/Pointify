package com.alroy.pointify.community.firebase

import java.time.Instant

/** One canonical Firestore leaf only. Never a success signal for account erasure. */
internal class SparkPrivateBackupErasure(
    private val port: Port,
) {
    interface Port {
        /** Must be proved by the authenticated Firebase backend, not client UI state. */
        suspend fun readFence(): Fence
        /** A fresh online metadata-only lookup. Permission errors must throw, not return null. */
        suspend fun readBackupVersion(): Instant?
        /** Exact online delete conditioned on Firestore updateTime. */
        suspend fun removeBackup(version: Instant)
    }

    data class Fence(val uid: String, val accountCreatedAtMillis: Long, val jobId: String)

    enum class Phase {
        PrivateBackupAbsent,
        ReconcileRequired,
    }

    suspend fun run(expectedFence: Fence): Phase {
        if (!UID.matches(expectedFence.uid) || expectedFence.accountCreatedAtMillis <= 0L ||
            !JOB_ID.matches(expectedFence.jobId)
        ) return Phase.ReconcileRequired
        return try {
            if (port.readFence() != expectedFence) return Phase.ReconcileRequired
            val version = port.readBackupVersion()
            if (version != null) {
                if (port.readFence() != expectedFence) return Phase.ReconcileRequired
                port.removeBackup(version)
            }
            if (port.readBackupVersion() != null || port.readFence() != expectedFence) {
                Phase.ReconcileRequired
            } else {
                Phase.PrivateBackupAbsent
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A lost acknowledgement can be reconciled only with another fresh
            // bounded read. The caller retains the same durable erasure job.
            Phase.ReconcileRequired
        }
    }

    private companion object {
        val UID = Regex("[A-Za-z0-9_-]{1,128}")
        val JOB_ID = Regex("[a-f0-9]{64}")
    }
}
