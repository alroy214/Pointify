package com.alroy.pointify
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.Presets
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun StudioLibraryScreen(
    state: StudioState,
    images: LocalImages,
    wide: Boolean,
    filter: LibraryFilter,
    suggestedFilter: PresetStyle?,
    onFilter: (LibraryFilter) -> Unit,
    onSuggestedFilter: (PresetStyle?) -> Unit,
    actions: DesignActions,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    canEditNew: Boolean,
    editNew: () -> Unit
) {
    Text(
        stringResource(R.string.ui_pointers),
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold
    )
    val tabs = LibraryFilter.entries
    ScrollableTabRow(selectedTabIndex = tabs.indexOf(filter).coerceAtLeast(0), edgePadding = 0.dp) {
        tabs.forEach { tab ->
            Tab(selected = filter == tab, onClick = {
                onFilter(tab)
            }, text = { Text(tab.displayLabel(), maxLines = 1) })
        }
    }
    if (filter == LibraryFilter.Suggested) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf<PresetStyle?>(null) + PresetStyle.entries).forEach { style ->
                FilterChip(selected = suggestedFilter == style, onClick = {
                    onSuggestedFilter(style)
                }, label = {
                    Text(style?.displayLabel() ?: stringResource(R.string.ui_all_styles))
                })
            }
        }
    }
    if (filter == LibraryFilter.All ||
        filter == LibraryFilter.MyDesigns
    ) {
        DesignImportActions(actions.enabled, importImage, importDesign) {
            OutlinedButton(
                onClick = editNew,
                enabled = canEditNew,
                modifier = Modifier.testTag("library-edit-new")
            ) {
                Text(stringResource(R.string.ui_library_edit_new_cursor))
            }
        }
    }
    val columns = if (wide) 4 else 2
    val entries = libraryEntries(state, filter, suggestedFilter)
    if (entries.isEmpty()) {
        LibraryEmptyState(filter) {
            onSuggestedFilter(null)
            onFilter(LibraryFilter.Suggested)
        }
    } else {
        LibraryResults(
            state, images, filter, suggestedFilter, actions, choose, favorite, columns, entries
        )
    }
}

private fun libraryEntries(
    state: StudioState,
    filter: LibraryFilter,
    suggestedFilter: PresetStyle?
): List<SavedPointer> = when (filter) {
    LibraryFilter.MyDesigns -> state.saved
    LibraryFilter.Favorites -> (Presets.all + state.saved).filter { it.id in state.favorites }
    LibraryFilter.Suggested -> Presets.collections.firstOrNull {
        it.style == suggestedFilter
    }?.pointers
        ?: Presets.all
    LibraryFilter.All -> Presets.all + state.saved
}

@Composable
private fun LibraryEmptyState(filter: LibraryFilter, browseSuggested: () -> Unit) {
    val favorites = filter == LibraryFilter.Favorites
    Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        Panel(stringResource(R.string.ui_nothing_here_yet)) {
            Text(
                stringResource(
                    if (favorites) R.string.ui_find_favorite else R.string.ui_make_personal
                ),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(
                    if (favorites) R.string.ui_favorite_hint else R.string.ui_save_design_hint
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (favorites) {
                EditorSecondaryButton(
                    onClick = browseSuggested,
                    modifier = Modifier.testTag("library-browse-suggested")
                ) {
                    Text(stringResource(R.string.ui_browse_suggested))
                }
            }
        }
    }
}

@Composable
private fun LibraryResults(
    state: StudioState,
    images: LocalImages,
    filter: LibraryFilter,
    suggestedFilter: PresetStyle?,
    actions: DesignActions,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    columns: Int,
    entries: List<SavedPointer>
) {
    if (filter == LibraryFilter.All) {
        if (state.saved.isNotEmpty()) {
            Text(
                stringResource(R.string.ui_my_designs),
                style = MaterialTheme.typography.titleLarge
            )
            PointerGrid(
                state.saved,
                columns,
                images,
                state.favorites,
                choose,
                favorite,
                actions = actions
            )
        }
        Text(stringResource(R.string.ui_suggested), style = MaterialTheme.typography.titleLarge)
        PointerGrid(Presets.all, columns, images, state.favorites, choose, favorite, markEnd = true)
    } else if (filter == LibraryFilter.Suggested && suggestedFilter == null) {
        Presets.collections.forEach { collection ->
            Text(collection.style.displayLabel(), style = MaterialTheme.typography.titleLarge)
            PointerGrid(
                collection.pointers,
                columns,
                images,
                state.favorites,
                choose,
                favorite,
                markEnd =
                collection == Presets.collections.last()
            )
        }
    } else {
        PointerGrid(
            entries,
            columns,
            images,
            state.favorites,
            choose,
            favorite,
            markEnd = true,
            actions = if (filter ==
                LibraryFilter.MyDesigns
            ) {
                actions
            } else {
                actions.copy(publish = null)
            }
        )
    }
}
