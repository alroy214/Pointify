package com.alroy.pointify

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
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
    val fill = temporaryHeartFill(favorite, pending, interaction)
}
