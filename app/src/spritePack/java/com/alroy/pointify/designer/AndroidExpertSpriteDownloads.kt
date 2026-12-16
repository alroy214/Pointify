package com.alroy.pointify.designer

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.alroy.pointify.R
import java.io.File

/** Android-scoped, journaled download ID. Never sends a design prompt or accepts a user URL. */
internal class AndroidExpertSpriteDownloads(private val context: Context) : ExpertSpriteDownloads {
    private val manager get() = checkNotNull(context.getSystemService(DownloadManager::class.java))
    private val journal = context.getSharedPreferences(
        "expert_model_transfer",
        Context.MODE_PRIVATE
    )

    override fun savedId(): Long? =
        journal.getLong(ExpertSpritePack.NAME, NO_DOWNLOAD).takeUnless { it == NO_DOWNLOAD }

    override fun enqueue(): Long {
        val directory = checkNotNull(context.getExternalFilesDir(null))
        val privateDirectory = context.noBackupFilesDir
        if (directory.usableSpace < ExpertSpritePack.BYTES ||
            privateDirectory.usableSpace < ExpertSpritePack.BYTES ||
            // On devices where staging and private storage both use /data, two copies fit.
            privateDirectory.usableSpace < ExpertSpritePack.BYTES * REQUIRED_COPIES
        ) {
            throw ExpertSpritePack.NoSpace()
        }
        val source = ExpertSpritePack.downloadSource()
        val filename = tempFilename(directory)
        val request = DownloadManager.Request(Uri.parse(source.toASCIIString()))
            .setTitle(context.getString(R.string.designer_expert_pack_download))
            .setMimeType("application/octet-stream")
            .setDestinationInExternalFilesDir(context, null, filename)
            .addRequestHeader("Accept-Encoding", "identity")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        return manager.enqueue(request)
    }

    override fun record(id: Long) {
        check(journal.edit().putLong(ExpertSpritePack.NAME, id).commit())
    }

    override fun clear() {
        check(journal.edit().remove(ExpertSpritePack.NAME).commit())
    }

    override fun query(id: Long): ExpertSystemStatus? = manager.query(
        DownloadManager.Query().setFilterById(id)
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val state = when (
            cursor.getInt(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            )
        ) {
            DownloadManager.STATUS_SUCCESSFUL -> ExpertSystemState.COMPLETE
            DownloadManager.STATUS_PAUSED -> ExpertSystemState.PAUSED
            DownloadManager.STATUS_PENDING,
            DownloadManager.STATUS_RUNNING -> ExpertSystemState.ACTIVE
            else -> {
                val reason = cursor.getInt(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                )
                if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) {
                    ExpertSystemState.NO_SPACE
                } else {
                    ExpertSystemState.FAILED
                }
            }
        }
        ExpertSystemStatus(
            state,
            cursor.getLong(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            ),
            cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
        )
    }

    override fun open(id: Long) =
        ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(id))

    override fun remove(id: Long) {
        manager.remove(id)
    }

    private fun tempFilename(directory: File): String {
        val file = File.createTempFile("pointify-expert-", ".part", directory)
        check(file.delete())
        return file.name
    }

    private companion object {
        const val NO_DOWNLOAD = -1L
        const val REQUIRED_COPIES = 2L
    }
}
