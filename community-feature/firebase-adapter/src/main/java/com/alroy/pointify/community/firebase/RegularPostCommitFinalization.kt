package com.alroy.pointify.community.firebase

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

internal data class CommittedRegularPublication(val slot: Int, val candidateNonce: String) {
    init {
        require(slot in 1..10 && candidateNonce.matches(Regex("[0-9a-f]{64}")))
    }
}

/** Only the reviewed authenticated route and nonce are ever placed on the wire. */
internal fun CommittedRegularPublication.finalizationPath(): String = "regular/slots/$slot/finalize"
internal fun CommittedRegularPublication.finalizationBody() =
    org.json.JSONObject().put("candidateNonce", candidateNonce)

internal enum class RegularFinalizationResult { READY, RETRY, STOP }

/** No disk queue, no rollback and at most one replay of the exact committed nonce. */
internal suspend fun finalizeRegularAfterCommit(
    publication: CommittedRegularPublication,
    owner: String,
    submit: suspend (CommittedRegularPublication, String) -> RegularFinalizationResult,
    pause: suspend () -> Unit = { delay(350) },
) {
    repeat(2) { attempt ->
        val result = try {
            submit(publication, owner)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            RegularFinalizationResult.RETRY
        } catch (_: Exception) {
            // Expired/replaced session, invalid response, unsupported route or permission change.
            RegularFinalizationResult.STOP
        }
        if (result != RegularFinalizationResult.RETRY || attempt == 1) return
        pause()
    }
}

internal suspend fun commitRegularWithFinalization(
    scope: CoroutineScope,
    owner: String,
    submit: (suspend (CommittedRegularPublication, String) -> RegularFinalizationResult)?,
    commit: suspend () -> CommittedRegularPublication,
) {
    val published = commit() // Firestore success only; never call from inside a retried transaction.
    if (submit != null) scope.launch { finalizeRegularAfterCommit(published, owner, submit) }
}
