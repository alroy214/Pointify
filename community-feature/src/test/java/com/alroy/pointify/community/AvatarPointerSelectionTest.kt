package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AvatarPointerSelectionTest {
    @Test
    fun currentCheckRequiresOneExactPointerSnapshot() {
        val pointer = CommunityPointer("Arrow", -1, -16777216, 28.0, 1.0, 1.0, 0.0, 0.0)
        val current = CommunityAvatar(pointer = pointer)
        val exact = LocalPublicationSource("exact", "Same name", avatarPointer = pointer)
        val ambiguous = LocalPublicationSource("placeholder", "Same name")
        assertEquals("exact", selectedAvatarVector(listOf(ambiguous, exact), current))
        assertNull(selectedAvatarVector(listOf(ambiguous), current))
        assertNull(selectedAvatarVector(listOf(exact, exact.copy(id = "copy")), current))
    }
}
