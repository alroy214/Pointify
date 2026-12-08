package com.alroy.pointify

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.Presets
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import kotlin.math.roundToInt

/**
 * Emit the natural stage children directly into StudioStageLayout.
 * Do not wrap them in a Column: the stage geometry measures each separately.
 */
@Composable
internal fun StudioHomeScreen(
    state: StudioState,
    images: LocalImages,
    wide: Boolean,
    homeDraft: PointerDesign,
    draft: PointerDesign,
    problem: String?,
    busy: Boolean,
    canApply: Boolean,
    actions: DesignActions,
    tabletScale: Float,
    scale: Float,
    apply: () -> Unit,
    edit: (PointerDesign) -> Unit,
    openDetail: (Screen, DetailAnchor) -> Unit,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    setRemouse: (Boolean) -> Unit,
    showReset: () -> Unit
) {
    HomePointerStage(images, wide, homeDraft, problem, busy, canApply, apply, openDetail)
    HomeLibraryStage(
        state, images, wide, actions, openLibrary, choose, favorite, importImage, importDesign
    )
    HomeEditorStage(draft, tabletScale, scale, edit, openDetail)
    if (communityPage != null) HomeCommunityStage(openDetail)
    HomeSettingsStage(state, openDetail, setRemouse, showReset)
}

@Composable
private fun HomePointerStage(
    images: LocalImages,
    wide: Boolean,
    homeDraft: PointerDesign,
    problem: String?,
    busy: Boolean,
    canApply: Boolean,
    apply: () -> Unit,
    openDetail: (Screen, DetailAnchor) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stage-Home"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        if (problem != null) {
            Surface(shape = panelShape, color = MaterialTheme.colorScheme.errorContainer) {
                Text(
                    problem,
                    Modifier.fillMaxWidth().padding(StudioDimensions.PanelPadding),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
        Text(
            stringResource(R.string.ui_your_studio),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold
        )
        Hero(homeDraft, images, wide, labelTag = "home-preview-label")
        Row(
            Modifier.fillMaxWidth(),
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
                    openDetail(Screen.Editor, DetailAnchor.Top)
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
    importDesign: () -> Unit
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
                state, columns, images, actions, openLibrary, choose, favorite,
                importImage, importDesign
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
    columns: Int,
    images: LocalImages,
    actions: DesignActions,
    openLibrary: (LibraryFilter) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit
) {
    SectionLink(
        stringResource(
            R.string.ui_my_designs
        ),
        pluralStringResource(
            R.plurals.ui_design_count,
            state.saved.size,
            state.saved.size
        ),
        {
            openLibrary(LibraryFilter.MyDesigns)
        },
        icon = StudioGlyph.Library
    )
    if (state.saved.isNotEmpty()) {
        PointerGrid(
            state.saved.take(columns),
            columns,
            images,
            state.favorites,
            choose,
            favorite,
            actions = actions
        )
    }
    DesignImportActions(actions.enabled, importImage, importDesign)
}

@Composable
private fun HomeEditorStage(
    draft: PointerDesign,
    tabletScale: Float,
    scale: Float,
    edit: (PointerDesign) -> Unit,
    openDetail: (Screen, DetailAnchor) -> Unit
) {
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
                openDetail(Screen.Editor, DetailAnchor.Top)
            }
        ) {
            QuickPointerAdjustments(draft, edit)
            MiniDivider()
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
                stringResource(
                    R.string.ui_display_scale_summary,
                    (
                        tabletScale *
                            PointerLimits.PERCENT
                        ).roundToInt(),
                    (scale * PointerLimits.PERCENT).roundToInt()
                ),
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
private fun QuickPointerAdjustments(draft: PointerDesign, edit: (PointerDesign) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.ui_quick_adjustments),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f)
        )
        ResetButton(stringResource(R.string.ui_quick_adjustments)) {
            val defaults = StudioState().draft
            edit(draft.copy(sizeDp = defaults.sizeDp, opacity = defaults.opacity))
        }
    }
    ValueSlider(
        stringResource(R.string.ui_size),
        draft.sizeDp,
        PointerLimits.SIZE,
        SliderValueFormat.SizeDp
    ) {
        edit(draft.copy(sizeDp = it))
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
private fun HomeCommunityStage(openDetail: (Screen, DetailAnchor) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("stage-Community"),
        verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        StudioSection(
            stringResource(R.string.community_host_title),
            stringResource(R.string.community_home_subtitle),
            { openDetail(Screen.Community, DetailAnchor.Top) }
        ) {
            Text(
                stringResource(R.string.community_home_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = { openDetail(Screen.Community, DetailAnchor.Top) },
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = StudioDimensions.PrimaryActionHeight)
            ) {
                StudioVectorIcon(R.drawable.ic_action_nav_community, StudioDimensions.ActionIcon)
                Spacer(Modifier.width(StudioDimensions.IconGap))
                Text(stringResource(R.string.community_home_open))
            }
        }
    }
}

@Composable
private fun HomeSettingsStage(
    state: StudioState,
    openDetail: (Screen, DetailAnchor) -> Unit,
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
                openDetail(Screen.Settings, DetailAnchor.Top)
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
