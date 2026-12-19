package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

internal data class ExpertImageFavoriteAction(
    val label: Int,
    private val busy: Boolean,
    private val needsRemote: Boolean,
    val run: () -> Unit
) {
    fun canRun(remoteReady: Boolean): Boolean = !busy && (!needsRemote || remoteReady)
}

internal class ExpertImageFavoritesUi(
    val store: ExpertImageFavorites,
    private val scope: CoroutineScope
) {
    var keys by mutableStateOf<List<ExpertImageFavoriteKey>>(emptyList())
        private set
    var failure by mutableStateOf(false)
        private set
    private var pending by mutableStateOf<ExpertImageFavoriteKey?>(null)

    suspend fun refresh() {
        keys = store.list()
    }

    fun action(item: ExpertGuestRecipe, source: ExpertGuestThumbnails): ExpertImageFavoriteAction {
        val key = ExpertImageFavoriteKey(item.id, item.digest)
        if (key in keys) return removeAction(key)
        return ExpertImageFavoriteAction(
            R.string.expert_image_favorite_add,
            busy = pending != null,
            needsRemote = true
        ) {
            update(key) {
                val png = source.verifiedPng(item)
                store.add(key, png)
            }
        }
    }

    fun removeAction(key: ExpertImageFavoriteKey): ExpertImageFavoriteAction =
        ExpertImageFavoriteAction(
            R.string.expert_image_favorite_remove,
            busy = pending != null,
            needsRemote = false
        ) { update(key) { store.remove(key) } }

    private fun update(key: ExpertImageFavoriteKey, block: suspend () -> Unit) {
        if (pending != null) return
        pending = key
        failure = false
        scope.launch {
            try {
                block()
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                failure = true
            } catch (_: JSONException) {
                failure = true
            } catch (_: IllegalArgumentException) {
                failure = true
            } catch (_: IllegalStateException) {
                failure = true
            } catch (_: SecurityException) {
                failure = true
            } finally {
                pending = null
            }
        }
    }
}

@Composable
internal fun rememberExpertImageFavorites(): ExpertImageFavoritesUi {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(context, scope) {
        ExpertImageFavoritesUi(
            ExpertImageFavorites(File(context.noBackupFilesDir, "community-image-favorites")),
            scope
        )
    }
    val revision by state.store.changes.collectAsState()
    androidx.compose.runtime.LaunchedEffect(state, revision) { state.refresh() }
    return state
}

@Composable
internal fun ExpertImageFavoritesShelf(state: ExpertImageFavoritesUi) {
    var selected by remember(state) { mutableStateOf<Bitmap?>(null) }
    if (state.failure) Text(stringResource(R.string.expert_image_favorite_failed))
    if (state.keys.isEmpty()) return
    Text(
        stringResource(R.string.expert_image_favorite_section),
        style = MaterialTheme.typography.titleSmall
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(state.keys, key = { _, item -> item.filename }) { index, key ->
            SavedExpertImageTile(state, index, key) { selected = it }
        }
    }
    selected?.let { bitmap ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(stringResource(R.string.expert_image_favorite_section)) },
            text = {
                Image(
                    bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.expert_image_favorite_section),
                    modifier = Modifier.size(160.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text(stringResource(R.string.ui_done)) }
            }
        )
    }
}

@Composable
private fun SavedExpertImageTile(
    state: ExpertImageFavoritesUi,
    index: Int,
    key: ExpertImageFavoriteKey,
    open: (Bitmap) -> Unit
) {
    val image by produceState<Result<Bitmap>?>(null, state, key) {
        value = try {
            val bytes = state.store.read(key)
            Result.success(withContext(Dispatchers.Default) { decodeGuestThumbnail(bytes) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(e)
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        } catch (e: SecurityException) {
            Result.failure(e)
        }
    }
    ExpertGuestImageTile(
        label = stringResource(R.string.expert_v2_card_png, index + 1),
        thumbnail = image,
        open = { image?.getOrNull()?.let(open) },
        share = null,
        favorite = state.removeAction(key)
    )
}
