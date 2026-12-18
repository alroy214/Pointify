package com.alroy.pointify

import java.util.UUID

/** A read belongs to one signed-in session and one refresh, even after reselecting an account. */
internal class PrivateCursorInventoryRead(val account: PrivateCursorAccount)

/** Backend-agnostic gate for an inventory screen. No network, writes, or automatic activation. */
internal class PrivateCursorInventory {
    private var owner: PrivateCursorAccount? = null
    private var pending: PrivateCursorInventoryRead? = null

    var profiles: Set<PrivateCursorScope> = emptySet()
        private set
    var selection: PrivateCursorSelection? = null
        private set

    /** Call on every verified auth-session change, including sign-out and same-owner reauthentication. */
    fun replaceSession(account: PrivateCursorAccount?) {
        owner = account
        pending = null
        profiles = emptySet()
        selection = null
    }

    fun beginRead(): PrivateCursorInventoryRead? =
        owner?.let(::PrivateCursorInventoryRead).also { pending = it }

    /**
     * Only call with a complete, verified result. Null means failure, never a verified empty list.
     * Neither stale nor foreign results may revoke the current selection or expose foreign profiles.
     */
    fun finishRead(read: PrivateCursorInventoryRead, result: Set<PrivateCursorScope>?): Boolean {
        val verified = if (pending === read && owner == read.account) {
            pending = null
            result?.takeIf { scopes ->
                scopes.all {
                    it.accountUid == read.account.uid &&
                        it.accountCreatedAtMillis == read.account.createdAtMillis
                }
            }
        } else {
            null
        } ?: return false

        profiles = verified.toSet()
        if (selection?.let { it.scope !in profiles } == true) selection = null
        return true
    }

    /** Do not create or adopt a scope solely because a local preference contains its ID. */
    fun select(profileId: UUID): PrivateCursorSelection? {
        val scope = profiles.singleOrNull { it.profileId == profileId } ?: return null
        return PrivateCursorSelection(scope).also { selection = it }
    }
}
