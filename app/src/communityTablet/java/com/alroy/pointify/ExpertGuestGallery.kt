package com.alroy.pointify

import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException

/** A Preview-only read path, independent of curated presets and account/social actions. */
@Composable
internal fun ExpertGuestGallery(origin: String, revision: Int) {
    val client = remember(origin) { runCatching { publicRecipeClient(URI(origin)) }.getOrNull() }
        ?: return
    var retry by remember(client) { mutableIntStateOf(0) }
    var selected by remember(client) { mutableStateOf<ExpertGuestRecipe?>(null) }
    val catalog by produceState<Result<List<ExpertGuestRecipe>>?>(null, client, revision, retry) {
        value = null
        value = galleryResult { client.recent() }
    }
    val list = catalog
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("community-expert-v2-gallery"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            stringResource(R.string.expert_v2_recent),
            style = MaterialTheme.typography.titleMedium
        )
        when {
            list == null -> CircularProgressIndicator()
            list.isFailure -> {
                Text(stringResource(R.string.expert_v2_unavailable))
                TextButton(onClick = {
                    retry += 1
                }) { Text(stringResource(R.string.expert_v2_retry)) }
            }
            else -> GuestRecipeCards(list.getOrThrow()) { selected = it }
        }
    }
    selected?.let { current -> GuestRecipeDialog(client, current) { selected = null } }
}

@Composable
private fun GuestRecipeCards(
    records: List<ExpertGuestRecipe>,
    onSelect: (ExpertGuestRecipe) -> Unit
) {
    if (records.isEmpty()) {
        Text(stringResource(R.string.expert_v2_empty))
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(records, key = { _, item -> item.id }) { index, item ->
            OutlinedButton(
                onClick = { onSelect(item) },
                modifier = Modifier.testTag("community-expert-v2-entry")
            ) {
                Text(stringResource(guestLabel(item), index + 1))
            }
        }
    }
}

@Composable
private fun GuestRecipeDialog(
    client: ExpertRecipePublicationClient,
    record: ExpertGuestRecipe,
    close: () -> Unit
) {
    val preview by produceState<Result<Drawable>?>(null, client, record) {
        value = galleryResult {
            val bytes = client.guest(record)
            withContext(Dispatchers.Default) {
                requireNotNull(decodeExpertCommunityMedia(bytes, record.mime))
            }
        }
    }
    val result = preview
    val label = stringResource(
        if (record.mime ==
            "image/gif"
        ) {
            R.string.expert_v2_preview_gif
        } else {
            R.string.expert_v2_preview_png
        }
    )
    AlertDialog(
        onDismissRequest = close,
        title = { Text(label) },
        text = {
            when {
                result == null -> CircularProgressIndicator()
                result.isFailure -> Text(stringResource(R.string.expert_v2_unavailable))
                else -> RecipeDrawable(
                    result.getOrThrow(),
                    label,
                    Modifier.testTag("community-expert-v2-media")
                )
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.ui_done)) }
        }
    )
}

private fun guestLabel(record: ExpertGuestRecipe): Int =
    if (record.mime == "image/gif") R.string.expert_v2_card_gif else R.string.expert_v2_card_png

private fun publicRecipeClient(origin: URI): ExpertRecipePublicationClient =
    ExpertRecipePublicationClient(origin) { error("Guest catalog has no authentication.") }

private suspend fun <T> galleryResult(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (error: CancellationException) {
    throw error
} catch (error: IOException) {
    Result.failure(error)
} catch (error: JSONException) {
    Result.failure(error)
} catch (error: IllegalArgumentException) {
    Result.failure(error)
}
