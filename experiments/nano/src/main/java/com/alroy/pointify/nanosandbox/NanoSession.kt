package com.alroy.pointify.nanosandbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

sealed interface NanoState {
    data object Checking : NanoState
    data class Ready(val modelName: String) : NanoState
    data object Unavailable : NanoState
    data object DownloadRequired : NanoState
    data class Downloading(val bytes: Long? = null, val owned: Boolean = false) : NanoState
    data object Generating : NanoState
    data object InvalidCandidate : NanoState
    data object Cancelled : NanoState
    data object Failed : NanoState
}

data class NanoSnapshot(
    val state: NanoState = NanoState.Checking,
    val candidate: CursorCandidate? = null,
)

/** Single caller/operation at a time; Activity owns job serialization and lifecycle. */
class NanoSession(private val provider: NanoProvider) {
    private var snapshot = NanoSnapshot()

    suspend fun check(emit: (NanoSnapshot) -> Unit) = operation(emit) {
        publish(NanoState.Checking, emit)
        refresh(emit)
    }

    suspend fun download(emit: (NanoSnapshot) -> Unit) = operation(emit) {
        if (withTimeout(STATUS_TIMEOUT_MS) { provider.availability() } != Availability.DOWNLOADABLE) {
            refresh(emit)
            return@operation
        }
        publish(NanoState.Downloading(owned = true), emit)
        withTimeout(DOWNLOAD_TIMEOUT_MS) {
            provider.download { bytes ->
                publish(NanoState.Downloading(bytes.coerceAtLeast(0), owned = true), emit)
            }
        }
        refresh(emit)
    }

    suspend fun generate(description: String, emit: (NanoSnapshot) -> Unit) = operation(emit) {
        val prompt = CandidateParser.prompt(description)
        if (withTimeout(STATUS_TIMEOUT_MS) { provider.availability() } != Availability.READY) {
            refresh(emit)
            return@operation
        }
        publish(NanoState.Generating, emit)
        val raw = withTimeout(GENERATION_TIMEOUT_MS) { provider.generate(prompt) }
        currentCoroutineContext().ensureActive()
        val candidate = raw?.let(CandidateParser::parse)
        if (candidate == null) {
            publish(NanoState.InvalidCandidate, emit)
        } else {
            snapshot = snapshot.copy(candidate = candidate)
            refresh(emit)
        }
    }

    private suspend fun refresh(emit: (NanoSnapshot) -> Unit) {
        val state = withTimeout(STATUS_TIMEOUT_MS) {
            when (provider.availability()) {
                Availability.READY -> NanoState.Ready(provider.modelName())
                Availability.DOWNLOADABLE -> NanoState.DownloadRequired
                Availability.DOWNLOADING -> NanoState.Downloading()
                Availability.UNAVAILABLE -> NanoState.Unavailable
            }
        }
        currentCoroutineContext().ensureActive()
        publish(state, emit)
    }

    private fun publish(state: NanoState, emit: (NanoSnapshot) -> Unit) {
        snapshot = snapshot.copy(state = state)
        emit(snapshot)
    }

    private suspend fun operation(
        emit: (NanoSnapshot) -> Unit,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: TimeoutCancellationException) {
            publish(NanoState.Failed, emit)
        } catch (e: CancellationException) {
            publish(NanoState.Cancelled, emit)
            throw e
        } catch (e: Exception) {
            publish(NanoState.Failed, emit)
        }
    }

    private companion object {
        const val STATUS_TIMEOUT_MS = 30_000L
        const val GENERATION_TIMEOUT_MS = 60_000L
        const val DOWNLOAD_TIMEOUT_MS = 15 * 60_000L
    }
}
