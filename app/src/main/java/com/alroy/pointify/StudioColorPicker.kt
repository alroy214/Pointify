package com.alroy.pointify

import androidx.compose.runtime.Composable
import com.alroy.foundation.appearance.SharedColorDialog

internal typealias ColorEditorState = com.alroy.foundation.appearance.ColorEditorState

@Composable
internal fun ColorDialog(
    label: String,
    value: Int,
    dismiss: () -> Unit,
    choose: (Int) -> Unit,
    reset: (() -> Unit)? = null
) {
    SharedColorDialog(
        strings = pointifyAppearanceStrings(),
        palette = pointifyPersonalPalette(),
        label = label,
        value = value,
        dismiss = dismiss,
        choose = choose,
        reset = reset
    )
}
