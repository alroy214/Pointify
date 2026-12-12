package com.alroy.pointify.designer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R
import com.alroy.pointify.core.DesignerCandidateParser

internal data class DesignerPromptFieldState(
    val description: String,
    val changeDescription: (String) -> Unit,
    val enabled: Boolean,
    val tag: String
)

internal val LocalDesignerPromptField =
    staticCompositionLocalOf<(@Composable (DesignerPromptFieldState) -> Unit)?> { null }

@Composable
internal fun DesignerPromptField(
    description: String,
    changeDescription: (String) -> Unit,
    enabled: Boolean = true,
    tag: String = "designer-prompt"
) {
    val state = DesignerPromptFieldState(description, changeDescription, enabled, tag)
    val shared = LocalDesignerPromptField.current
    if (shared == null) DesignerPromptFieldBody(state) else shared(state)
}

@Composable
internal fun DesignerPromptFieldBody(state: DesignerPromptFieldState) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(
        value = state.description,
        onValueChange = { state.changeDescription(it.take(DesignerCandidateParser.MAX_PROMPT)) },
        label = { Text(stringResource(R.string.designer_prompt)) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
            focusedLabelColor = colors.onSurfaceVariant,
            unfocusedLabelColor = colors.onSurfaceVariant
        ),
        enabled = state.enabled,
        shape = RoundedCornerShape(16.dp),
        minLines = 2,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth().testTag(state.tag)
    )
}
