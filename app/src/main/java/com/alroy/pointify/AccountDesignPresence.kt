package com.alroy.pointify

import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.hasUnlinkedAccountCandidate
import com.alroy.pointify.core.linkedAccountCopy
import com.alroy.pointify.core.verifiedAccountCopy

internal data class AccountCopyPresence(
    val local: Set<String>,
    val exact: Set<String>,
    val unresolved: Set<String>
)

/** A missing provenance link is not proof that no equivalent design is on this device. */
internal fun accountCopyPresence(rows: List<AccountCopyRow>, state: StudioState?): AccountCopyPresence {
    if (state == null) return AccountCopyPresence(emptySet(), emptySet(), rows.map { it.key }.toSet())
    val local = rows.mapNotNull { row ->
        row.key.takeIf { state.linkedAccountCopy(it) != null }
    }.toSet()
    val exact = rows.mapNotNull { row ->
        row.key.takeIf { state.verifiedAccountCopy(it, row.pointer) != null }
    }.toSet()
    val unknown = rows.mapNotNull { row ->
        row.key.takeIf { it !in local && state.hasUnlinkedAccountCandidate(row.pointer) }
    }.toSet()
    return AccountCopyPresence(local, exact, unknown)
}
