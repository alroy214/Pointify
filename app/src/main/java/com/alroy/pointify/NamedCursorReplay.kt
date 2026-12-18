package com.alroy.pointify

import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState

internal sealed interface NamedCursorReplay {
    data object AlreadyPresent : NamedCursorReplay
    data object ChangedRemotely : NamedCursorReplay
    data class Write(val profile: NamedCursorProfile) : NamedCursorReplay
}

internal fun packNamedCursor(pointer: SavedPointer, image: (String) -> ByteArray): ByteArray =
    encodeNamedArchive(StudioBackups.capture(StudioState(saved = listOf(pointer))), image)

internal fun namedCursorFingerprint(profile: NamedCursorProfile?, id: String): String? =
    profile?.archive()?.let { archive ->
        archive.metadata.saved.singleOrNull { it.id == id }?.let { candidate ->
            digestNamedPayload(packNamedCursor(candidate, archive.images::getValue))
        }
    }

internal fun prepareNamedReplay(
    profile: NamedCursorProfile,
    item: PendingNamedCursor
): NamedCursorReplay {
    val cursor = item.payload.inputStream().use(StudioBackupFiles::read)
    val design = cursor.metadata.saved.single()
    require(design.id == item.cursorId)
    val actual = namedCursorFingerprint(profile, item.cursorId)
    return when {
        actual == digestNamedPayload(item.payload) -> NamedCursorReplay.AlreadyPresent
        actual != item.baseline -> NamedCursorReplay.ChangedRemotely
        else -> NamedCursorReplay.Write(updateNamedCursor(profile, design, cursor.images::getValue))
    }
}

internal class NamedCursorRevisionConflict(cause: Throwable) : IllegalStateException(cause)

internal typealias CaptureNamedCursorSave = () -> (suspend (SavedPointer) -> Unit)?
