package com.alroy.pointify.designer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.PointerPreview
import com.alroy.pointify.R
import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign

@Composable
internal fun DesignerPrompt(
    candidate: PointerDesign?,
    images: LocalImages,
    use: (PointerDesign) -> Unit,
    generate: (String) -> Unit
) {
    var description by remember { mutableStateOf("") }
    OutlinedTextField(
        value = description,
        onValueChange = { description = it.take(DesignerCandidateParser.MAX_PROMPT) },
        label = { Text(stringResource(R.string.designer_prompt)) },
        modifier = Modifier.fillMaxWidth()
    )
    if (candidate != null) {
        PointerPreview(candidate, images, Modifier.size(112.dp))
        Button(onClick = { use(candidate) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.designer_use))
        }
    }
    TextButton(
        onClick = { generate(description) },
        enabled = description.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.designer_generate))
    }
}

@Composable
internal fun DesignerProgress(state: DesignerState, check: () -> Unit) {
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(
        stringResource(
            if (state.phase == DesignerPhase.GENERATING) {
                R.string.designer_generating
            } else {
                R.string.designer_preparing
            }
        )
    )
    if (state.phase == DesignerPhase.DOWNLOADING && state.downloadedBytes == null) {
        TextButton(onClick = check) { Text(stringResource(R.string.designer_retry)) }
    }
}
