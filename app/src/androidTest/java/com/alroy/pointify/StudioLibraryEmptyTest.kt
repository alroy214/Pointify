package com.alroy.pointify

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.Presets
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioLibraryEmptyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyFavoritesOpensSuggestedWithoutRetainingPreviousStyle() {
        val selection = mutableStateOf(LibraryFilter.Favorites)
        val style = mutableStateOf<PresetStyle?>(PresetStyle.Dex)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioLibraryScreen(
                        state = StudioState(),
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        filter = selection.value,
                        suggestedFilter = style.value,
                        onFilter = { selection.value = it },
                        onSuggestedFilter = { style.value = it },
                        actions = DesignActions(emptySet(), false, {}, {}, {}),
                        choose = {},
                        favorite = {},
                        importImage = {},
                        importDesign = {},
                        canEditNew = false,
                        editNew = {}
                    )
                }
            }
        }
        val browse = compose.onNodeWithTag("library-browse-suggested")
        browse.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(LibraryFilter.Suggested, selection.value)
            assertNull(style.value)
        }
        browse.assertDoesNotExist()
    }

    @Test
    fun savedDesignsStripShowsTwoItemsAndReversesChronologicalOrderInRtl() {
        val designs = Presets.all.take(4)
        val width = mutableStateOf(320.dp)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    Column(Modifier.width(width.value).verticalScroll(rememberScrollState())) {
                        HomeSavedDesignStrip(
                            state = StudioState(saved = designs),
                            images = LocalImages(LocalContext.current),
                            actions = DesignActions(emptySet(), true, {}, {}, {}),
                            choose = {},
                            favorite = {}
                        )
                    }
                }
            }
        }
        fun card(index: Int) = compose.onNodeWithTag("home-saved-card-${designs[index].id}")
        fun verifyPair(first: Int, second: Int, hidden: Int) {
            val strip = compose.onNodeWithTag("home-my-designs-carousel")
                .fetchSemanticsNode().boundsInRoot
            val a = card(first).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val b = card(second).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(a.width, b.width, 1.5f)
            assertEquals(strip.right, a.right, 1.5f)
            assertEquals(strip.left, b.left, 1.5f)
            card(hidden).assertIsNotDisplayed()
        }
        val sort = compose.onNodeWithTag("home-my-designs-sort")
        for (windowWidth in listOf(320.dp, 600.dp)) {
            compose.runOnIdle { width.value = windowWidth }
            verifyPair(3, 2, 1)
            card(0).performScrollTo().assertIsDisplayed()
            sort.performClick()
            verifyPair(0, 1, 2)
            sort.performClick()
        }
    }

    @Test
    fun newCursorIsASeparateActionAlongsideBothImports() {
        val canEditNew = mutableStateOf(false)
        val selection = mutableStateOf(LibraryFilter.All)
        var newClicks = 0
        var importClicks = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, 1f),
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MaterialTheme {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        StudioLibraryScreen(
                            state = StudioState(),
                            images = LocalImages(LocalContext.current),
                            wide = false,
                            filter = selection.value,
                            suggestedFilter = null,
                            onFilter = { selection.value = it },
                            onSuggestedFilter = {},
                            actions = DesignActions(emptySet(), true, {}, {}, {}),
                            choose = {},
                            favorite = {},
                            importImage = { importClicks++ },
                            importDesign = { importClicks++ },
                            canEditNew = canEditNew.value,
                            editNew = { newClicks++ }
                        )
                    }
                }
            }
        }
        for (filter in LibraryFilter.entries) {
            compose.runOnIdle { selection.value = filter }
            compose.onNodeWithTag("library-filter-${filter.name}").assertIsSelected()
            assertQuickActionsAboveTabs()
        }
        val image = compose.onNodeWithTag("import-image").assertIsDisplayed()
        val file = compose.onNodeWithTag("import-design").assertIsDisplayed()
        val editNew = compose.onNodeWithTag("library-edit-new")
        editNew.assertIsDisplayed().assertIsNotEnabled()
        assertEquals(
            image.fetchSemanticsNode().boundsInRoot.top,
            file.fetchSemanticsNode().boundsInRoot.top,
            0.5f
        )
        assertEquals(
            image.fetchSemanticsNode().boundsInRoot.top,
            editNew.fetchSemanticsNode().boundsInRoot.top,
            0.5f
        )
        compose.runOnIdle { canEditNew.value = true }
        editNew.performClick()
        compose.runOnIdle {
            assertEquals(1, newClicks)
            assertEquals(0, importClicks)
        }
    }

    @Test
    fun fourLibraryTabsFillWidthInBothDirections() {
        val width = mutableStateOf(320.dp)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val selected = mutableStateOf(LibraryFilter.All)
        var fixtureDensity = 0f
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                fixtureDensity = minOf(LocalDensity.current.density, constraints.maxWidth / 600f)
                CompositionLocalProvider(
                    LocalDensity provides Density(fixtureDensity, 1f),
                    LocalLayoutDirection provides direction.value
                ) {
                    MaterialTheme {
                        Column(Modifier.width(width.value)) {
                            LibraryFilterTabs(selected.value) { selected.value = it }
                        }
                    }
                }
            }
        }
        for (layout in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            for (windowWidth in listOf(320.dp, 600.dp)) {
                compose.runOnIdle {
                    direction.value = layout
                    width.value = windowWidth
                }
                val row = compose.onNodeWithTag(
                    "library-filter-tabs"
                ).fetchSemanticsNode().boundsInRoot
                assertEquals(windowWidth.value * fixtureDensity, row.width, 1.5f)
                val tabs = LibraryFilter.entries.map { filter ->
                    compose.onNodeWithTag("library-filter-${filter.name}")
                        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                }
                tabs.forEach { assertEquals(row.width / 4f, it.width, 1.5f) }
                assertEquals(row.left, tabs.minOf { it.left }, 1.5f)
                assertEquals(row.right, tabs.maxOf { it.right }, 1.5f)
                val logicalFirst = if (layout == LayoutDirection.Rtl) row.right else row.left
                val physicalFirst = if (layout ==
                    LayoutDirection.Rtl
                ) {
                    tabs.first().right
                } else {
                    tabs.first().left
                }
                assertEquals(logicalFirst, physicalFirst, 1.5f)
                compose.onNodeWithTag("library-filter-MyDesigns").performClick().assertIsSelected()
            }
        }
    }

    @Test
    fun swipeLibraryBodyTraversesTabsAndDoesNotConsumeVerticalScrolling() {
        val fixture = LibrarySwipeFixture()
        compose.setContent { fixture.Content() }
        for (layout in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            compose.runOnIdle {
                fixture.direction.value = layout
                fixture.selected.value = LibraryFilter.All
                fixture.changes.clear()
            }
            verifyLibraryBodySwipes(layout, fixture.changes)
        }
        compose.runOnIdle {
            fixture.state.value =
                StudioState(favorites = Presets.all.map { it.id }.toSet())
        }
        verifyCardClickDoesNotChangeTab(fixture)
        val content = compose.onNodeWithTag("library-filter-content").assertIsDisplayed()
        val initialScroll = compose.runOnIdle { fixture.scroll.value }
        val before = compose.runOnIdle { fixture.changes.toList() }
        content.performTouchInput {
            swipe(Offset(center.x, height * .8f), Offset(center.x, height * .2f))
        }
        compose.runOnIdle {
            assertTrue(fixture.scroll.value > initialScroll)
            assertEquals(LibraryFilter.All, fixture.selected.value)
            assertEquals(before, fixture.changes)
        }
        // In RTL the actual body swipe advances one tab and resets the active Detail viewport.
        content.performTouchInput {
            swipe(Offset(width * .15f, center.y), Offset(width * .85f, center.y))
        }
        compose.onNodeWithTag("library-filter-Favorites").assertIsSelected()
        compose.runOnIdle {
            assertEquals(0, fixture.scroll.value)
            assertTrue(fixture.scroll.maxValue > 0)
            assertNull(fixture.navigation.scroll.pendingDetail)
            assertEquals(Screen.Library, fixture.navigation.page)
            assertEquals(before + LibraryFilter.Favorites, fixture.changes)
        }
    }

    private fun verifyCardClickDoesNotChangeTab(fixture: LibrarySwipeFixture) {
        val pointer = Presets.all.first()
        val description = compose.runOnIdle { fixture.firstCardDescription }
        val changesBefore = compose.runOnIdle { fixture.changes.toList() }
        compose.onNodeWithContentDescription(description).performScrollTo().assertIsDisplayed()
            .performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(listOf(pointer.id), fixture.chosen)
            assertEquals(changesBefore, fixture.changes)
            assertEquals(LibraryFilter.All, fixture.selected.value)
        }
    }

    private class LibrarySwipeFixture {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val selected = mutableStateOf(LibraryFilter.All)
        val state = mutableStateOf(StudioState())
        val scroll = ScrollState(0)
        val changes = mutableListOf<LibraryFilter>()
        val chosen = mutableListOf<String>()
        var firstCardDescription = ""
        val navigation = StudioNavigationState(
            mutableStateOf(Screen.Library.name),
            mutableStateOf<String?>(null),
            mutableStateOf<String?>(null),
            mutableStateOf<String?>(null),
            mutableStateOf(false),
            ScrollState(0),
            ScrollState(0),
            scroll,
            ScrollState(0),
            StudioEditorState(StudioState()),
            {},
            { true }
        )

        @Composable
        fun Content() {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                MaterialTheme {
                    firstCardDescription =
                        stringResource(
                            R.string.a11y_choose_design,
                            Presets.all.first().displayName()
                        )
                    StudioDetailLayout(
                        Modifier.fillMaxSize(),
                        scroll,
                        navigation.scroll.pendingDetail,
                        navigation.scroll::completeDetailAnchor,
                        wide = false,
                        compact = true
                    ) {
                        StudioLibraryScreen(
                            state = state.value,
                            images = LocalImages(LocalContext.current),
                            wide = false,
                            filter = selected.value,
                            suggestedFilter = null,
                            onFilter = { next ->
                                if (next != selected.value) {
                                    changes.add(next)
                                    selected.value = next
                                    navigation.openDetail(Screen.Library, DetailAnchor.Top)
                                }
                            },
                            onSuggestedFilter = {},
                            actions = DesignActions(emptySet(), true, {}, {}, {}),
                            choose = { chosen.add(it.id) },
                            favorite = {},
                            importImage = {},
                            importDesign = {},
                            canEditNew = true,
                            editNew = {}
                        )
                    }
                }
            }
        }
    }

    private fun verifyLibraryBodySwipes(layout: LayoutDirection, changes: List<LibraryFilter>) {
        val content = compose.onNodeWithTag("library-filter-content")
        fun swipeBody(forward: Boolean) {
            val movesRight = forward == (layout == LayoutDirection.Rtl)
            content.performTouchInput {
                val start = if (movesRight) .15f else .85f
                val end = 1f - start
                swipe(Offset(width * start, center.y), Offset(width * end, center.y))
            }
        }
        for (filter in LibraryFilter.entries.drop(1)) {
            swipeBody(true)
            compose.onNodeWithTag("library-filter-${filter.name}").assertIsSelected()
        }
        swipeBody(true)
        for (filter in LibraryFilter.entries.dropLast(1).reversed()) {
            swipeBody(false)
            compose.onNodeWithTag("library-filter-${filter.name}").assertIsSelected()
        }
        swipeBody(false)
        compose.runOnIdle {
            assertEquals(
                LibraryFilter.entries.drop(1) + LibraryFilter.entries.dropLast(1).reversed(),
                changes
            )
        }
    }

    private fun assertQuickActionsAboveTabs() {
        val title = compose.onNodeWithTag("library-title").fetchSemanticsNode().boundsInRoot
        val tabs = compose.onNodeWithTag("library-filter-tabs").fetchSemanticsNode().boundsInRoot
        for (tag in listOf("import-image", "import-design", "library-edit-new")) {
            compose.onAllNodesWithTag(tag).assertCountEquals(1)
            val action = compose.onNodeWithTag(tag).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue(title.bottom <= action.top + 0.5f)
            assertTrue(action.bottom <= tabs.top + 0.5f)
        }
    }
}
