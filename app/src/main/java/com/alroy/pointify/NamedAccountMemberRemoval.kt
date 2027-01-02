package com.alroy.pointify

import com.alroy.pointify.core.StudioBackupArchive
import java.util.UUID

/** Selected-account member mutation against a fresh bank revision; never edits the local copy. */
internal class NamedAccountMemberRemoval(
    private val profileId: UUID,
    private val read: suspend () -> Pair<CloudBackupRevision?, List<NamedCursorProfile>>,
    private val write: suspend (CloudBackupRevision, List<NamedCursorProfile>, () -> Boolean) -> Unit,
    private val authorized: () -> Boolean,
    private val pending: (Set<String>) -> Boolean
) {
    suspend fun remove(expected: StudioBackupArchive, ids: Set<String>): List<NamedCursorProfile>? {
        fun current() = authorized() && !pending(ids) && authorized()
        if (ids.isEmpty() || !current()) return null
        val (revision, bank) = read()
        val replacement = if (revision != null && current()) {
            prepareNamedAccountRemoval(bank, profileId, expected, ids)
        } else {
            null
        }
        return if (revision != null && replacement != null && current()) {
            write(revision, replacement, ::current)
            val (confirmedRevision, confirmed) = read()
            confirmed.takeIf { confirmedRevision != null && current() && sameNamedBank(replacement, it) }
        } else {
            null
        }
    }
}

internal fun prepareNamedAccountRemoval(
    bank: List<NamedCursorProfile>,
    profileId: UUID,
    expected: StudioBackupArchive,
    ids: Set<String>
): List<NamedCursorProfile>? {
    val profile = bank.singleOrNull { it.id == profileId }
    val current = profile?.archive()
    return if (current != null && ids.isNotEmpty() && ids.all { current.matchesMember(expected, it) }) {
        val remaining = current.metadata.saved.filterNot { it.id in ids }
        val replacement = current.withMembers(remaining, current.metadata.favorites - ids, current.images)
        replacement.exactBytes()?.let { bytes ->
            bank.map { if (it.id == profileId) checkNotNull(profile).copy(archive = bytes) else it }
        }
    } else {
        null
    }
}

private fun sameNamedBank(expected: List<NamedCursorProfile>, actual: List<NamedCursorProfile>): Boolean =
    expected.size == actual.size && expected.zip(actual).all { (one, two) ->
        one.id == two.id && one.name == two.name && one.archive.contentEquals(two.archive)
    }

/** Selection-scoped capture fence; synchronous only, never evicts a live member fence. */
internal class NamedMemberSaveFence {
    private var revision = 0L
    private val changed = mutableMapOf<String, Long>()

    @Synchronized
    fun capture(): Long = revision

    @Synchronized
    fun admits(id: String, captured: Long): Boolean = captured >= (changed[id] ?: 0L)

    @Synchronized
    fun begin(ids: Set<String>): Boolean {
        if (ids.isEmpty() || (changed.keys + ids).size > MAX_FENCED_MEMBERS) return false
        mark(ids)
        return true
    }

    @Synchronized
    fun finish(ids: Set<String>) {
        mark(ids)
    }

    private fun mark(ids: Set<String>) {
        revision = Math.addExact(revision, 1L)
        ids.forEach { changed[it] = revision }
    }

    private companion object {
        const val MAX_FENCED_MEMBERS = 4096
    }
}
