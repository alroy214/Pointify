package com.alroy.pointify

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertImageStarState
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ExpertImageStarButton(item: ExpertGuestRecipe, stars: FirebaseExpertImageStars?) {
    val scope = rememberCoroutineScope()
    var status by remember(item, stars) { mutableStateOf<ExpertImageStarState?>(null) }
    var busy by remember(item, stars) { mutableStateOf(true) }
    LaunchedEffect(item, stars) {
        status = try {
            stars?.read(item)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            busy = false
        }
    }
    val shown = status
    val label = when {
        busy -> stringResource(R.string.expert_image_star_checking)
        shown == null -> stringResource(R.string.expert_image_star_unavailable)
        shown.starred -> stringResource(R.string.expert_image_star_selected, shown.count)
        else -> stringResource(R.string.expert_image_star_count, shown.count)
    }
    TextButton(
        enabled = shown != null && stars != null && !busy,
        modifier = Modifier.semantics { selected = shown?.starred == true },
        onClick = {
            if (shown != null && stars != null && !busy) {
                busy = true
                scope.launch {
                    try {
                        status = stars.set(item, !shown.starred)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        status = null
                    } finally {
                        busy = false
                    }
                }
            }
        }
    ) {
        Text(label)
    }
}
