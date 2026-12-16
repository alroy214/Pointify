package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityAvatarTest {
    @Test fun legacyProfilesKeepAutomaticColor() {
        communityAvatarDoodles.indices.forEach { doodle ->
            assertEquals(doodle % AVATAR_BACKGROUND_COUNT, CommunityAvatar(doodle).effectiveBackgroundIndex)
        }
    }

    @Test fun explicitColorsSurviveDoodleChangesAndResetRestoresAutomatic() {
        repeat(AVATAR_BACKGROUND_COUNT) { index ->
            val selected = CommunityAvatar(doodle = 3, backgroundIndex = index)
            assertEquals(index, selected.copy(doodle = 12).effectiveBackgroundIndex)
            assertEquals(3, selected.copy(backgroundIndex = null).effectiveBackgroundIndex)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeColorIsRejected() { CommunityAvatar(backgroundIndex = -1) }

    @Test(expected = IllegalArgumentException::class)
    fun outOfRangeColorIsRejected() { CommunityAvatar(backgroundIndex = AVATAR_BACKGROUND_COUNT) }
}
