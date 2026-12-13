package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.designer.CommunityExpertRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ExpertCommunityStart(
    candidate: CommunityExpertRecipe,
    allowed: Boolean,
    onCancel: () -> Unit,
    submit: suspend (CommunityExpertRecipe) -> Unit
) {
    val scope = rememberCoroutineScope()
    var busy by remember(candidate) { mutableStateOf(false) }
    var failed by remember(candidate) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            stringResource(
                if (candidate.animated) {
                    R.string.expert_community_gif_ready
                } else {
                    R.string.expert_community_png_ready
                }
            ),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            stringResource(
                if (allowed) {
                    R.string.expert_community_review_notice
                } else {
                    R.string.expert_community_sign_in_notice
                }
            ),
            style = MaterialTheme.typography.bodyMedium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = allowed && !busy,
                modifier = Modifier.testTag("community-start-expert-review"),
                onClick = {
                    if (!busy) {
                        busy = true
                        failed = false
                        scope.launch {
                            try {
                                submit(candidate)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            ) { Text(stringResource(R.string.expert_community_start_review)) }
            TextButton(enabled = !busy, onClick = onCancel) {
                Text(stringResource(R.string.ui_cancel))
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.pointify_expert_publish_error),
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
