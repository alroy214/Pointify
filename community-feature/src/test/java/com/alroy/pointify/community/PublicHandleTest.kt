package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Test

class PublicHandleTest {
    @Test fun onlyValidHandlesAreDisplayed() {
        assertEquals("@pointy", publicHandle("pointy"))
        assertEquals("@user_123", publicHandle("user_123"))
        for (value in listOf(null, "", "Real Name", "person@example.com", "@user", "ab", "a".repeat(21))) {
            assertEquals("", publicHandle(value))
        }
    }
}
