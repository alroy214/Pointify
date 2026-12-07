package com.alroy.pointify

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.SavedPointer

@Composable
internal fun StudioDialogs(
    showExit: Boolean,
    pageTitle: String,
    dismissExit: () -> Unit,
    confirmExit: () -> Unit,
    removeDesign: SavedPointer?,
    dismissRemove: () -> Unit,
    confirmRemove: (SavedPointer) -> Unit,
    saveDialog: Boolean,
    savedNames: List<String>,
    dismissSave: () -> Unit,
    save: (String) -> Unit,
    resetOptions: Boolean,
    dismissResetOptions: () -> Unit,
    showSettingsReset: () -> Unit,
    showFactoryReset: () -> Unit,
    confirmSettingsReset: Boolean,
    dismissSettingsReset: () -> Unit,
    resetSettings: () -> Unit,
    confirmFactoryReset: Boolean,
    dismissFactoryReset: () -> Unit,
    factoryReset: () -> Unit,
    confirmRestore: Boolean,
    dismissRestore: () -> Unit,
    restore: () -> Unit,
    about: Boolean,
    dismissAbout: () -> Unit,
    versionName: () -> String?,
    busy: Boolean,
    savingDesign: Boolean
) {
    if(showExit) {
        AlertDialog(onDismissRequest=dismissExit,
            title={Text("Leave $pageTitle?")},
            text={Text("Unsaved editor changes will be discarded. Save a design to keep it in your library, or Apply to change the Home pointer.")},
            confirmButton={TextButton(onClick=confirmExit){Text("Leave")}},
            dismissButton={TextButton(onClick=dismissExit){Text("Stay here")}})
    }
    removeDesign?.let { p ->
        AlertDialog(onDismissRequest=dismissRemove,title={Text("Remove design?")},
            text={Text("Remove \"${p.name}\" from My designs?")},
            confirmButton={TextButton(enabled=!busy&&!savingDesign,onClick={confirmRemove(p)}){Text("Remove")}},dismissButton={TextButton(onClick=dismissRemove){Text("Cancel")}})
    }
    if(saveDialog) {
        var name by rememberSaveable {mutableStateOf("")}
        val suggestedName=nextMouseDesignName(savedNames)
        AlertDialog(onDismissRequest={if(!savingDesign) dismissSave()},
            title={Text("Save your design")},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Design name",style=MaterialTheme.typography.labelMedium)
                if (savingDesign) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Saving design…", style=MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(value=name,onValueChange={name=it.take(40)},enabled=!savingDesign,
                    modifier=Modifier.fillMaxWidth().testTag("design-name"),placeholder={Text(suggestedName)},
                    singleLine=true,keyboardOptions=KeyboardOptions(capitalization=KeyboardCapitalization.Words))
            }},
            confirmButton={TextButton(enabled=!savingDesign,onClick={
                save(name.trim().ifBlank { suggestedName })
            }){Text("Save")}},
            dismissButton={TextButton(enabled=!savingDesign,onClick=dismissSave){Text("Cancel")}})
    }
    if(resetOptions) AlertDialog(
        onDismissRequest={if(!busy) dismissResetOptions()},
        title={Text("Reset options")},
        text={Column {
            SectionLink("Reset settings","Restore preferences and appearance. Keep your designs.",{
                if(!busy&&!savingDesign) showSettingsReset()
            })
            MiniDivider()
            SectionLink("Factory reset","Delete Pointify data and restore its defaults.",{
                if(!busy) showFactoryReset()
            })
        }},
        confirmButton={TextButton(enabled=!busy,onClick=dismissResetOptions){Text("Cancel")}})
    if(confirmSettingsReset) AlertDialog(
        onDismissRequest={if(!busy) dismissSettingsReset()},
        title={Text("Reset settings?")},
        text={Text("Restore Pointify's preferences and appearance to their defaults. Your saved designs, favorites and current pointer design will be kept.")},
        confirmButton={TextButton(enabled=!busy&&!savingDesign,onClick=resetSettings){Text("Reset settings")}},
        dismissButton={TextButton(enabled=!busy,onClick=dismissSettingsReset){Text("Cancel")}})
    if(confirmFactoryReset) AlertDialog(
        onDismissRequest={if(!busy) dismissFactoryReset()},
        icon={CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error){ActionGlyph("shield-alert")}},
        title={Text("Confirm factory reset?")},
        text={Text("This permanently deletes Pointify's saved designs, imported images, favorites, custom colors and preferences. It does not reset your device. Exported files outside Pointify are not deleted.")},
        confirmButton={TextButton(enabled=!busy,onClick=factoryReset,colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("Factory reset")}},
        dismissButton={TextButton(enabled=!busy,onClick=dismissFactoryReset){Text("Cancel")}})
    if(confirmRestore) AlertDialog(onDismissRequest=dismissRestore,title={Text("Restore system pointer?")},text={Text("Your saved designs stay in the library.")},confirmButton={TextButton(onClick=restore){Text("Restore")}},dismissButton={TextButton(onClick=dismissRestore){Text("Cancel")}})
    if(about) AlertDialog(onDismissRequest=dismissAbout,title={Text("Pointify")},text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){Text("Custom Mouse Pointers · "+(versionName() ?: "Unknown"));Text("Android 10+ app compatibility. Native pointer customization requires a compatible Samsung firmware; API availability is not a guarantee of support. Other devices and root support are planned.");Text("Independent implementation informed by the CustomCursor and OpenMouse investigations. Launcher artwork from CustomCursor.");Text("Private by design: no internet permission, trackers, Accessibility service or background service. Imported images remain in the app's private storage.");Text("Developer: Eitan Alroy")}},confirmButton={TextButton(onClick=dismissAbout){Text("Done")}})
}
