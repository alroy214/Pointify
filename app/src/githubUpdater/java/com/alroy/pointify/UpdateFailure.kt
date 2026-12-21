package com.alroy.pointify

import java.io.IOException

/** Fixed diagnostic codes only. Never include a URL, path, signer, or exception message. */
internal enum class UpdateFailure {
    TARGET_CHANGED, ENQUEUE, DOWNLOAD_ROW_MISSING, DOWNLOAD_REJECTED, DOWNLOAD_RATE_LIMITED,
    SIZE_MISMATCH, DIGEST_MISMATCH, CACHE_PREPARE, DESCRIPTOR_OPEN, COPY, CACHE_SYNC,
    ARCHIVE_READ, PACKAGE_MISMATCH, VERSION_MISMATCH, SIGNER_MISMATCH, CACHE_PROMOTE, CLEANUP,
    TRANSFER_STATE, TRANSFER_NOTICE, UNEXPECTED_IO, UNEXPECTED_SECURITY, UNEXPECTED_ARGUMENT
}

internal class UpdateFailed(val failure: UpdateFailure) : IOException()

internal inline fun <T> updateStep(failure: UpdateFailure, step: () -> T): T = try {
    step()
} catch (e: UpdateFailed) {
    throw e
} catch (_: IOException) {
    throw UpdateFailed(failure)
} catch (_: SecurityException) {
    throw UpdateFailed(failure)
} catch (_: IllegalArgumentException) {
    throw UpdateFailed(failure)
}

internal object UpdateMissingRowPolicy {
    private const val WAIT_MILLIS = 3_000L

    fun shouldWait(enqueuedAt: Long, now: Long): Boolean =
        enqueuedAt >= 0 && now >= enqueuedAt && now - enqueuedAt < WAIT_MILLIS
}
