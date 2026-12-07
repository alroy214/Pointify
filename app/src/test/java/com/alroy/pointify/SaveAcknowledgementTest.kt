package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SaveAcknowledgementTest {
    @Test fun waitsForExactCommittedEntryRatherThanOldOrUnrelatedState() = runBlocking {
        val committed = SavedPointer("target", "New name", PointerDesign().copy(sizeDp = 48f))
        val states = MutableStateFlow(StudioState())
        val acknowledged = async(start = CoroutineStart.UNDISPATCHED) {
            awaitDisplayedDesign(states, committed)
        }
        assertFalse(acknowledged.isCompleted)
        states.value = StudioState(saved = listOf(committed.copy(id = "other")))
        kotlinx.coroutines.yield()
        assertFalse(acknowledged.isCompleted)
        states.value = StudioState(saved = listOf(committed.copy(design = PointerDesign())))
        kotlinx.coroutines.yield()
        assertFalse(acknowledged.isCompleted)
        states.value = StudioState(saved = listOf(committed.copy(name = "Old name")))
        kotlinx.coroutines.yield()
        assertFalse(acknowledged.isCompleted)
        states.value = StudioState(saved = listOf(committed))
        kotlinx.coroutines.withTimeout(1_000) { acknowledged.await() }
        assertTrue(acknowledged.isCompleted)
    }

    @Test fun unchangedPersistedDesignDoesNotRequireAnotherEmission() = runBlocking {
        val committed = SavedPointer("target", "Name", PointerDesign())
        val states = MutableStateFlow(StudioState(saved = listOf(committed)))
        kotlinx.coroutines.withTimeout(1_000) { awaitDisplayedDesign(states, committed) }
    }
}
