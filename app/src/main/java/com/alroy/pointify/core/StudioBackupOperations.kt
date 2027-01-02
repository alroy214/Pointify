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

    /** Read-only comparison using the same bounded decoder as backup restore. */
    internal fun accountContentComparator(archive: StudioBackupArchive): AccountContentComparator =
        AccountContentComparator(archive.images, images::exportBytes, images::normalizedPng)

    suspend fun copyAccountDesign(
        archive: StudioBackupArchive,
        key: String,
        authorized: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        check(authorized())
        val state = store.states.first()
        val source = archive.metadata.saved.single()
        val comparator = accountContentComparator(archive)
        if (state.linkedAccountCopy(key) != null) {
            return@withContext comparator.linkedCopyAlreadyPresent(state, key, source)
        }
        if (comparator.presence(state, key, source) !=
            AccountContentPresence.Missing ||
            state.hasUnlinkedAccountCandidate(source)
        ) {
            return@withContext false
        }
        restoreLinkedCopy(archive, key, authorized)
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
                    check(
                        authorized() && current.linkedAccountCopy(key) == null &&
                            !current.hasUnlinkedAccountCandidate(archive.metadata.saved.single()) &&
                            accountContentComparator(archive).presence(
                                current,
                                key,
                                archive.metadata.saved.single()
                            ) == AccountContentPresence.Missing
                    )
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
        if (local == null || !authorized()) return false
        val currentImages = withContext(Dispatchers.IO) {
            val id = local.design.imageId
            if (id == null) emptyMap() else mapOf(id to images.exportBytes(id))
        }
        val accepted = authorized() && backup(
            AccountCopyBackup(pointer, archive.images, local.copy(id = pointer.id), currentImages)
        )
        val unchanged = accepted && authorized() && withContext(Dispatchers.IO) {
            currentImages.all { (id, bytes) -> images.exportBytes(id).contentEquals(bytes) }
        }
        return unchanged && removeAfterAccountAck(key, local, authorized)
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
    val current: SavedPointer,
    val currentImages: Map<String, ByteArray> = emptyMap()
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

/** A possible unlinked match is unresolved, not proof of provenance or permission to duplicate. */
internal fun StudioState.hasUnlinkedAccountCandidate(source: SavedPointer): Boolean {
    val linkedIds = accountDesignCopies.values.map { it.substringBefore('|') }.toSet()
    return saved.any { local ->
        val similar = local.id == source.id || local.name == source.name ||
            (
                (local.design.imageId == null) == (source.design.imageId == null) &&
                    local.design.sameRestoredRecipeDesign(source.design, local.design.imageId)
                )
        local.id !in linkedIds && similar
    }
}
