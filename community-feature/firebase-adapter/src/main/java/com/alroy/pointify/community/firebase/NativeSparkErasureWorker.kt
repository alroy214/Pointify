package com.alroy.pointify.community.firebase

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import androidx.work.await

/**
 * Stable application-level binding; WorkManager may create the worker before the
 * Community screen or Firebase host exists. Only a fully configured Preview
 * Firebase provider should implement this. No token or account secret is stored
 * in WorkManager, and the worker cannot fall back to another service or account.
 */
interface NativeSparkErasureWorkerOwner {
    suspend fun processAcceptedSparkErasure(receipt: String): NativeSparkWorkOutcome
}

enum class NativeSparkWorkOutcome {
    MoreWorkOrUnresolved,
    NeedsFreshConfirmation,
    AuthDeletionAcknowledged,
    // The provider must obtain independent, server-side terminal verification.
    VerifiedTerminal,
}

class NativeSparkErasureWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val receipt = inputData.getString(RECEIPT_KEY) ?: return Result.failure()
        if (!RECEIPT.matches(receipt)) return Result.failure()
        val owner = applicationContext as? NativeSparkErasureWorkerOwner ?: return Result.failure()
        return try {
            when (owner.processAcceptedSparkErasure(receipt)) {
                NativeSparkWorkOutcome.MoreWorkOrUnresolved -> Result.retry()
                NativeSparkWorkOutcome.NeedsFreshConfirmation -> Result.failure()
                NativeSparkWorkOutcome.AuthDeletionAcknowledged,
                NativeSparkWorkOutcome.VerifiedTerminal -> Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    internal companion object {
        private const val RECEIPT_KEY = "opaque_receipt"
        internal val RECEIPT = Regex("[a-f0-9]{64}")

        /** WorkManager SQLite owns scheduling/retry across restarts. One job per receipt. */
        suspend fun enqueue(context: Context, receipt: String, replace: Boolean = false) {
            require(RECEIPT.matches(receipt))
            val request = OneTimeWorkRequestBuilder<NativeSparkErasureWorker>()
                .setInputData(workDataOf(RECEIPT_KEY to receipt))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            val fingerprint = MessageDigest.getInstance("SHA-256")
                .digest(receipt.toByteArray(Charsets.US_ASCII))
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "pointify.spark.erasure.$fingerprint",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            ).await()
        }
    }
}
