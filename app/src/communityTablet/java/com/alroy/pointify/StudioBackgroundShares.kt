package com.alroy.pointify

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class StudioSharePhase(val label: Int) {
    Publishing(R.string.library_community_publishing),
    Published(R.string.library_community_published),
    Retry(R.string.library_community_share_failed),
    Verify(R.string.library_community_share_verify)
}

internal class StudioBackgroundShares {
    private data class Key(val uid: String?, val profile: SavedPointer)
    private val phases = mutableStateMapOf<Key, StudioSharePhase>()
    private val retries = mutableMapOf<Key, () -> Unit>()
    private val jobs = mutableMapOf<Key, Job>()
    private val attempts = mutableStateMapOf<Key, StudioShareAttempt>()

    fun phase(uid: String?, profile: SavedPointer): StudioSharePhase? = phases[key(uid, profile)]

    fun retry(uid: String?, profile: SavedPointer): (() -> Unit)? =
        retries[key(uid, profile)].takeIf { phase(uid, profile) == StudioSharePhase.Retry }

    /** A click is valid only for the same still-local attempt and profile. */
    fun cancelBeforeWrite(uid: String?, profile: SavedPointer): (() -> Unit)? {
        val key = key(uid, profile)
        val attempt = attempts[key] ?: return null
        if (!attempt.canCancel) return null
        return {
            val job = jobs[key]
            if (attempts[key] === attempt && job?.isActive == true && attempt.cancelBeforeWrite()) {
                job.cancel()
            }
        }
    }

    fun cancel() {
        jobs.values.toList().forEach { it.cancel() }
    }

    fun start(
        scope: CoroutineScope,
        uid: String?,
        profile: SavedPointer,
        send: suspend (() -> Unit) -> Unit
    ) {
        val key = key(uid, profile)
        if (phases[key] != null && phases[key] != StudioSharePhase.Retry) return
        phases[key] = StudioSharePhase.Publishing
        retries.remove(key)
        val attempt = StudioShareAttempt()
        attempts[key] = attempt
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                send(attempt::beforeWrite)
                if (attempt.userCancelled) {
                    phases.remove(key)
                } else {
                    phases[key] = StudioSharePhase.Published
                }
            } catch (e: CancellationException) {
                failed(key, attempt) { start(scope, uid, profile, send) }
                throw e
            } catch (_: Exception) {
                failed(key, attempt) { start(scope, uid, profile, send) }
            } finally {
                jobs.remove(key)
                attempts.remove(key)
            }
        }
        if (job.isActive) jobs[key] = job
    }

    private fun key(uid: String?, profile: SavedPointer): Key =
        Key(uid, if (profile.design.imageId == null) profile else profile.copy(name = ""))

    private fun failed(key: Key, attempt: StudioShareAttempt, retry: () -> Unit) {
        if (attempt.userCancelled) {
            phases.remove(key)
        } else {
            val wrote = attempt.remoteWriteStarted
            phases[key] = if (wrote) StudioSharePhase.Verify else StudioSharePhase.Retry
            if (!wrote) retries[key] = retry
        }
    }
}

private enum class StudioShareBoundary { Local, Remote, Cancelled }

private class StudioShareAttempt {
    private val boundary = mutableStateOf(StudioShareBoundary.Local)

    val canCancel: Boolean get() = boundary.value == StudioShareBoundary.Local
    val userCancelled: Boolean get() = boundary.value == StudioShareBoundary.Cancelled
    val remoteWriteStarted: Boolean get() = boundary.value == StudioShareBoundary.Remote

    @Synchronized
    fun beforeWrite() {
        if (userCancelled) throw CancellationException("Cancelled before sending to Community")
        boundary.value = StudioShareBoundary.Remote
    }

    @Synchronized
    fun cancelBeforeWrite(): Boolean {
        if (!canCancel) return false
        boundary.value = StudioShareBoundary.Cancelled
        return true
    }
}
