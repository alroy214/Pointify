package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.engine.EnablerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StudioDialogs(
    showExit: Boolean,
    pageTitle: String,
    dismissExit: () -> Unit,
    confirmExit: () -> Unit,
    saveAndExit: () -> Unit,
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
    canRestore: Boolean,
    dismissRestore: () -> Unit,
    restore: () -> Unit,
    about: Boolean,
    dismissAbout: () -> Unit,
    versionName: () -> String?,
    busy: Boolean,
    savingDesign: Boolean
) {
    if (showExit) {
        StudioExitDialog(pageTitle, dismissExit, confirmExit, saveAndExit, busy || savingDesign)
    }
    removeDesign?.let { p ->
        AlertDialog(
            onDismissRequest = dismissRemove,
            title = {
                Text(stringResource(R.string.ui_remove_design))
            },
            text = { Text(stringResource(R.string.ui_remove_1_s_from_my_designs, p.name)) },
            confirmButton = {
                TextButton(enabled = !busy && !savingDesign, onClick = {
                    confirmRemove(p)
                }) { Text(stringResource(R.string.ui_remove)) }
            },
            dismissButton = {
                TextButton(onClick = dismissRemove) { Text(stringResource(R.string.ui_cancel)) }
            }
        )
    }
    StudioSaveDialog(saveDialog, savedNames, dismissSave, save, savingDesign)
    StudioResetDialogs(
        resetOptions, dismissResetOptions, showSettingsReset, showFactoryReset,
        confirmSettingsReset, dismissSettingsReset, resetSettings,
        confirmFactoryReset, dismissFactoryReset, factoryReset, busy, savingDesign
    )
    if (confirmRestore) {
        AlertDialog(onDismissRequest = dismissRestore, title = {
            Text(stringResource(R.string.ui_restore_system_pointer))
        }, text = {
            Text(stringResource(R.string.ui_your_saved_designs_stay_in_the_library))
        }, confirmButton = {
            TextButton(
                onClick = restore,
                enabled = canRestore,
                modifier = Modifier.testTag("confirm-restore-original-pointer")
            ) { Text(stringResource(R.string.ui_restore)) }
        }, dismissButton = {
            TextButton(onClick = dismissRestore) { Text(stringResource(R.string.ui_cancel)) }
        })
    }
    StudioAboutDialog(about, dismissAbout, versionName)
}

internal const val POINTIFY_GITHUB_NEW_ISSUE_URL =
    "https://github.com/alroy214/Pointify/issues/new/choose"

@Composable
private fun StudioAboutDialog(
    about: Boolean,
    dismissAbout: () -> Unit,
    versionName: () -> String?
) {
    if (about) {
        val context = LocalContext.current
        val status = produceState<EnablerStatus.Snapshot?>(null, context) {
            value = withContext(Dispatchers.IO) { EnablerStatus.read(context) }
        }
        AlertDialog(onDismissRequest = dismissAbout, title = {
            Text(stringResource(R.string.app_name))
        }, text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(
                        R.string.ui_custom_mouse_pointers_1_s,
                        versionName() ?: stringResource(R.string.ui_unknown)
                    )
                )
                Text(
                    stringResource(
                        R.string.about_android_compatibility
                    )
                )
                Text(
                    stringResource(
                        R.string.about_implementation
                    )
                )
                Text(
                    stringResource(
                        R.string.about_privacy
                    )
                )
                val enabler = status.value
                Text(
                    stringResource(
                        when {
                            enabler == null -> R.string.enabler_status_checking
                            enabler.active -> R.string.enabler_status_active
                            enabler.supported -> R.string.enabler_status_supported
                            enabler.installed -> R.string.enabler_status_installed
                            else -> R.string.enabler_status_missing
                        }
                    )
                )
                Text(stringResource(R.string.ui_developer_eitan_alroy))
                if (booleanResource(R.bool.pointify_github_distribution)) {
                    val uriHandler = LocalUriHandler.current
                    TextButton(
                        onClick = { uriHandler.openUri(POINTIFY_GITHUB_NEW_ISSUE_URL) },
                        modifier = Modifier.testTag("about-github-feedback")
                    ) { Text(stringResource(R.string.about_github_feedback)) }
                }
            }
        }, confirmButton = {
            TextButton(onClick = dismissAbout) { Text(stringResource(R.string.ui_done)) }
        })
    }
}

@Composable
private fun StudioExitDialog(
    pageTitle: String,
    dismissExit: () -> Unit,
    confirmExit: () -> Unit,
    saveAndExit: () -> Unit,
    saving: Boolean
) {
    AlertDialog(
        onDismissRequest = { if (!saving) dismissExit() },
        title = { Text(stringResource(R.string.ui_leave_1_s, pageTitle)) },
        text = {
            Text(
                stringResource(
                    R.string.editor_discard_explanation
                )
            )
        },
        confirmButton = {
            TextButton(
                onClick = saveAndExit,
                enabled = !saving,
                modifier = Modifier.testTag("save-and-leave-editor")
            ) { Text(stringResource(R.string.ui_save_and_leave)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = dismissExit, enabled = !saving) {
                    Text(stringResource(R.string.ui_stay_here))
                }
                TextButton(onClick = confirmExit, enabled = !saving) {
                    Text(stringResource(R.string.ui_leave))
                }
            }
        }
    )
}

@Composable
private fun StudioSaveDialog(
    saveDialog: Boolean,
    savedNames: List<String>,
    dismissSave: () -> Unit,
    save: (String) -> Unit,
    savingDesign: Boolean
) {
    if (saveDialog) {
        var name by rememberSaveable { mutableStateOf("") }
        val context = LocalContext.current
        val suggestedName =
            nextMouseDesignName(savedNames) { context.getString(R.string.default_design_name, it) }
        AlertDialog(
            onDismissRequest = { if (!savingDesign) dismissSave() },
            title = { Text(stringResource(R.string.ui_save_your_design)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.ui_design_name),
                        style = MaterialTheme.typography.labelMedium
                    )
                    if (savingDesign) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(
                            stringResource(R.string.status_saving_design),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name =
                                it.take(com.alroy.pointify.core.PointerLimits.MAX_NAME_LENGTH)
                        },
                        enabled = !savingDesign,
                        modifier = Modifier.fillMaxWidth().testTag("design-name"),
                        placeholder = {
                            Text(suggestedName)
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !savingDesign, onClick = {
                    save(name.trim().ifBlank { suggestedName })
                }) { Text(stringResource(R.string.ui_save)) }
            },
            dismissButton = {
                TextButton(enabled = !savingDesign, onClick = dismissSave) {
                    Text(stringResource(R.string.ui_cancel))
                }
            }
        )
    }
}

@Composable
private fun StudioResetDialogs(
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
    busy: Boolean,
    savingDesign: Boolean
) {
    if (resetOptions) {
        AlertDialog(
            onDismissRequest = { if (!busy) dismissResetOptions() },
            title = { Text(stringResource(R.string.ui_reset_options)) },
            text = {
                Column {
                    SectionLink(
                        stringResource(
                            R.string.ui_reset_settings
                        ),
                        stringResource(
                            R.string.ui_restore_preferences_and_appearance_keep_your_designs
                        ),
                        {
                            if (!busy && !savingDesign) showSettingsReset()
                        },
                        icon = StudioGlyph.Reset
                    )
                    MiniDivider()
                    SectionLink(
                        stringResource(
                            R.string.ui_factory_reset
                        ),
                        stringResource(R.string.ui_delete_pointify_data_and_restore_its_defaults),
                        {
                            if (!busy) showFactoryReset()
                        },
                        icon = StudioGlyph.ShieldAlert
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = dismissResetOptions) {
                    Text(stringResource(R.string.ui_cancel))
                }
            }
        )
    }
    StudioSettingsResetDialog(
        confirmSettingsReset,
        dismissSettingsReset,
        resetSettings,
        busy,
        savingDesign
    )
    StudioFactoryResetDialog(confirmFactoryReset, dismissFactoryReset, factoryReset, busy)
}

@Composable
private fun StudioSettingsResetDialog(
    confirmSettingsReset: Boolean,
    dismissSettingsReset: () -> Unit,
    resetSettings: () -> Unit,
    busy: Boolean,
    savingDesign: Boolean
) {
    if (confirmSettingsReset) {
        AlertDialog(
            onDismissRequest = { if (!busy) dismissSettingsReset() },
            title = { Text(stringResource(R.string.ui_reset_settings_6e5eaacb)) },
            text = {
                Text(
                    stringResource(
                        R.string.reset_settings_explanation
                    )
                )
            },
            confirmButton = {
                TextButton(enabled = !busy && !savingDesign, onClick = resetSettings) {
                    Text(stringResource(R.string.ui_reset_settings))
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = dismissSettingsReset) {
                    Text(stringResource(R.string.ui_cancel))
                }
            }
        )
    }
}

@Composable
private fun StudioFactoryResetDialog(
    confirmFactoryReset: Boolean,
    dismissFactoryReset: () -> Unit,
    factoryReset: () -> Unit,
    busy: Boolean
) {
    if (confirmFactoryReset) {
        AlertDialog(
            onDismissRequest = { if (!busy) dismissFactoryReset() },
            icon = {
                CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.error
                ) {
                    ActionGlyph(StudioGlyph.ShieldAlert)
                }
            },
            title = { Text(stringResource(R.string.ui_confirm_factory_reset)) },
            text = {
                Text(
                    stringResource(
                        R.string.factory_reset_explanation
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = factoryReset,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(stringResource(R.string.ui_factory_reset))
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = dismissFactoryReset) {
                    Text(stringResource(R.string.ui_cancel))
                }
            }
        )
    }
}
