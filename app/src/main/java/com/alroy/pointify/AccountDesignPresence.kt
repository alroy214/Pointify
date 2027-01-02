package com.alroy.pointify

import com.alroy.pointify.core.AccountContentComparator
import com.alroy.pointify.core.AccountContentPresence
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.linkedAccountCopy

internal data class AccountDesignPresence(
    /** Provenance only; used by existing device backup/removal route. */
    val local: Set<String>,
    val exact: Set<String>,
    val unresolved: Set<String>,
    val changed: Set<String> = emptySet(),
    val missing: Set<String> = emptySet()
)

/** Never infer deletion authority from content equivalence or unknown provenance. */
internal fun accountCopyPresence(
    rows: List<AccountCopyRow>,
    state: StudioState?,
    comparator: AccountContentComparator? = null
): AccountDesignPresence {
    val keys = rows.map { it.key }.toSet()
    if (state == null || comparator == null) {
        return AccountDesignPresence(emptySet(), emptySet(), keys)
    }
    val local = rows.filter { state.linkedAccountCopy(it.key) != null }.map { it.key }.toSet()
    val status = rows.associate { row ->
        row.key to comparator.presence(state, row.key, row.pointer)
    }
    fun keysWith(value: AccountContentPresence) = status.filterValues { it == value }.keys
    return AccountDesignPresence(
        local,
        keysWith(AccountContentPresence.Identical),
        keysWith(AccountContentPresence.Unknown),
        keysWith(AccountContentPresence.Changed),
        keysWith(AccountContentPresence.Missing)
    )
}
