package com.alroy.pointify

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned

/** Bubble unhandled shortcuts after focused controls have had their chance. */
@Composable
internal fun rememberEditorKeyboard(
    active: Boolean,
    enabled: Boolean,
    undo: () -> Unit,
    redo: () -> Unit,
    save: () -> Unit
): Modifier {
    val requester = remember { FocusRequester() }
    var requestedFocus by remember(active) { mutableStateOf(false) }
    return if (active) {
        Modifier.onKeyEvent { event ->
            val isEditorShortcut =
                event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed
            if (!enabled || event.type != KeyEventType.KeyDown || !isEditorShortcut) {
                false
            } else {
                when (event.key) {
                    Key.Z -> {
                        if (event.isShiftPressed) redo() else undo()
                        true
                    }
                    Key.S -> {
                        if (event.isShiftPressed) {
                            false
                        } else {
                            save()
                            true
                        }
                    }
                    else -> false
                }
            }
        }.focusRequester(requester).focusable().onGloballyPositioned { coordinates ->
            if (!requestedFocus && coordinates.isAttached) {
                requestedFocus = requester.requestFocus()
            }
        }
    } else {
        Modifier
    }
}
