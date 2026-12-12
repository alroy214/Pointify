package com.alroy.pointify.core

import android.content.Context
import android.net.Uri
import com.alroy.pointify.CloudBackupTooLargeException
import com.alroy.pointify.MAX_CLOUD_BACKUP_BYTES
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class StudioBackupOperations(context: Context) {
    private val app = context.applicationContext
    private val store = StudioStore(app)
    private val images = LocalImages(app)

    suspend fun export(uri: Uri, state: StudioState) = withContext(Dispatchers.IO) {
        val output = checkNotNull(app.contentResolver.openOutputStream(uri, "wt"))
        output.use {
            StudioBackupFiles.write(it, StudioBackups.capture(state), images::exportBytes)
        }
    }

    suspend fun inspect(uri: Uri): StudioBackupArchive = withContext(Dispatchers.IO) {
        val input = checkNotNull(app.contentResolver.openInputStream(uri))
        input.use(StudioBackupFiles::read)
    }

    suspend fun exportForAccount(state: StudioState): ByteArray = withContext(Dispatchers.IO) {
        val output = ByteArrayOutputStream()
        StudioBackupFiles.write(
            output,
            StudioBackups.capture(state),
            images::exportBytes,
            maxBytes = MAX_CLOUD_BACKUP_BYTES,
            tooLarge = { CloudBackupTooLargeException() }
        )
        output.toByteArray()
    }

    suspend fun inspectAccount(bytes: ByteArray): StudioBackupArchive =
        withContext(Dispatchers.IO) {
            require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
            bytes.inputStream().use(StudioBackupFiles::read)
        }

    suspend fun restore(
        archive: StudioBackupArchive,
        restoreAppearance: Boolean,
        authorized: () -> Boolean = { true },
        onFinished: (restored: Boolean) -> Unit
    ) = withContext(Dispatchers.IO + NonCancellable) {
        var restored = false
        try {
            restoreStudioBackup(
                archive,
                restoreAppearance,
                images::importBytes,
                images::remove,
                commit = { transform ->
                    store.change { current ->
                        check(authorized()) { "Backup account changed before commit" }
                        transform(current)
                    }
                }
            )
            restored = true
        } finally {
            // Notification delivery is best effort; it cannot change the transaction outcome.
            runCatching { onFinished(restored) }
        }
    }
}
