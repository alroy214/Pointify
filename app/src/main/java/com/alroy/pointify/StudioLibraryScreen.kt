package com.alroy.pointify

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.*

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun StudioLibraryScreen(
    state: StudioState,
    images: LocalImages,
    wide: Boolean,
    filter: String,
    suggestedFilter: String,
    onFilter: (String) -> Unit,
    onSuggestedFilter: (String) -> Unit,
    actions: DesignActions,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit
) {
    Text(stringResource(R.string.ui_pointers),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
    val tabs=listOf("All","Favorites","My designs","Suggested")
    ScrollableTabRow(selectedTabIndex=tabs.indexOf(filter).coerceAtLeast(0),edgePadding=0.dp) {
        tabs.forEach { tab -> Tab(selected=filter==tab,onClick={onFilter(tab)},text={Text(libraryFilterLabel(tab),maxLines=1)}) }
    }
    if(filter=="Suggested") {
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            (listOf("All styles")+Presets.collections.map{it.name}).forEach{ style ->
                FilterChip(selected=suggestedFilter==style,onClick={onSuggestedFilter(style)},label={Text(libraryFilterLabel(style))})
            }
        }
    }
    if(filter=="All" || filter=="My designs") DesignImportActions(actions.enabled,importImage,importDesign)
    val columns=if(wide) 4 else 2
    val entries=when(filter) {
        "My designs" -> state.saved
        "Favorites" -> (Presets.all+state.saved).filter{it.id in state.favorites}
        "Suggested" -> Presets.collections.firstOrNull{it.name==suggestedFilter}?.pointers ?: Presets.all
        else -> Presets.all+state.saved
    }
    if(entries.isEmpty()) Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        FeaturePanel(stringResource(R.string.ui_nothing_here_yet),if(filter=="Favorites") stringResource(R.string.ui_find_favorite) else stringResource(R.string.ui_make_personal),if(filter=="Favorites") stringResource(R.string.ui_favorite_hint) else stringResource(R.string.ui_save_design_hint))
    }
    if(filter=="All") {
        if(state.saved.isNotEmpty()) {
            Text(stringResource(R.string.ui_my_designs),style=MaterialTheme.typography.titleLarge)
            PointerGrid(state.saved,columns,images,state.favorites,choose,favorite,actions=actions)
        }
        Text(stringResource(R.string.ui_suggested),style=MaterialTheme.typography.titleLarge)
        PointerGrid(Presets.all,columns,images,state.favorites,choose,favorite,markEnd=true)
    } else if(filter=="Suggested" && suggestedFilter=="All styles") {
        Presets.collections.forEach { collection ->
            Text(collection.name,style=MaterialTheme.typography.titleLarge)
            PointerGrid(collection.pointers,columns,images,state.favorites,choose,favorite,markEnd=collection==Presets.collections.last())
        }
    } else PointerGrid(entries,columns,images,state.favorites,choose,favorite,markEnd=true,actions=actions)
}
