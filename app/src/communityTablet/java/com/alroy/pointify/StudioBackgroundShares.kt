package com.alroy.pointify

import androidx.compose.runtime.mutableStateMapOf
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

    fun phase(uid: String?, profile: SavedPointer): StudioSharePhase? = phases[key(uid, profile)]

    fun retry(uid: String?, profile: SavedPointer): (() -> Unit)? =
        retries[key(uid, profile)].takeIf { phase(uid, profile) == StudioSharePhase.Retry }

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
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var wrote = false
            try {
                send { wrote = true }
                phases[key] = StudioSharePhase.Published
            } catch (e: CancellationException) {
                failed(key, wrote) { start(scope, uid, profile, send) }
                throw e
            } catch (_: Exception) {
                failed(key, wrote) { start(scope, uid, profile, send) }
            } finally {
                jobs.remove(key)
            }
        }
        if (job.isActive) jobs[key] = job
    }

    private fun key(uid: String?, profile: SavedPointer): Key =
        Key(uid, if (profile.design.imageId == null) profile else profile.copy(name = ""))

    private fun failed(key: Key, wrote: Boolean, retry: () -> Unit) {
        phases[key] = if (wrote) StudioSharePhase.Verify else StudioSharePhase.Retry
        if (!wrote) retries[key] = retry
    }
}
