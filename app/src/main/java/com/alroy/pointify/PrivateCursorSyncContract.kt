package com.alroy.pointify

import java.util.UUID

/** Installation-local opaque identity. Call once, then persist it; never derive it from hardware. */
internal fun newPrivateCursorProfileId(): UUID = UUID.randomUUID()

internal data class PrivateCursorScope(
    val accountUid: String,
    val accountCreatedAtMillis: Long,
    val profileId: UUID
)

/** Recreate on account/profile switch or sign-out, even when reselecting the same profile. */
internal class PrivateCursorSelection(val scope: PrivateCursorScope) {
    val memberSaves = NamedMemberSaveFence()
}

internal data class PrivateCursorRecord(val id: UUID, val revision: Long, val deleted: Boolean)

internal enum class PrivateCursorChange { SAVE_OR_IMPORT, DELETE, EXPLICIT_RESTORE }

/** Metadata transition only. Bytes, auth, durable storage and scheduling are deliberately not wired. */
internal fun nextPrivateCursorRecord(
    captured: PrivateCursorSelection,
    current: PrivateCursorSelection?,
    persistedScope: PrivateCursorScope,
    id: UUID,
    expectedRevision: Long?,
    before: PrivateCursorRecord?,
    change: PrivateCursorChange
): PrivateCursorRecord? {
    val matchesScope = captured === current && captured.scope == persistedScope
    if (!matchesScope || !matchesRecord(before, id, expectedRevision)) return null

    val allowed = when (change) {
        PrivateCursorChange.SAVE_OR_IMPORT -> before == null || !before.deleted
        PrivateCursorChange.DELETE -> before != null && !before.deleted
        PrivateCursorChange.EXPLICIT_RESTORE -> before?.deleted == true
    }
    return if (allowed) {
        PrivateCursorRecord(
            id,
            (before?.revision ?: 0) + 1,
            change == PrivateCursorChange.DELETE
        )
    } else {
        null
    }
}

private fun matchesRecord(
    before: PrivateCursorRecord?,
    id: UUID,
    expectedRevision: Long?
): Boolean {
    if (before == null) return expectedRevision == null
    return before.id == id && before.revision == expectedRevision &&
        before.revision in 1L until Long.MAX_VALUE
}
