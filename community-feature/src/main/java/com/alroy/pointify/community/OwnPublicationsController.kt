package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OwnPublicationsState(
    val items: List<OwnPublication> = emptyList(),
    val busy: Boolean = false,
    val failure: CommunityFailure? = null,
    val loaded: Boolean = false,
)

class OwnPublicationsController(private val repository: OwnPublicationsRepository) : ViewModel() {
    private val mutable = MutableStateFlow(OwnPublicationsState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var revision = 0L
    private var closed = false
    private var refreshPending = false

    fun ensureLoaded() {
        if (!mutable.value.loaded) refresh()
    }
    fun refresh() = launchAction { repository.loadOwnPublications() }

    /** Do not lose a confirmed publication update while another own-list operation is running. */
    fun publicationsChanged() {
        if (closed) return
        if (mutable.value.busy) refreshPending = true else refresh()
    }
    fun hide(id: String) {
        if (mutable.value.items.none { it.id == id && it.status != PublicationStatus.HIDDEN }) return
        launchAction {
            repository.hideOwnDesign(id)
            repository.loadOwnPublications()
        }
    }
    fun restore(id: String) {
        if (mutable.value.items.none { it.id == id && it.status == PublicationStatus.HIDDEN && it.canRestore }) return
        launchAction {
            repository.restoreOwnDesign(id)
            repository.loadOwnPublications()
        }
    }

    private fun launchAction(action: suspend () -> List<OwnPublication>) {
        if (closed || mutable.value.busy) return
        val generation = ++revision
        mutable.value = mutable.value.copy(busy = true, failure = null)
        job = viewModelScope.launch {
            try {
                val items = action()
                require(items.size <= 10 && items.map { it.slot }.distinct().size == items.size)
                if (generation == revision) mutable.value = OwnPublicationsState(items.sortedBy { it.slot }, loaded = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == revision) mutable.value = OwnPublicationsState(failure = communityFailure(e))
            } finally {
                if (!closed && generation == revision && refreshPending) {
                    refreshPending = false
                    refresh()
                }
            }
        }
    }
    fun close() {
        closed = true
        revision++
        refreshPending = false
        job?.cancel()
        mutable.value = OwnPublicationsState()
    }
}
