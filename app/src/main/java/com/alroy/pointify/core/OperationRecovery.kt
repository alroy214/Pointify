package com.alroy.pointify.core

import kotlinx.coroutines.CancellationException

/**
 * Recovery boundary for storage, Android platform and native-engine operations.
 * Their exception types are not a closed set. Report failures rather than
 * allowing them to escape the operation and strand the UI or native pointer.
 * Ordinary coroutine cancellation is rethrown. Non-cancellable rollback and
 * boot completion explicitly report cancellation as a failure instead.
 */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> recoverOperation(
    propagateCancellation: Boolean = true,
    onFailure: (Exception) -> T,
    action: () -> T
): T = try {
    action()
} catch (error: CancellationException) {
    if (propagateCancellation) throw error
    onFailure(error)
} catch (error: Exception) {
    onFailure(error)
}
