package com.alroy.pointify

import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NamedCursorPendingUpdatesTest {
    @Test
    fun staleOfflineCountCannotOverwriteCompletedSaveCount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "pending-order-fixture-${UUID.randomUUID()}")
        val outbox = NamedCursorOutbox(directory)
        val scope = PrivateCursorScope("fake-owner", 50L, UUID.randomUUID())
        val id = UUID.randomUUID().toString()
        val cursor = SavedPointer(id, "Local fixture", StudioState().draft)
        val payload = packNamedCursor(cursor) { error("No image") }
        val observed = mutableListOf<Int>()
        val updates = NamedCursorPendingUpdates { observed += it }
        val oldRead = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val old = launch(start = CoroutineStart.UNDISPATCHED) {
                updates.update({ true }) {
                    val count = outbox.pending(scope).size
                    oldRead.complete(Unit)
                    release.await()
                    count
                }
            }
            oldRead.await()
            val save = launch(start = CoroutineStart.UNDISPATCHED) {
                updates.update({ true }) {
                    outbox.add(scope, id, null, payload) { true }
                    outbox.pending(scope).size
                }
            }
            assertFalse(save.isCompleted)
            assertEquals(0, outbox.pending(scope).size)
            release.complete(Unit)
            old.join()
            save.join()
            assertEquals(listOf(0, 1), observed)
            assertEquals(1, outbox.pending(scope).size)
        } finally {
            release.complete(Unit)
            directory.deleteRecursively()
        }
    }
}
