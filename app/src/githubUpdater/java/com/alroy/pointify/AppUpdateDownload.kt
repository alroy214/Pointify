package com.alroy.pointify

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val INSTALLED_VERSION = "installed-version"
private const val NONE = -1L
private const val CACHE_TTL = 6 * 60 * 60 * 1000L

internal data class UpdateDownloadTarget(
    val revision: String,
    val channel: AppReleaseChannel,
    val release: AppRelease
) {
    val url = release.downloadUrl(channel)

    val key: String get() = MessageDigest.getInstance("SHA-256").digest(
        listOf(
            revision,
            channel.name,
            release.displayVersion,
            release.apkVersionCode?.toString().orEmpty(),
            release.bytes.toString(),
            url,
            release.sha256.orEmpty()
        ).joinToString("\n").encodeToByteArray()
    ).toHexString()
}

internal enum class UpdateTransfer { IDLE, WAITING, RUNNING, PAUSED, READY, FAILED }

internal data class UpdateProgress(
    val stage: UpdateTransfer,
    val bytes: Long = 0L,
    val failure: UpdateFailure? = null
)

private fun failed(failure: UpdateFailure) =
    UpdateProgress(UpdateTransfer.FAILED, failure = failure)

/**
 * Android owns transfer retries across UI recreation. Only the verified private file goes
 * to the system installer.
 */
internal class AppUpdateDownload(private val context: Context) {
    private val downloads get() = context.getSystemService(DownloadManager::class.java)
        ?: throw IOException("Download service unavailable")
    private val prefs = context.getSharedPreferences("update-download", Context.MODE_PRIVATE)
    private val files = UpdateApkFiles(context)
    private val ready get() = files.ready
    private var runningNoticePosted = false
    private var diagnosticProviderState: String? = null

    suspend fun start(target: UpdateDownloadTarget, title: String) = serialized {
        validate(context, target)
        clearStale(target)
        if (prefs.getLong(ID, NONE) == NONE && !ready.isFile) {
            val dir =
                context.getExternalFilesDir(null)
                    ?: throw IOException("Download storage unavailable")
            if (dir.usableSpace < target.release.bytes) throw IOException("Download storage full")
            val stage = File.createTempFile("update-", ".part", dir)
            if (!stage.delete()) throw IOException("Cannot reserve update transfer")
            val request = DownloadManager.Request(Uri.parse(target.url))
                .setTitle(title)
                .setMimeType("application/octet-stream")
                .setDestinationInExternalFilesDir(context, null, stage.name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
            val id = updateStep(UpdateFailure.ENQUEUE) { downloads.enqueue(request) }
            if (!prefs.edit().putString(KEY, target.key).putString(REVISION, target.revision)
                    .putLong(INSTALLED_VERSION, installedVersion(context)).putLong(ID, id)
                    .putLong(ENQUEUED_AT, SystemClock.elapsedRealtime())
                    .putBoolean(OWN_NOTICE, true).commit()
            ) {
                downloads.remove(id)
                throw IOException("Cannot save update transfer")
            }
            diagnosticProviderState = null
            UpdateDiagnosticLog.enqueued()
        }
    }

    suspend fun progress(target: UpdateDownloadTarget): UpdateProgress = serialized {
        val id = updateStep(UpdateFailure.TRANSFER_STATE) {
            validate(context, target)
            clearStale(target)
            prefs.getLong(ID, NONE)
        }
        if (ready.isFile) {
            if (ready.length() != target.release.bytes) {
                updateStep(UpdateFailure.CLEANUP) { clear() }
                return@serialized failed(UpdateFailure.SIZE_MISMATCH)
            }
            if (id != NONE) updateStep(UpdateFailure.CLEANUP) { removeTransfer(id) }
            return@serialized UpdateProgress(UpdateTransfer.READY, ready.length())
        }
        if (id == NONE) return@serialized UpdateProgress(UpdateTransfer.IDLE)
        val observed = updateStep(UpdateFailure.DOWNLOAD_REJECTED) { downloads.observeUpdate(id) }
        val providerState = if (observed.failure == UpdateFailure.DOWNLOAD_ROW_MISSING) {
            "ROW_MISSING"
        } else {
            observed.stage.name
        }
        if (providerState != diagnosticProviderState) {
            diagnosticProviderState = providerState
            UpdateDiagnosticLog.provider(providerState)
        }
        if (observed.failure == UpdateFailure.DOWNLOAD_ROW_MISSING &&
            UpdateMissingRowPolicy.shouldWait(prefs.getLong(ENQUEUED_AT, NONE), SystemClock.elapsedRealtime())
        ) {
            return@serialized UpdateProgress(UpdateTransfer.WAITING)
        }
        updateStep(UpdateFailure.TRANSFER_NOTICE) { updateRunningNotice(observed, target.release.bytes) }
        when {
            observed.bytes > target.release.bytes || observed.stage == UpdateTransfer.FAILED -> {
                updateStep(UpdateFailure.CLEANUP) { clear() }
                failed(observed.failure ?: UpdateFailure.SIZE_MISMATCH)
            }
            observed.stage == UpdateTransfer.READY -> {
                try {
                    files.verifyTransfer({
                        downloads.openDownloadedFile(id)
                    }, target) { validate(context, target) }
                } catch (failure: UpdateFailed) {
                    // Best-effort cleanup must not replace the first actionable failure.
                    try {
                        updateStep(UpdateFailure.CLEANUP) { removeTransfer(id) }
                    } catch (_: UpdateFailed) {
                        // Keep the original failure.
                    }
                    throw failure
                }
                updateStep(UpdateFailure.CLEANUP) { removeTransfer(id) }
                UpdateProgress(UpdateTransfer.READY, target.release.bytes)
            }
            else -> observed
        }
    }

    suspend fun cancel(target: UpdateDownloadTarget) = serialized {
        if (prefs.getString(KEY, null) == target.key) clear()
    }

    suspend fun discardStale() = serialized {
        val previous = prefs.getString(REVISION, null)
        val changedSource = previous != null &&
            previous != AppUpdateStore(context).settings().sourceRevision
        if (changedSource || expiredOrReplaced(context, prefs, ready)) clear()
    }

    suspend fun installIntent(target: UpdateDownloadTarget): Intent = serialized {
        validate(context, target)
        if (prefs.getString(KEY, null) != target.key || ready.length() != target.release.bytes) {
            throw IOException("No verified update")
        }
        files.verifyPackage(ready, target)
        validate(context, target)
        UpdateInstaller.intent(context, ready)
    }

    private fun clearStale(target: UpdateDownloadTarget) {
        val previous = prefs.getString(KEY, null)
        val changedTarget = previous != null && previous != target.key
        if (changedTarget || expiredOrReplaced(context, prefs, ready)) clear()
    }

    /** The broadcast is only a hint; DownloadManager and the app's current selection are authoritative. */
    suspend fun notifyCompletion(id: Long): Unit = serialized {
        val current = AppUpdateStore(context).settings()
        val owned = id != NONE && prefs.getLong(ID, NONE) == id &&
            prefs.getBoolean(OWN_NOTICE, false)
        val sameSource = prefs.getString(REVISION, null) == current.sourceRevision
        if (!owned || !sameSource || expiredOrReplaced(context, prefs, ready)) {
            return@serialized
        }
        when (downloads.observeUpdate(id).stage) {
            UpdateTransfer.READY -> UpdateDownloadNotifications.complete(context)
            UpdateTransfer.FAILED -> UpdateDownloadNotifications.clear(context)
            else -> Unit
        }
    }

    private fun updateRunningNotice(progress: UpdateProgress, expectedBytes: Long) {
        if (!prefs.getBoolean(OWN_NOTICE, false)) return
        if (progress.stage == UpdateTransfer.RUNNING && progress.bytes <= expectedBytes) {
            if (!runningNoticePosted) {
                runningNoticePosted = UpdateDownloadNotifications.running(context)
            }
        } else if (progress.stage != UpdateTransfer.READY) {
            runningNoticePosted = false
            UpdateDownloadNotifications.clear(context)
        }
    }

    private fun removeTransfer(id: Long) {
        runningNoticePosted = false
        UpdateDownloadNotifications.clear(context)
        downloads.remove(id)
        prefs.edit().remove(ID).remove(ENQUEUED_AT).commit()
    }

    private fun clear() {
        runningNoticePosted = false
        UpdateDownloadNotifications.clear(context)
        val id = prefs.getLong(ID, NONE)
        if (id != NONE) downloads.remove(id)
        Files.deleteIfExists(ready.toPath())
        prefs.edit().clear().commit()
    }

    private suspend fun <T> serialized(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { block() }
    }

    private companion object {
        const val ID = "id"
        const val ENQUEUED_AT = "enqueued-at-elapsed"
        const val KEY = "key"
        const val REVISION = "revision"
        const val OWN_NOTICE = "app-download-channel"
        val lock = Mutex()
    }
}

private fun expiredOrReplaced(context: Context, prefs: SharedPreferences, ready: File): Boolean {
    val installed = prefs.getLong(INSTALLED_VERSION, NONE)
    val replaced = installed != NONE && installed != installedVersion(context)
    val expired = ready.isFile && System.currentTimeMillis() - ready.lastModified() > CACHE_TTL
    return replaced || expired
}

private fun validate(context: Context, target: UpdateDownloadTarget) {
    val current = AppUpdateStore(context).settings()
    val currentSelection = target.channel == current.channel &&
        target.revision == current.sourceRevision
    val validAsset = CustomUpdateSource.validate(target.url) != null &&
        UpdateApkPolicy.validSize(target.release.bytes)
    val newerPinned = (target.release.apkVersionCode ?: 0L) > installedVersion(context) &&
        target.release.sha256 != null
    val validPreview = context.packageName != PREVIEW_UPDATE_PACKAGE || newerPinned
    val supported = AppUpdates.canUpdate(context, target.channel) && validPreview
    if (!supported || !currentSelection || !validAsset) {
        throw UpdateFailed(UpdateFailure.TARGET_CHANGED)
    }
}

@Suppress("DEPRECATION") // Int flags stay compatible on API 29–32.
private fun installedVersion(context: Context) =
    context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

private fun DownloadManager.observeUpdate(id: Long): UpdateProgress =
    query(DownloadManager.Query().setFilterById(id))?.use { row ->
        if (!row.moveToFirst()) return@use failed(UpdateFailure.DOWNLOAD_ROW_MISSING)
        val state = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        val bytes = row.getLong(
            row.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        )
        val stage = when (state) {
            DownloadManager.STATUS_SUCCESSFUL -> UpdateTransfer.READY
            DownloadManager.STATUS_RUNNING -> UpdateTransfer.RUNNING
            DownloadManager.STATUS_PENDING -> UpdateTransfer.WAITING
            DownloadManager.STATUS_PAUSED -> UpdateTransfer.PAUSED
            else -> UpdateTransfer.FAILED
        }
        if (stage == UpdateTransfer.FAILED) {
            val reason = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            failed(if (reason == 429) UpdateFailure.DOWNLOAD_RATE_LIMITED else UpdateFailure.DOWNLOAD_REJECTED)
        } else {
            UpdateProgress(stage, bytes.coerceAtLeast(0))
        }
    } ?: failed(UpdateFailure.DOWNLOAD_ROW_MISSING)
