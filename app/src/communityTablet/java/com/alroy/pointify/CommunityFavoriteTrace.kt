package com.alroy.pointify

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.collect

internal val LocalFavoriteTrace = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun ObserveFavoritePressTrace(
    interaction: MutableInteractionSource,
    trace: ((String) -> Unit)?
) {
    if (trace != null) {
        LaunchedEffect(interaction, trace) {
            interaction.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> trace("recognized press")
                    is PressInteraction.Release -> trace("recognized release")
                    is PressInteraction.Cancel -> trace("recognized cancel")
                    else -> Unit
                }
            }
        }
    }
}

/** Observe synthetic touch delivery before the existing click recognizer, without consuming it. */
internal fun Modifier.traceFavoritePointer(trace: ((String) -> Unit)?): Modifier =
    if (trace == null) {
        this
    } else {
        pointerInput(trace) {
            awaitPointerEventScope {
                while (true) {
                    when (awaitPointerEvent(PointerEventPass.Initial).type) {
                        PointerEventType.Press -> trace("heart received down")
                        PointerEventType.Release -> trace("heart received up")
                        else -> Unit
                    }
                }
            }
        }
    }
