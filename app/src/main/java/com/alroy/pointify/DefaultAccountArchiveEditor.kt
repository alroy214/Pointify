package com.alroy.pointify

import com.alroy.pointify.core.AccountCopyBackup
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.withRestoredImageId
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Exact owner/default-archive edits, never whole-backup deletion or public Community writes. */
internal class DefaultAccountArchiveEditor(
    private val gateway: CloudBackupGateway,
    private val session: CloudBackupSession,
    private val authorized: () -> Boolean
) {
    suspend fun remove(expected: StudioBackupArchive, ids: Set<String>): StudioBackupArchive? =
        change(expected, ids) { current ->
            val saved = current.metadata.saved.filterNot { it.id in ids }
            current.withMembers(saved, current.metadata.favorites - ids, current.images)
        }

    suspend fun backup(
        expected: StudioBackupArchive,
        copy: AccountCopyBackup
    ): StudioBackupArchive? = change(expected, setOf(copy.source.id)) { current ->
        if (expected.metadata.saved.singleOrNull { it.id == copy.source.id } != copy.source ||
            copy.current.id != copy.source.id
        ) {
            null
        } else {
            current.withReplacement(copy)
        }
    }

    private suspend fun change(
        expected: StudioBackupArchive,
        ids: Set<String>,
        transform: (StudioBackupArchive) -> StudioBackupArchive?
    ): StudioBackupArchive? = withContext(Dispatchers.IO) {
        if (ids.isEmpty() || !authorized()) return@withContext null
        val snapshot = gateway.review(session) ?: return@withContext null
        if (!authorized()) return@withContext null
        val current = snapshot.bytes.accountArchive()
        if (!ids.all { current.matchesMember(expected, it) }) return@withContext null
        val replacement = transform(current) ?: return@withContext null
        if (current.sameArchive(replacement)) return@withContext current.takeIf { authorized() }
        val bytes = replacement.exactBytes() ?: return@withContext null
        if (!authorized()) return@withContext null
        gateway.save(session, snapshot.revision, bytes)
        if (!authorized()) return@withContext null
        val observed = gateway.review(session)?.bytes?.accountArchive() ?: return@withContext null
        observed.takeIf { authorized() && it.sameArchive(replacement) }
    }
}

private fun ByteArray.accountArchive(): StudioBackupArchive {
    require(size in 1..MAX_CLOUD_BACKUP_BYTES)
    return inputStream().use(StudioBackupFiles::read)
}

internal fun StudioBackupArchive.exactBytes(): ByteArray? {
    val bytes = ByteArrayOutputStream().also { output ->
        StudioBackupFiles.write(
            output,
            metadata,
            images::getValue,
            maxBytes = MAX_CLOUD_BACKUP_BYTES,
            tooLarge = { CloudBackupTooLargeException() }
        )
    }.toByteArray()
    // Archive formats cannot encode every newer PointerDesign field. Never remove local data
    // or replace account data when the written archive cannot reproduce the exact design.
    return bytes.takeIf { it.accountArchive().sameArchive(this) }
}

internal fun StudioBackupArchive.matchesMember(expected: StudioBackupArchive, id: String): Boolean {
    val source = expected.metadata.saved.singleOrNull { it.id == id }
    val current = metadata.saved.singleOrNull { it.id == id }
    val image = source?.design?.imageId
    val sameImage = if (image == null) {
        true
    } else {
        val expectedBytes = expected.images[image]
        expectedBytes != null && images[image]?.contentEquals(expectedBytes) == true
    }
    return source != null && source == current && sameImage
}

internal fun StudioBackupArchive.sameArchive(other: StudioBackupArchive): Boolean =
    metadata == other.metadata && images.keys == other.images.keys &&
        images.all { (id, bytes) -> bytes.contentEquals(other.images.getValue(id)) }

internal fun StudioBackupArchive.withMembers(
    saved: List<SavedPointer>,
    favorites: Set<String>,
    availableImages: Map<String, ByteArray>
): StudioBackupArchive {
    val linked = saved.mapNotNull { it.design.imageId }.toSet()
    return StudioBackupArchive(
        metadata.copy(saved = saved, favorites = favorites, linkedImageIds = linked),
        linked.associateWith(availableImages::getValue)
    )
}

private fun StudioBackupArchive.withReplacement(copy: AccountCopyBackup): StudioBackupArchive? {
    val localImage = copy.current.design.imageId
    val available = images.toMutableMap()
    val targetImage = if (localImage == null) {
        null
    } else {
        val bytes = copy.currentImages[localImage] ?: return null
        val sourceImage = copy.source.design.imageId
        val id = when {
            sourceImage != null && images[sourceImage]?.contentEquals(bytes) == true -> sourceImage
            available[localImage]?.contentEquals(bytes) != false -> localImage
            else -> UUID.randomUUID().toString().also { check(it !in available) }
        }
        available[id] = bytes
        id
    }
    val updated = copy.current.copy(design = copy.current.design.withRestoredImageId(targetImage))
    val saved = metadata.saved.map { if (it.id == updated.id) updated else it }
    val replacement = withMembers(saved, metadata.favorites, available)
    val recipe = updated.design.expertRecipe
    val needsRecipeVersion = recipe != null &&
        (
            metadata.version == StudioBackups.LEGACY_VERSION ||
                (
                    metadata.version == StudioBackups.RECIPE_VERSION &&
                        recipe.originalRasterSha256 != recipe.rasterSha256
                    )
            )
    return if (needsRecipeVersion) {
        replacement.copy(metadata = replacement.metadata.copy(version = StudioBackups.VERSION))
    } else {
        replacement
    }
}
