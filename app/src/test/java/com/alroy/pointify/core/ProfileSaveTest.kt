package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileSaveTest {
    @Test fun saveUpdatesExistingIdentityAndFavorites() {
        val design = PointerDesign()
        val first = StudioState().saveProfile(
            "one",
            "My pointer",
            design
        ).copy(favorites = setOf("one"))
        val changed = design.copy(sizeDp = 40f)
        val updated = first.saveProfile("one", null, changed)
        assertEquals(listOf(SavedPointer("one", "My pointer", changed)), updated.saved)
        assertEquals(setOf("one"), updated.favorites)
        assertNull(updated.activeProfileId)
        assertEquals(StudioState().draft, updated.draft)
        assertNull(updated.savedDraft)
        val copy = updated.saveProfile("two", "Copy", changed)
        assertEquals(2, copy.saved.size)
        assertNull(copy.activeProfileId)
        assertEquals(first.draft, copy.draft)
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingProfileCannotBeSilentlyRecreated() {
        StudioState().saveProfile("missing", null, PointerDesign())
    }
}
