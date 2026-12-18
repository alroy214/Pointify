package com.alroy.pointify

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateCursorSyncContractTest {
    private val scope = PrivateCursorScope("synthetic-owner", 123L, newPrivateCursorProfileId())
    private val session = PrivateCursorSelection(scope)
    private val id = UUID.randomUUID()

    @Test
    fun staleSiblingsAndOrdinaryImportsCannotResurrectATombstone() {
        fun change(action: PrivateCursorChange, before: PrivateCursorRecord?, revision: Long?) =
            nextPrivateCursorRecord(session, session, scope, id, revision, before, action)

        val saved = checkNotNull(change(PrivateCursorChange.SAVE_OR_IMPORT, null, null))
        val deleted = checkNotNull(change(PrivateCursorChange.DELETE, saved, 1))
        assertEquals(PrivateCursorRecord(id, 2, true), deleted)
        assertNull(change(PrivateCursorChange.SAVE_OR_IMPORT, deleted, 1))
        assertNull(change(PrivateCursorChange.SAVE_OR_IMPORT, deleted, 2))
        assertNull(change(PrivateCursorChange.EXPLICIT_RESTORE, deleted, 1))
        assertEquals(
            PrivateCursorRecord(id, 3, false),
            change(PrivateCursorChange.EXPLICIT_RESTORE, deleted, 2)
        )
    }

    @Test
    fun changingAccountProfileOrSelectionRejectsPendingOperations() {
        for (foreign in listOf(
            scope.copy(accountUid = "synthetic-other"),
            scope.copy(accountCreatedAtMillis = 124L),
            scope.copy(profileId = newPrivateCursorProfileId())
        )) {
            assertNull(
                nextPrivateCursorRecord(
                    session,
                    session,
                    foreign,
                    id,
                    null,
                    null,
                    PrivateCursorChange.SAVE_OR_IMPORT
                )
            )
        }
        assertNull(
            nextPrivateCursorRecord(
                session,
                PrivateCursorSelection(scope),
                scope,
                id,
                null,
                null,
                PrivateCursorChange.SAVE_OR_IMPORT
            )
        )
        assertNull(
            nextPrivateCursorRecord(
                session,
                null,
                scope,
                id,
                null,
                null,
                PrivateCursorChange.SAVE_OR_IMPORT
            )
        )
    }
}
