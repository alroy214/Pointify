package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioFileOperationsTest {
    @Test
    fun preservesUniqueNamesAndIncrementsExistingSuffix() {
        assertEquals("Pointer", uniqueImportedDesignName("Pointer", emptySet()))
        assertEquals(
            "Pointer (3)",
            uniqueImportedDesignName("Pointer", setOf("Pointer", "Pointer (2)"))
        )
    }

    @Test
    fun truncatesWithoutSplittingSurrogatePairs() {
        val name = "x".repeat(35) + "🖱" + "abc"
        assertEquals("x".repeat(35) + " (2)", uniqueImportedDesignName(name, setOf(name)))
    }
}
