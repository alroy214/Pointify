package com.alroy.pointify

import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdateDirectionTest {
    @Test
    fun hebrewReleaseLineKeepsVersionAndPunctuationIsolated() {
        val version = "0.2.41-preview-1657"
        val formatted = isolatedUpdateVersion(version, LayoutDirection.Rtl)
        assertEquals("\u2066$version\u2069", formatted)
    }

    @Test
    fun englishAndSpanishVersionsStayUnmodified() {
        listOf("0.2.41-preview-1657", "0.2.41+release.2", "1657").forEach { version ->
            assertEquals(version, isolatedUpdateVersion(version, LayoutDirection.Ltr))
        }
    }
}
