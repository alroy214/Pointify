package com.alroy.pointify.core

import android.content.Context
import android.net.Uri
import com.alroy.pointify.CloudBackupTooLargeException
import com.alroy.pointify.MAX_CLOUD_BACKUP_BYTES
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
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
                rebindRecipe = images::rebindExpertRecipe,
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

    suspend fun copyAccountDesign(
        archive: StudioBackupArchive,
        key: String,
        authorized: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        check(authorized())
        val linked = store.states.first().linkedAccountCopy(key)
        if (linked == null) restoreLinkedCopy(archive, key, authorized)
        true
    }

    private suspend fun restoreLinkedCopy(
        archive: StudioBackupArchive,
        key: String,
        authorized: () -> Boolean
    ) {
        restoreStudioBackup(
            archive,
            false,
            images::importBytes,
            images::remove,
            rebindRecipe = images::rebindExpertRecipe,
            commit = { transform ->
                store.change { current ->
                    check(authorized() && current.linkedAccountCopy(key) == null)
                    val next = transform(current)
                    val saved = next.saved.drop(current.saved.size).single()
                    val reference = saved.id + "|" + saved.design.imageId.orEmpty()
                    next.copy(accountDesignCopies = next.accountDesignCopies + (key to reference))
                }
            }
        )
    }

    suspend fun backUpAndRemoveAccountDesign(
        archive: StudioBackupArchive,
        key: String,
        authorized: () -> Boolean,
        backup: suspend (AccountCopyBackup) -> Boolean
    ): Boolean {
        val pointer = archive.metadata.saved.single()
        val local = withContext(Dispatchers.IO) {
            if (authorized()) store.states.first().linkedAccountCopy(key) else null
        }
        val accepted = local != null && backup(
            AccountCopyBackup(pointer, archive.images, local.copy(id = pointer.id))
        )
        return if (accepted && local != null) {
            removeAfterAccountAck(key, local, authorized)
        } else {
            false
        }
    }

    private suspend fun removeAfterAccountAck(
        key: String,
        local: SavedPointer,
        authorized: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        var removed = false
        store.change { current ->
            if (!authorized() || current.linkedAccountCopy(key) != local) {
                current
            } else {
                removed = true
                current.copy(
                    saved = current.saved.filterNot { it.id == local.id },
                    favorites = current.favorites - local.id,
                    activeProfileId = current.activeProfileId.takeUnless { it == local.id },
                    accountDesignCopies = current.accountDesignCopies - key
                )
            }
        }
        removed
    }
}

internal data class AccountCopyBackup(
    val source: SavedPointer,
    val sourceImages: Map<String, ByteArray>,
    val current: SavedPointer
)

internal fun StudioState.linkedAccountCopy(key: String): SavedPointer? =
    accountDesignCopies[key]?.substringBefore('|')?.let { localId ->
        saved.singleOrNull { it.id == localId }
    }

internal fun StudioState.verifiedAccountCopy(key: String, source: SavedPointer): SavedPointer? {
    val reference = accountDesignCopies[key] ?: return null
    return linkedAccountCopy(key)?.takeIf { local ->
        val image = local.design.imageId
        reference == local.id + "|" + image.orEmpty() &&
            (source.design.imageId == null) == (image == null) &&
            local.name == source.name &&
            local.design.sameRestoredRecipeDesign(source.design, image)
    }
}

/** The account copy can have a different normalized PNG encoding but never a different recipe. */
internal fun PointerDesign.sameRestoredRecipeDesign(
    source: PointerDesign,
    imageId: String?
): Boolean {
    val expected = source.withRestoredImageId(imageId).validated()
    val original = expected.expertRecipe
    val local = expertRecipe
    return if (original != null && local != null) {
        copy(expertRecipe = local.copy(rasterSha256 = original.rasterSha256)) == expected
    } else {
        this == expected
    }
}

