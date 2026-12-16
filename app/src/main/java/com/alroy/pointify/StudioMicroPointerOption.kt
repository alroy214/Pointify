package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.alroy.pointify.core.PointerDesign

@Composable
internal fun MicroPointerOption(design: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    val label = stringResource(R.string.micro_pointer_option)
    Panel(label) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.micro_pointer_hint), Modifier.weight(1f))
            Switch(
                checked = design.microPointer,
                onCheckedChange = { onEdit(design.copy(microPointer = it)) },
                modifier = Modifier.testTag("micro-pointer-option").semantics {
                    contentDescription = label
                }
            )
        }
    }
}
