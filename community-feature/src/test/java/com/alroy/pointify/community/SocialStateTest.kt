package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialStateTest {
    private val state = DesignSocialState("design", "alice", "bob", 2, false)

    @Test
    fun ownerAndOtherViewersCanStarButAnonymousAndPendingCannot() {
        assertTrue(state.canStar)
        assertTrue(state.copy(viewerId = "alice").canStar)
        assertFalse(state.copy(viewerId = null).canStar)
        assertFalse(state.copy(submitting = true).canStar)
    }

    @Test
    fun commentsAreFilteredByStableCreatorIdentity() {
        val first = CommunityComment("alice", "Same name", "Hello")
        val second = CommunityComment("bob", "Same name", "Hi")
        assertEquals(listOf(second), visibleComments(state.copy(comments = listOf(first, second)), setOf("alice")))
    }

    @Test
    fun commentsRequireNonblankBoundedText() {
        assertEquals("Hello", validComment(" Hello "))
        assertNull(validComment(" "))
        assertNull(validComment("x".repeat(501)))
        assertEquals(500, validComment("x".repeat(500))?.length)
    }

    @Test
    fun reactionsAreStandardAndRejectArbitraryText() {
        assertTrue(communityReactions.size > 200)
        assertEquals(communityReactions.size, communityReactions.toSet().size)
        assertTrue(validCommunityReaction("🐙"))
        assertFalse(validCommunityReaction("hello"))
        assertFalse(validCommunityReaction("🔥🔥"))
        assertFalse(state.canReact)
        assertTrue(state.copy(reactionsAvailable = true).canReact)
        assertFalse(state.copy(reactionsAvailable = true, viewerId = null).canReact)
    }

    @Test
    fun creatorMetadataIsBounded() {
        assertTrue(validCreatorProfile(CreatorProfile("a", "Alice", "")))
        assertFalse(validCreatorProfile(CreatorProfile("a", " ", "")))
        assertFalse(validCreatorProfile(CreatorProfile("a", "Alice", "x".repeat(161))))
    }
}
