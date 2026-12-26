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
    Verify(R.string.library_community_share_verify),
    Hidden(R.string.library_community_hidden)
}

internal class StudioBackgroundShares {
    private data class Key(val uid: String?, val profile: SavedPointer)
    private val phases = mutableStateMapOf<Key, StudioSharePhase>()
    private val retries = mutableMapOf<Key, () -> Unit>()
    private val jobs = mutableMapOf<Key, Job>()
    private val attempts = mutableStateMapOf<Key, StudioShareAttempt>()

    fun phase(uid: String?, profile: SavedPointer): StudioSharePhase? =
        phases.entries.firstOrNull { (other, phase) ->
            other.uid == uid && other.profile.id == profile.id &&
                phase == StudioSharePhase.Publishing
        }?.value ?: phases[key(uid, profile)]

    fun retry(uid: String?, profile: SavedPointer): (() -> Unit)? =
        retries[key(uid, profile)].takeIf { phase(uid, profile) == StudioSharePhase.Retry }

    /** Same attempt only; after dispatch retain a cancel intent and await authoritative receipt. */
    fun cancelBeforeWrite(uid: String?, profile: SavedPointer): (() -> Unit)? {
        val key = key(uid, profile)
        val attempt = attempts[key]?.takeIf {
            phases[key] == StudioSharePhase.Publishing && it.canCancel
        } ?: return null
        return {
            if (attempts[key] === attempt) {
                val job = jobs[key]
                if (job?.isActive == true) {
                    if (attempt.requestCancel() && !attempt.remoteWriteStarted) job.cancel()
                } else if (phases[key] == StudioSharePhase.Published && attempt.requestCancel()) {
                    settleAfterAck(key, attempt)
                }
            }
        }
    }

    fun cancel() {
        attempts.clear()
        jobs.values.toList().forEach { it.cancel() }
    }

    fun start(
        scope: CoroutineScope,
        uid: String?,
        profile: SavedPointer,
        onRemoteCancel: (() -> Boolean)? = null,
        finishRemoteCancel: suspend () -> Boolean = { false },
        send: suspend (() -> Unit) -> Unit
    ) {
        val key = key(uid, profile)
        val current = phase(uid, profile)
        if (current != null && current != StudioSharePhase.Retry) return
        phases[key] = StudioSharePhase.Publishing
        retries.remove(key)
        val attempt = StudioShareAttempt(scope, onRemoteCancel, finishRemoteCancel)
        attempts[key] = attempt
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                send(attempt::beforeWrite)
                when {
                    attempt.userCancelled -> phases.remove(key)
                    attempt.remoteCancelled -> finishCancel(key, attempt)
                    else -> phases[key] = StudioSharePhase.Published
                }
            } catch (e: CancellationException) {
                failed(key, attempt) {
                    start(scope, uid, profile, onRemoteCancel, finishRemoteCancel, send)
                }
                throw e
            } catch (_: Exception) {
                failed(key, attempt) {
                    start(scope, uid, profile, onRemoteCancel, finishRemoteCancel, send)
                }
            } finally {
                jobs.remove(key)
                // A processing pop-up may have captured Cancel before the late ACK.
                // Retain only this exact latest receipt; no fresh published Cancel is offered.
                if (phases[key] != StudioSharePhase.Published || !attempt.canCancel) {
                    attempts.remove(key)
                }
            }
        }
        if (job.isActive) jobs[key] = job
    }

    private fun settleAfterAck(key: Key, attempt: StudioShareAttempt) {
        phases[key] = StudioSharePhase.Publishing
        val job = attempt.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                finishCancel(key, attempt)
            } catch (e: CancellationException) {
                phases[key] = StudioSharePhase.Verify
                throw e
            } catch (_: Exception) {
                phases[key] = StudioSharePhase.Verify
            } finally {
                jobs.remove(key)
                attempts.remove(key)
            }
        }
        if (job.isActive) jobs[key] = job
    }

    private suspend fun finishCancel(key: Key, attempt: StudioShareAttempt) {
        phases[key] = if (attempt.finishRemote()) {
            StudioSharePhase.Hidden
        } else {
            StudioSharePhase.Verify
        }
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

private enum class StudioShareBoundary { Local, Remote, Cancelled, RemoteCancelled }

private class StudioShareAttempt(
    val scope: CoroutineScope,
    private val onRemoteCancel: (() -> Boolean)?,
    private val finishRemoteCancel: suspend () -> Boolean
) {
    private val boundary = mutableStateOf(StudioShareBoundary.Local)
    private var intentPersisted = false

    val canCancel: Boolean get() = boundary.value == StudioShareBoundary.Local ||
        (boundary.value == StudioShareBoundary.Remote && onRemoteCancel != null)
    val userCancelled: Boolean get() = boundary.value == StudioShareBoundary.Cancelled
    val remoteCancelled: Boolean get() = boundary.value == StudioShareBoundary.RemoteCancelled
    val remoteWriteStarted: Boolean
        get() = boundary.value == StudioShareBoundary.Remote || remoteCancelled

    @Synchronized
    fun beforeWrite() {
        if (userCancelled) throw CancellationException("Cancelled before sending to Community")
        check(boundary.value == StudioShareBoundary.Local)
        boundary.value = StudioShareBoundary.Remote
    }

    @Synchronized
    fun requestCancel(): Boolean {
        if (!canCancel) return false
        val remote = boundary.value == StudioShareBoundary.Remote
        if (remote) {
            intentPersisted = runCatching { onRemoteCancel?.invoke() == true }.getOrDefault(false)
            boundary.value = StudioShareBoundary.RemoteCancelled
        } else {
            boundary.value = StudioShareBoundary.Cancelled
        }
        return true
    }

    suspend fun finishRemote(): Boolean = intentPersisted && finishRemoteCancel()
}
