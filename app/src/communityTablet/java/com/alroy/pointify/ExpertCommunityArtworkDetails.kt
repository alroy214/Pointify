package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.firebase.ExpertGuestCredit

/** Public Community detail only; never changes the saved design name. */
@Composable
internal fun ExpertCommunityArtworkDetails(
    credit: ExpertGuestCredit?,
    typeLabel: String,
    artwork: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        artwork()
        credit?.let {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.testTag("community-expert-type")
            ) {
                Text(
                    typeLabel,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Text(it.creator, style = MaterialTheme.typography.labelLarge)
            it.description?.let { description ->
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
