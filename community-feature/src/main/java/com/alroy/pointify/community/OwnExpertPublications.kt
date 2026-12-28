package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** This existing owner-bound service provides published Expert records only. */
data class OwnExpertCatalogState(
    val items: List<GalleryDesign> = emptyList(),
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val canLoadMore: Boolean = false,
    val failure: CommunityFailure? = null,
)

class OwnExpertCatalogController(
    private val repository: CommunityCatalogRepository,
    private val owner: String,
) : ViewModel() {
    private val mutable = MutableStateFlow(OwnExpertCatalogState())
    val state = mutable.asStateFlow()
    private var cursor: CatalogCursor? = null
    private var pending: Job? = null
    private var closed = false
    private var loadedPages = 0
    private var refreshPending = false
    private var generation = 0L

    suspend fun reconcileVisible(visible: () -> Boolean = { true }) {
        val before = mutable.value
        if (closed || !visible() || before.busy || !before.loaded || before.failure != null) return
        val expected = generation
        val count = loadedPages.coerceAtLeast(1)
        try {
            val result = readWindow(null, count)
            if (closed || !visible() || expected != generation) return
            cursor = result.next
            loadedPages = result.pages
            mutable.value = before.copy(items = result.items, canLoadMore = cursor != null)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!closed && visible() && expected == generation) {
                recordFailure(before, e)
            }
        }
    }

    private data class Window(val items: List<GalleryDesign>, val next: CatalogCursor?, val pages: Int)

    private suspend fun readWindow(start: CatalogCursor?, count: Int): Window {
        var nextPage = start
        var pages = 0
        var received = emptyList<GalleryDesign>()
        val cursors = mutableSetOf<CatalogCursor>()
        do {
            nextPage?.let { require(cursors.add(it)) }
            val page = repository.loadOwnerExpertPage(owner, nextPage)
            require(page.designs.all { it.creatorId == owner && !it.hasImage && it.expertMime != null })
            received = mergeCatalog(received, page.designs)
            pages++
            nextPage = page.next
        } while (pages < count && nextPage != null)
        return Window(received, nextPage, pages)
    }

    fun refresh() = loadPage(reset = true)

    fun publicationsChanged() {
        if (closed) return
        if (mutable.value.busy) refreshPending = true else refresh()
    }

    fun loadMore() {
        if (cursor != null) loadPage(reset = false)
    }

    private fun loadPage(reset: Boolean) {
        if (closed || mutable.value.busy) return
        val old = mutable.value
        generation++
        val next = if (reset) null else cursor ?: return
        mutable.value = old.copy(busy = true)
        pending = viewModelScope.launch {
            try {
                val count = if (reset) loadedPages.coerceAtLeast(1) else 1
                val loaded = readWindow(next, count)
                if (!closed) {
                    cursor = loaded.next
                    loadedPages = if (reset) loaded.pages else loadedPages + loaded.pages
                    val items = mergeCatalog(if (reset) emptyList() else old.items, loaded.items)
                    mutable.value = OwnExpertCatalogState(
                        items, loaded = true, canLoadMore = cursor != null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) {
                    recordFailure(old, e)
                }
            } finally {
                if (!closed && refreshPending) {
                    refreshPending = false
                    refresh()
                }
            }
        }
    }

    private fun recordFailure(previous: OwnExpertCatalogState, error: Exception) {
        val failure = communityFailure(error)
        val keepVerified = previous.loaded && previous.items.isNotEmpty() && failure == CommunityFailure.CONNECTION
        cursor = null
        if (!keepVerified) loadedPages = 0
        mutable.value = if (keepVerified) {
            previous.copy(busy = false, canLoadMore = false, failure = failure)
        } else {
            OwnExpertCatalogState(failure = failure)
        }
    }

    fun close() {
        closed = true
        generation++
        refreshPending = false
        loadedPages = 0
        pending?.cancel()
        cursor = null
        mutable.value = OwnExpertCatalogState()
    }
}

@Composable
internal fun OwnExpertPublicationsSection(
    controller: OwnExpertCatalogController?,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    expected: Boolean = true,
) {
    if (!expected) return
    if (controller == null) {
        Text(
            stringResource(R.string.community_own_expert_unavailable),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val state by controller.state.collectAsStateWithLifecycle()
    var selected by remember(controller) { mutableStateOf<String?>(null) }
    if (state.failure != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.community_own_expert_load_failed), Modifier.weight(1f))
            TextButton(onClick = controller::refresh, enabled = !state.busy) {
                Text(stringResource(R.string.community_retry))
            }
        }
        if (state.items.isNotEmpty()) {
            Text(stringResource(R.string.community_own_expert_stale), style = MaterialTheme.typography.bodySmall)
            OwnExpertGrid(state.items, preview, false, stale = true) {}
        }
        return
    }
    if (!state.loaded) {
        CircularProgressIndicator()
        return
    }
    if (state.items.isEmpty() && !state.canLoadMore && !state.busy) {
        Text(stringResource(R.string.community_own_expert_empty))
    }
    if (state.items.isNotEmpty()) {
        Text(
            stringResource(R.string.community_own_expert_published),
            style = MaterialTheme.typography.titleMedium,
        )
        OwnExpertGrid(state.items, preview, !state.busy) { selected = it }
    }
    if (state.canLoadMore) {
        TextButton(onClick = controller::loadMore, enabled = !state.busy) {
            Text(stringResource(R.string.community_load_more))
        }
    }
    state.items.singleOrNull { it.id == selected }?.let { item ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(communityDesignTitle(item)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    preview?.invoke(item, Modifier.size(200.dp))
                    Text(stringResource(R.string.community_status_published))
                }
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) {
                    Text(stringResource(R.string.community_close))
                }
            },
        )
    }
}

@Composable
private fun OwnExpertGrid(
    items: List<GalleryDesign>,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    enabled: Boolean,
    stale: Boolean = false,
    open: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 460.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { item ->
                        key(item.id) {
                            Card(
                                onClick = { open(item.id) },
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.large,
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ),
                            ) {
                                OwnExpertTile(item, preview, stale)
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun OwnExpertTile(
    item: GalleryDesign,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    stale: Boolean,
) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.size(64.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) { preview?.invoke(item, Modifier.size(64.dp)) }
        Column(
            Modifier.weight(1f).padding(start = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(communityDesignTitle(item), style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!stale) Text(
                stringResource(R.string.community_status_published),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
