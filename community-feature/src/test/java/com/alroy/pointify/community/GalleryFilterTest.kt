package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryFilterTest {
    private val designs = listOf(
        GalleryDesign("1", "alice", "Alice", "Blue arrow", "Classic cursor", CommunityCategory.CLASSIC, 2),
        GalleryDesign("2", "bob", "Bob", "Dot", "Blue minimal", CommunityCategory.MINIMAL, 0),
    )

    @Test
    fun blankSearchPreservesPageOrder() {
        assertEquals(designs, filterGallery(designs, GalleryFilter(search = "  ")))
    }

    @Test
    fun searchMatchesTitleDescriptionAndCreatorIgnoringCase() {
        assertEquals(designs, filterGallery(designs, GalleryFilter(search = " BLUE ")))
        assertEquals(listOf(designs[1]), filterGallery(designs, GalleryFilter(search = "BOB")))
    }

    @Test
    fun categoryAndCreatorIgnoreApplyTogether() {
        val filter = GalleryFilter(search = "blue", category = CommunityCategory.CLASSIC)
        assertEquals(listOf(designs[0]), filterGallery(designs, filter))
        assertEquals(emptyList<GalleryDesign>(), filterGallery(designs, filter.copy(ignoredCreators = setOf("alice"))))
    }

    @Test
    fun ignoredCreatorIsExcludedFromUnfilteredGallery() {
        assertEquals(listOf(designs[1]), filterGallery(designs, GalleryFilter(ignoredCreators = setOf("alice"))))
    }
    @Test
    fun selectionUsesCurrentSnapshotAndIgnoresSearchFilter() {
        val state = GalleryState(
            designs = designs,
            selectedDesignId = "1",
            filter = GalleryFilter(search = "not found"),
        )
        assertEquals(designs[0], selectedDesign(state))
        val updated = designs[0].copy(rating = 9)
        assertEquals(updated, selectedDesign(state.copy(designs = listOf(updated))))
    }

    @Test
    fun missingOrIgnoredDesignCannotBeSelected() {
        val state = GalleryState(designs = designs, selectedDesignId = "1")
        assertEquals(null, selectedDesign(state.copy(designs = emptyList())))
        assertEquals(null, selectedDesign(state.copy(filter = GalleryFilter(ignoredCreators = setOf("alice")))))
    }
}
