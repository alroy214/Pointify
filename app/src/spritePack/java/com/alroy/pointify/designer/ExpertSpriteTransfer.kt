package com.alroy.pointify.designer

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ExpertTransferState { IDLE, ACTIVE, PAUSED, READY, NO_SPACE, FAILED }

internal data class ExpertTransferStatus(val state: ExpertTransferState, val bytes: Long = 0L)

internal enum class ExpertSystemState { ACTIVE, PAUSED, COMPLETE, NO_SPACE, FAILED }

internal data class ExpertSystemStatus(
    val state: ExpertSystemState,
    val bytes: Long,
    val total: Long
)

internal interface ExpertSpriteDownloads {
    fun savedId(): Long?
    fun enqueue(): Long
    fun record(id: Long)
    fun query(id: Long): ExpertSystemStatus?
    fun open(id: Long): InputStream
    fun remove(id: Long)
    fun clear()
}

/** Owns the system transfer independently of the life of an Expert sheet. */
internal class ExpertSpriteTransfer(
    private val downloads: ExpertSpriteDownloads,
    private val install: suspend (InputStream) -> Unit
) {
    suspend fun start() = serialized {
        if (downloads.savedId() == null) {
            val id = downloads.enqueue()
            var recorded = false
            try {
                downloads.record(id)
                recorded = true
            } finally {
                if (!recorded) downloads.remove(id)
            }
        }
        ExpertTransferStatus(ExpertTransferState.ACTIVE)
    }

    suspend fun refresh() = serialized {
        val id = downloads.savedId()
        if (id == null) ExpertTransferStatus(ExpertTransferState.IDLE) else refresh(id)
    }

    suspend fun cancel() = serialized {
        downloads.savedId()?.let(::remove)
        ExpertTransferStatus(ExpertTransferState.IDLE)
    }

    private suspend fun refresh(id: Long): ExpertTransferStatus {
        val status = downloads.query(id)
        if (status == null || status.hasUnexpectedSize()) {
            remove(id)
            return ExpertTransferStatus(ExpertTransferState.FAILED)
        }
        return when (status.state) {
            ExpertSystemState.ACTIVE -> ExpertTransferStatus(
                ExpertTransferState.ACTIVE,
                status.bytes.coerceAtLeast(0)
            )
            ExpertSystemState.PAUSED -> ExpertTransferStatus(
                ExpertTransferState.PAUSED,
                status.bytes.coerceAtLeast(0)
            )
            ExpertSystemState.COMPLETE -> finish(id)
            ExpertSystemState.NO_SPACE -> finishFailure(id, ExpertTransferState.NO_SPACE)
            ExpertSystemState.FAILED -> finishFailure(id, ExpertTransferState.FAILED)
        }
    }

    private fun ExpertSystemStatus.hasUnexpectedSize() =
        bytes > ExpertSpritePack.BYTES || (total > 0 && total != ExpertSpritePack.BYTES)

    private suspend fun finish(id: Long): ExpertTransferStatus = try {
        downloads.open(id).use { install(it) }
        remove(id)
        ExpertTransferStatus(ExpertTransferState.READY)
    } catch (failure: CancellationException) {
        // A closed sheet must not discard a complete system download. Recheck it on reopen.
        throw failure
    } catch (_: ExpertSpritePack.NoSpace) {
        finishFailure(id, ExpertTransferState.NO_SPACE)
    } catch (_: Exception) {
        finishFailure(id, ExpertTransferState.FAILED)
    }

    private fun finishFailure(id: Long, state: ExpertTransferState): ExpertTransferStatus {
        remove(id)
        return ExpertTransferStatus(state)
    }

    private fun remove(id: Long) {
        try {
            downloads.remove(id)
        } finally {
            downloads.clear()
        }
    }

    private suspend fun serialized(
        block: suspend () -> ExpertTransferStatus
    ): ExpertTransferStatus = withContext(Dispatchers.IO) {
        gate.withLock {
            try {
                block()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: ExpertSpritePack.NoSpace) {
                ExpertTransferStatus(ExpertTransferState.NO_SPACE)
            } catch (_: Exception) {
                ExpertTransferStatus(ExpertTransferState.FAILED)
            }
        }
    }

    private companion object {
        val gate = Mutex()
    }
}
