package com.alroy.pointify

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.Presets
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import kotlin.math.roundToInt

private const val HOME_SAVED_DESIGN_LIMIT = 2

/**
 * Emit each natural stage directly into StudioStageLayout.
 * Do not wrap them in a Column: the stage geometry measures each separately.
 */
@Composable
internal fun StudioHomeScreen(
    state: StudioState,
    images: LocalImages,
    wide: Boolean,
    homeDraft: PointerDesign,
    draft: PointerDesign,
    problem: StudioPointerMessage?,
    busy: Boolean,
    canApply: Boolean,
    actions: DesignActions,
    apply: () -> Unit,
    edit: (PointerDesign) -> Unit,
    openDetail: (Screen, DetailAnchor?) -> Unit,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    setRemouse: (Boolean) -> Unit,
    canEditNew: Boolean,
    editNew: () -> Unit,
    showReset: () -> Unit,
    accountProfile: (@Composable () -> Unit)? = null
) {
    HomePointerStage(
        images,
        wide,
        homeDraft,
        draft,
        problem,
        busy,
        canApply,
        apply,
        edit,
        openDetail
    )
    HomeLibraryStage(
        state, images, wide, actions, openLibrary, choose, favorite, importImage, importDesign,
        canEditNew, editNew
    )
    HomeEditorStage(draft, openDetail)
    if (COMMUNITY_TABLET_ENABLED) {
        CommunityHomeShowcase { openDetail(Screen.Community, null) }
    }
    HomeSettingsStage(state, openDetail, setRemouse, showReset)
    if (accountProfile != null) {
        Box(Modifier.fillMaxWidth().testTag("studio-home-profile")) { accountProfile() }
    }
}

@Composable
internal fun HomePointerStage(
    images: LocalImages,
    wide: Boolean,
    homeDraft: PointerDesign,
    draft: PointerDesign,
    problem: StudioPointerMessage?,
    busy: Boolean,
    canApply: Boolean,
    apply: () -> Unit,
    edit: (PointerDesign) -> Unit,
    openDetail: (Screen, DetailAnchor?) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stage-Home"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        HomePointerHeading(problem)
        Hero(
            homeDraft,
            images,
            wide,
            labelTag = "home-preview-label",
            cardModifier = Modifier.testTag("home-preview-card"),
            compactMotionCard = true
        ) {
            QuickPointerAdjustments(draft, edit)
            Row(
                Modifier.fillMaxWidth().testTag("home-preview-actions"),
                horizontalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
            ) {
                Button(
                    onClick = {
                        apply()
                    },
                    enabled = canApply,
                    modifier = Modifier.weight(
                        1f
                    ).heightIn(min = StudioDimensions.PrimaryActionHeight)
                ) {
                    ActionGlyph(StudioGlyph.Apply)
                    Spacer(Modifier.width(StudioDimensions.IconGap))
                    Text(
                        if (busy) {
                            stringResource(
                                R.string.ui_working
                            )
                        } else {
                            stringResource(R.string.ui_apply_pointer)
                        }
                    )
                }
                OutlinedButton(
                    onClick = {
                        openDetail(Screen.Editor, null)
                    },
                    modifier = Modifier.weight(
                        1f
                    ).heightIn(min = StudioDimensions.PrimaryActionHeight)
                ) {
                    Text(stringResource(R.string.ui_customize))
                }
            }
        }
    }
}

@Composable
internal fun HomePointerHeading(problem: StudioPointerMessage?) {
    Column {
        Column(
            Modifier.fillMaxWidth().testTag(
                "home-pointer-feedback"
            ).semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            }
        ) {
            if (problem != null) {
                StudioProblemBanner(problem)
                Spacer(Modifier.height(StudioDimensions.ContentGap))
            }
        }
        Text(
            stringResource(R.string.ui_your_studio),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun HomeLibraryStage(
    state: StudioState,
    images: LocalImages,
    wide: Boolean,
    actions: DesignActions,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    canEditNew: Boolean,
    editNew: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stage-Library"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        val favorites = (Presets.all + state.saved).filter { it.id in state.favorites }
        val columns = if (wide) 4 else 2
        StudioSection(
            stringResource(
                R.string.ui_pointers
            ),
            stringResource(R.string.ui_your_collection),
            {
                openLibrary(LibraryFilter.All)
            }
        ) {
            SectionLink(
                stringResource(
                    R.string.ui_favorites
                ),
                pluralStringResource(R.plurals.ui_saved_count, favorites.size, favorites.size),
                {
                    openLibrary(LibraryFilter.Favorites)
                },
                icon = StudioGlyph.Heart
            )
            if (favorites.isNotEmpty()) {
                PointerGrid(
                    favorites.take(columns),
                    columns,
                    images,
                    state.favorites,
                    choose,
                    favorite,
                    actions = actions
                )
            }
            MiniDivider()
            HomeSavedDesigns(
                state, images, actions, openLibrary, choose, favorite,
                importImage, importDesign, canEditNew, editNew
            )
            MiniDivider()
            HomeSuggestedDesigns(state, columns, images, openLibrary, choose, favorite)
        }
    }
}

@Composable
private fun HomeSuggestedDesigns(
    state: StudioState,
    columns: Int,
    images: LocalImages,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit
) {
    SectionLink(
        stringResource(
            R.string.ui_suggested
        ),
        stringResource(R.string.ui_explore_collections),
        {
            openLibrary(LibraryFilter.Suggested)
        },
        icon = StudioGlyph.Sparkles
    )
    PointerGrid(
        Presets.featured.take(columns),
        columns,
        images,
        state.favorites,
        choose,
        favorite
    )
}

@Composable
private fun HomeSavedDesigns(
    state: StudioState,
    images: LocalImages,
    actions: DesignActions,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    canEditNew: Boolean,
    editNew: () -> Unit
) {
    SectionLink(
        stringResource(
            R.string.ui_my_designs
        ),
        if (state.saved.size > HOME_SAVED_DESIGN_LIMIT) {
            stringResource(R.string.ui_home_designs_show_all, state.saved.size)
        } else {
            pluralStringResource(R.plurals.ui_design_count, state.saved.size, state.saved.size)
        },
        {
            openLibrary(LibraryFilter.MyDesigns)
        },
        icon = StudioGlyph.Library
    )
    HomeSavedDesignStrip(state, images, actions, choose, favorite)
    LibraryImportAndEditActions(
        actions.enabled,
        importImage,
        importDesign,
        canEditNew,
        editNew,
        editNewTag = "home-library-edit-new"
    )
}

@Composable
internal fun HomeSavedDesignStrip(
    state: StudioState,
    images: LocalImages,
    actions: DesignActions,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit
) {
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    if (state.saved.isNotEmpty()) {
        if (state.saved.size > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { newestFirst = !newestFirst },
                    modifier = Modifier.testTag("home-my-designs-sort")
                ) {
                    val label = if (newestFirst) {
                        R.string.ui_home_designs_newest_first
                    } else {
                        R.string.ui_home_designs_oldest_first
                    }
                    Text(stringResource(label))
                }
            }
        }
        // Reset to the first item when the user reverses the order.
        key(newestFirst) {
            PointerCarousel(
                if (newestFirst) state.saved.asReversed() else state.saved,
                images,
                state.favorites,
                choose,
                favorite,
                actions
            )
        }
    }
}

@Composable
private fun HomeEditorStage(draft: PointerDesign, openDetail: (Screen, DetailAnchor?) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stage-Editor"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        StudioSection(
            stringResource(
                R.string.ui_customize
            ),
            stringResource(R.string.ui_make_the_pointer_yours),
            {
                openDetail(Screen.Editor, null)
            }
        ) {
            SectionLink(
                stringResource(R.string.ui_shape_colors),
                if (draft.imageId ==
                    null
                ) {
                    draft.shape.displayLabel()
                } else {
                    stringResource(R.string.ui_imported_image)
                },
                { openDetail(Screen.Editor, DetailAnchor.Shape) },
                icon = StudioGlyph.Palette
            )
            MiniDivider()
            SectionLink(
                stringResource(R.string.ui_display_scaling),
                displayScaleSummary(draft),
                {
                    openDetail(Screen.Editor, DetailAnchor.Scaling)
                },
                icon = StudioGlyph.Display
            )
            MiniDivider()
            SectionLink(
                stringResource(
                    R.string.ui_click_point
                ),
                stringResource(R.string.ui_adjust_precision),
                {
                    openDetail(Screen.Editor, DetailAnchor.Precision)
                },
                icon = StudioGlyph.Target
            )
        }
    }
}

@Composable
private fun displayScaleSummary(draft: PointerDesign): String = stringResource(
    R.string.display_external_size,
    (draft.externalMultiplier * PointerLimits.PERCENT).roundToInt()
)

@Composable
private fun QuickPointerAdjustments(draft: PointerDesign, edit: (PointerDesign) -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag("home-preview-quick-adjustments"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(R.string.ui_quick_adjustments),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f)
        )
        ResetButton(stringResource(R.string.ui_quick_adjustments)) {
            val defaults = StudioState().draft
            edit(draft.withBaseSizeDp(defaults.sizeDp).copy(opacity = defaults.opacity))
        }
    }
    ValueSlider(
        stringResource(R.string.ui_size),
        draft.baseSizeDp,
        draft.baseSizeRange,
        SliderValueFormat.SizeDp
    ) {
        edit(draft.withBaseSizeDp(it))
    }
    ValueSlider(
        stringResource(R.string.ui_transparency),
        (1f - draft.opacity) * PointerLimits.PERCENT,
        PointerLimits.TRANSPARENCY_PERCENT,
        SliderValueFormat.Percent
    ) {
        edit(
            draft.copy(
                opacity =
                1f - it / PointerLimits.PERCENT
            )
        )
    }
}

@Composable
private fun HomeSettingsStage(
    state: StudioState,
    openDetail: (Screen, DetailAnchor?) -> Unit,
    setRemouse: (Boolean) -> Unit,
    showReset: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("studio-main-end"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        StudioSection(
            stringResource(
                R.string.ui_settings
            ),
            stringResource(R.string.ui_pointer_behavior_and_app_preferences),
            {
                openDetail(Screen.Settings, null)
            }
        ) {
            ToggleRow(
                stringResource(R.string.ui_remouse_on_boot),
                stringResource(R.string.ui_reapply_the_last_pointer_after_restart),
                state.remouseOnBoot
            ) { enabled ->
                setRemouse(enabled)
            }
            MiniDivider()
            BackgroundWorkNotificationSetting()
            MiniDivider()
            SectionLink(
                stringResource(R.string.ui_app_appearance),
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.S &&
                    state.dynamic
                ) {
                    stringResource(R.string.ui_wallpaper_colors)
                } else {
                    state.theme.displayLabel()
                },
                {
                    openDetail(Screen.Settings, DetailAnchor.Appearance)
                },
                icon = StudioGlyph.Palette
            )
            MiniDivider()
            SectionLink(
                stringResource(
                    R.string.ui_about
                ),
                stringResource(R.string.ui_privacy_and_app_details),
                {
                    openDetail(Screen.Settings, DetailAnchor.About)
                },
                icon = StudioGlyph.Info
            )
            MiniDivider()
            SectionLink(
                stringResource(R.string.ui_reset),
                stringResource(R.string.ui_settings_and_factory_reset),
                showReset,
                icon = StudioGlyph.Reset
            )
        }
    }
}
