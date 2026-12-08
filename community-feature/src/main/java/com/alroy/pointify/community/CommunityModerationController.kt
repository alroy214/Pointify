package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ReportTarget(val designId: String, val authorId: String? = null)

data class CommunityModerationUi(
    val busy: Boolean = false,
    val creator: CreatorProfile? = null,
    val ignored: Boolean = false,
    val canIgnore: Boolean = false,
    val report: ReportTarget? = null,
    val failure: CommunityFailure? = null,
    val reportSent: Boolean = false,
)

/** UI-level checks only; the authenticated repository and server rules remain authoritative. */
class CommunityModerationController(
    private val gallery: CommunityViewModel,
    private val social: CommunitySocialRepository,
    private val catalog: CommunityCatalogRepository,
    private val reports: CommunityReportsRepository,
    private val viewerId: String,
) : ViewModel() {
    private val mutable = MutableStateFlow(CommunityModerationUi())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var closed = false

    private fun selected(): GalleryDesign? =
        gallery.state.value.takeIf { it.screen == CommunityScreen.DETAILS }
            ?.let { selectedDesign(it.gallery) }

    private fun action(operation: suspend () -> Unit) {
        if (closed || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, failure = null)
        job = viewModelScope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) mutable.value = mutable.value.copy(failure = communityFailure(e))
            } finally {
                if (!closed) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun openCreator(id: String) {
        if (closed || selected()?.creatorId != id) return
        action {
            val profile = requireNotNull(social.loadCreator(id))
            require(profile.id == id && validCreatorProfile(profile))
            val ignored = catalog.loadIgnoredCreators()
            if (!closed && selected()?.creatorId == id) {
                mutable.value = mutable.value.copy(creator = profile, ignored = id in ignored, canIgnore = id != viewerId)
            }
        }
    }

    fun setIgnored(value: Boolean) {
        val profile = mutable.value.creator ?: return
        if (closed || profile.id == viewerId || selected()?.creatorId != profile.id) return
        action {
            social.setCreatorIgnored(profile.id, value)
            if (!closed) {
                mutable.value = mutable.value.copy(creator = null)
                gallery.refresh()
            }
        }
    }

    private fun validTarget(target: ReportTarget): Boolean {
        val design = selected() ?: return false
        if (design.id != target.designId) return false
        val author = target.authorId ?: return design.creatorId != viewerId
        val state = gallery.state.value
        return author != viewerId && state.social?.takeIf { it.designId == design.id }?.let {
            visibleComments(it, state.gallery.filter.ignoredCreators).any { comment -> comment.authorId == author }
        } == true
    }

    fun chooseReport(target: ReportTarget) {
        if (closed || mutable.value.busy || !validTarget(target)) return
        mutable.value = CommunityModerationUi(report = target)
    }

    fun submitReport(reason: ReportReason, details: String) {
        val target = mutable.value.report ?: return
        if (closed || !validTarget(target) || details.length > 280 ||
            (target.authorId != null && reason == ReportReason.UNSAFE_DESIGN)) return
        action {
            // Clear the draft before submission. Unknown results are never automatically retried.
            mutable.value = mutable.value.copy(report = null)
            if (target.authorId == null) reports.reportDesign(target.designId, reason, details)
            else reports.reportComment(target.designId, target.authorId, reason, details)
            if (!closed) mutable.value = mutable.value.copy(reportSent = true)
        }
    }

    fun dismiss() {
        if (!closed && !mutable.value.busy) mutable.value = CommunityModerationUi()
    }

    fun close() {
        if (closed) return
        closed = true
        job?.cancel()
        mutable.value = CommunityModerationUi()
    }
}
