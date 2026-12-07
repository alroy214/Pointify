package com.alroy.pointify

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.*
import kotlin.math.roundToInt

/**
 * Emit the four natural stage children directly into StudioStageLayout.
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
    openDetail: (Screen, String) -> Unit,
    openLibrary: (String) -> Unit,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    setRemouse: (Boolean) -> Unit,
    showReset: () -> Unit
) {
    Column(modifier=Modifier.fillMaxWidth().testTag("stage-Home"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if (problem != null) {
    Surface(shape=panelShape,color=MaterialTheme.colorScheme.errorContainer) {
        Text(problem,Modifier.fillMaxWidth().padding(16.dp),color=MaterialTheme.colorScheme.onErrorContainer)
    }
    }
        Text("Your studio",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
        Hero(homeDraft,images,wide,labelTag="home-preview-label")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Button(onClick={apply()},enabled=canApply,modifier=Modifier.weight(1f).heightIn(min=52.dp)) { ActionGlyph(StudioGlyph.Apply); Spacer(Modifier.width(8.dp)); Text(if(busy) "Working…" else "Apply pointer") }
            OutlinedButton(onClick={openDetail(Screen.Editor,"top")},modifier=Modifier.weight(1f).heightIn(min=52.dp)) { Text("Customize") }
        }
    }
    Column(modifier=Modifier.fillMaxWidth().testTag("stage-Library"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        val favorites=(Presets.all+state.saved).filter { it.id in state.favorites }
        val columns=if(wide) 4 else 2
        StudioSection("Pointers","Your collection", {openLibrary("All")}) {
            SectionLink("Favorites", "${favorites.size} saved", {openLibrary("Favorites")}, icon = StudioGlyph.Heart)
            if(favorites.isNotEmpty()) PointerGrid(favorites.take(columns),columns,images,state.favorites,
                choose,
                favorite,actions=actions)
            MiniDivider()
            SectionLink("My designs", "${state.saved.size} designs", {openLibrary("My designs")}, icon = StudioGlyph.Library)
            if(state.saved.isNotEmpty()) PointerGrid(state.saved.take(columns),columns,images,state.favorites,
                choose,
                favorite,actions=actions)
            DesignImportActions(actions.enabled,importImage,importDesign)
            MiniDivider()
            SectionLink("Suggested", "Explore collections", {openLibrary("Suggested")}, icon = StudioGlyph.Sparkles)
            PointerGrid(Presets.featured.take(columns),columns,images,state.favorites,
                choose,
                favorite)
        }
    }
    Column(modifier=Modifier.fillMaxWidth().testTag("stage-Editor"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        StudioSection("Customize","Make the pointer yours",{openDetail(Screen.Editor,"top")}) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("Quick adjustments",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                ResetButton("Quick adjustments") {
                    val defaults=StudioState().draft
                    edit(draft.copy(sizeDp=defaults.sizeDp,opacity=defaults.opacity))
                }
            }
            ValueSlider("Size",draft.sizeDp,16f..64f," dp"){edit(draft.copy(sizeDp=it))}
            ValueSlider("Transparency",(1f-draft.opacity)*100,0f..90f,"%"){edit(draft.copy(opacity=1f-it/100))}
            MiniDivider()
            SectionLink("Shape & colors", if(draft.imageId==null) draft.shape.label else "Imported image", {openDetail(Screen.Editor,"shape")}, icon = StudioGlyph.Palette)
            MiniDivider()
            SectionLink("Display scaling", "Tablet ${(tabletScale*100).roundToInt()}% · External ${(scale*100).roundToInt()}%", {openDetail(Screen.Editor,"scaling")}, icon = StudioGlyph.Display)
            MiniDivider()
            SectionLink("Click point", "Adjust precision", {openDetail(Screen.Editor,"precision")}, icon = StudioGlyph.Target)
        }
    }
    Column(modifier=Modifier.fillMaxWidth().testTag("studio-main-end"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        StudioSection("Settings","Pointer behavior and app preferences",{openDetail(Screen.Settings,"top")}) {
            ToggleRow("Remouse on boot","Reapply the last pointer after restart.",state.remouseOnBoot){ enabled ->
                setRemouse(enabled)
            }
            MiniDivider()
            SectionLink("App appearance", if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state.dynamic) "Wallpaper colors" else state.theme.name, {openDetail(Screen.Settings,"appearance")}, icon = StudioGlyph.Palette)
            MiniDivider()
            SectionLink("About","Privacy and app details",{openDetail(Screen.Settings,"about")}, icon = StudioGlyph.Info)
            MiniDivider()
            SectionLink("Reset","Settings and factory reset",showReset,icon = StudioGlyph.Reset)
        }
    }
}
