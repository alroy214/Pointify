package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ReportTarget(val designId: String, val authorId: String? = null)

data class HiddenCommunityCreator(val id: String, val displayName: String?)

data class CommunityModerationUi(
    val busy: Boolean = false,
    val creator: CreatorProfile? = null,
    val ignored: Boolean = false,
    val canIgnore: Boolean = false,
    val report: ReportTarget? = null,
    val failure: CommunityFailure? = null,
    val reportSent: Boolean = false,
    val reportReceipt: ReportReceipt? = null,
    val creations: List<GalleryDesign> = emptyList(),
    val canLoadCreations: Boolean = false,
    val loadingCreations: Boolean = false,
    val creationsFailed: Boolean = false,
    val hiddenCreators: List<HiddenCommunityCreator>? = null,
    val selectedCreationId: String? = null,
    val creationSocial: DesignSocialState? = null,
    val creationActionFailed: Boolean = false,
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
    private var creationsJob: Job? = null
    private var creationsCursor: CatalogCursor? = null
    private var creationsSession = 0L
    private var creationSocialJob: Job? = null
    private var creationSocialRevision = 0L
    private var closed = false
    private val reportAttempts = mutableMapOf<String, ReportAttempt>()
    private var receiptTarget: ReportTarget? = null

    private data class ReportAttempt(
        val reason: ReportReason,
        val receipt: ReportReceipt,
        val action: ReportAction
    )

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
        val design = selected() ?: return
        if (closed || design.creatorId != id || design.expertMime != null ||
            gallery.state.value.collection != CatalogCollection.DESIGNS) return
        action {
            val profile = requireNotNull(social.loadCreator(id))
            require(profile.id == id && validCreatorProfile(profile))
            val ignored = catalog.loadIgnoredCreators()
            if (!closed && selected()?.creatorId == id) {
                clearCreations()
                mutable.value = CommunityModerationUi(
                    creator = profile, ignored = id in ignored, canIgnore = id != viewerId,
                )
                loadCreations()
            }
        }
    }

    fun loadCreations() {
        val old = mutable.value
        val author = old.creator?.id ?: return
        if (closed || selected()?.creatorId != author || old.loadingCreations ||
            (old.creations.isNotEmpty() && creationsCursor == null)) return
        val request = creationsSession
        val cursor = creationsCursor
        mutable.value = old.copy(loadingCreations = true, creationsFailed = false)
        creationsJob = viewModelScope.launch {
            try {
                val page = catalog.loadPage(CatalogQuery(creatorId = author), cursor)
                require(page.designs.all { it.creatorId == author && it.expertMime == null })
                if (creationsCurrent(author, request)) {
                    creationsCursor = page.next
                    val now = mutable.value
                    mutable.value = now.copy(creations = mergeCatalog(now.creations, page.designs),
                        canLoadCreations = page.next != null, loadingCreations = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (creationsCurrent(author, request)) mutable.value = mutable.value.copy(
                    loadingCreations = false, creationsFailed = true,
                )
            }
        }
    }

    private fun creationsCurrent(author: String, request: Long) =
        !closed && request == creationsSession && selected()?.creatorId == author &&
            mutable.value.creator?.id == author

    private fun clearCreations() {
        cancelCreationSocial()
        creationsSession++
        creationsJob?.cancel()
        creationsJob = null
        creationsCursor = null
    }

    private fun currentCreation(): GalleryDesign? {
        val current = mutable.value
        val author = current.creator?.id ?: return null
        if (!creationsCurrent(author, creationsSession) || current.ignored) return null
        return current.creations.singleOrNull {
            it.id == current.selectedCreationId && it.creatorId == author && it.expertMime == null
        }
    }

    fun selectCreation(id: String) {
        val current = mutable.value
        val author = current.creator?.id ?: return
        if (closed || !gallery.canInteract || current.ignored ||
            !creationsCurrent(author, creationsSession) || current.busy ||
            current.creations.count { it.id == id && it.creatorId == author && it.expertMime == null } != 1) return
        cancelCreationSocial()
        mutable.value = current.copy(selectedCreationId = id, creationSocial = null, creationActionFailed = false)
        retryCreationSocial()
    }

    fun closeCreation() {
        if (closed) return
        cancelCreationSocial()
        mutable.value = mutable.value.copy(selectedCreationId = null, creationSocial = null, creationActionFailed = false)
    }

    private fun cancelCreationSocial() {
        creationSocialRevision++
        creationSocialJob?.cancel()
        creationSocialJob = null
    }

    fun retryCreationSocial() = creationSocialAction { social.loadSocial(it) }

    fun starCreation(value: Boolean) {
        if (mutable.value.creationSocial?.canStar == true) creationSocialAction { social.setStar(it, value) }
    }

    fun reactCreation(emoji: String?) {
        if (mutable.value.creationSocial?.canReact == true && (emoji == null || validCommunityReaction(emoji))) {
            creationSocialAction { social.setReaction(it, emoji) }
        }
    }

    private fun creationSocialAction(operation: suspend (String) -> DesignSocialState) {
        val design = currentCreation() ?: return
        if (closed || !gallery.canInteract || creationSocialJob?.isActive == true) return
        val generation = ++creationSocialRevision
        val now = mutable.value
        mutable.value = now.copy(creationSocial = now.creationSocial?.copy(submitting = true), creationActionFailed = false)
        creationSocialJob = viewModelScope.launch {
            try {
                val result = operation(design.id)
                require(result.designId == design.id && result.creatorId == design.creatorId && result.viewerId == viewerId)
                if (generation == creationSocialRevision && currentCreation() == design) {
                    val updated = mutable.value
                    mutable.value = updated.copy(creationSocial = result.copy(submitting = false),
                        creations = updated.creations.map { if (it.id == design.id) it.copy(rating = result.rating) else it })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == creationSocialRevision && currentCreation() == design) {
                    val updated = mutable.value
                    mutable.value = updated.copy(creationSocial = updated.creationSocial?.copy(submitting = false),
                        creationActionFailed = true)
                }
            }
        }
    }

    fun setIgnored(value: Boolean) {
        val profile = mutable.value.creator ?: return
        if (closed || profile.id == viewerId || selected()?.creatorId != profile.id) return
        action {
            social.setCreatorIgnored(profile.id, value)
            if (!closed) {
                clearCreations()
                mutable.value = mutable.value.copy(creator = null)
                gallery.refresh()
            }
        }
    }

    fun openHiddenCreators() {
        if (closed || !gallery.canInteract || mutable.value.busy) return
        clearCreations()
        mutable.value = CommunityModerationUi()
        action {
            val ids = catalog.loadIgnoredCreators().filter { it != viewerId }
            val creators = ids.map { id ->
                val profile = try {
                    social.loadCreator(id)?.takeIf { it.id == id && validCreatorProfile(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                HiddenCommunityCreator(id, profile?.displayName)
            }
            if (!closed) mutable.value = mutable.value.copy(hiddenCreators = creators)
        }
    }

    fun restoreHiddenCreator(id: String) {
        if (closed || !gallery.canInteract || id == viewerId ||
            mutable.value.hiddenCreators?.none { it.id == id } != false) return
        action {
            if (id in catalog.loadIgnoredCreators()) social.setCreatorIgnored(id, false)
            if (!closed) {
                val now = mutable.value
                mutable.value = now.copy(hiddenCreators = now.hiddenCreators?.filterNot { it.id == id })
                gallery.refresh()
            }
        }
    }

    private fun validTarget(target: ReportTarget): Boolean {
        val design = currentCreation() ?: selected() ?: return false
        if (design.id != target.designId) return false
        val author = target.authorId ?: return design.creatorId != viewerId
        val state = gallery.state.value
        return author != viewerId && state.social?.takeIf { it.designId == design.id }?.let {
            visibleComments(it, state.gallery.filter.ignoredCreators).any { comment -> comment.authorId == author }
        } == true
    }

    fun chooseReport(target: ReportTarget) {
        if (closed || mutable.value.busy || !validTarget(target)) return
        val prior = reportAttempts[target.designId]?.takeIf { target.authorId == null }
        receiptTarget = target.takeIf { prior != null }
        val next = if (currentCreation() != null) mutable.value else CommunityModerationUi()
        mutable.value = next.copy(
            report = target.takeIf { prior == null },
            reportReceipt = prior?.receipt
        )
    }

    fun submitReport(reason: ReportReason, details: String) {
        val target = mutable.value.report ?: return
        if (closed || !validTarget(target) || details.isNotEmpty() ||
            (target.authorId != null && reason == ReportReason.UNSAFE_DESIGN)) return
        if (target.authorId == null && reports.usesReportReceipt) {
            if (reportAttempts[target.designId] != null) return
            submitReportReceipt(target, reason, ReportAction.SUBMIT)
            return
        }
        action {
            // Clear the draft before submission. Unknown results are never automatically retried.
            mutable.value = mutable.value.copy(report = null)
            if (target.authorId == null) reports.reportDesign(target.designId, reason, details)
            else reports.reportComment(target.designId, target.authorId, reason, details)
            if (!closed) mutable.value = mutable.value.copy(reportSent = true)
        }
    }

    fun recoverReportReceipt() {
        val target = receiptTarget ?: return
        val prior = reportAttempts[target.designId] ?: return
        if (closed || !validTarget(target) || mutable.value.busy) return
        val action = when (prior.receipt) {
            ReportReceipt.UNKNOWN, ReportReceipt.SAVED_PENDING, ReportReceipt.WAITING ->
                ReportAction.RECOVER
            ReportReceipt.RETRY -> prior.action
            else -> return
        }
        submitReportReceipt(target, prior.reason, action)
    }

    private fun submitReportReceipt(
        target: ReportTarget,
        reason: ReportReason,
        reportAction: ReportAction
    ) {
        action {
            // Retain exact reason before attempting transport, even for an unknown receipt.
            receiptTarget = target
            reportAttempts[target.designId] =
                ReportAttempt(reason, ReportReceipt.UNKNOWN, reportAction)
            mutable.value = mutable.value.copy(report = null, reportReceipt = ReportReceipt.UNKNOWN)
            val result = try {
                reports.submitDesignReport(target.designId, reason, reportAction)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ReportReceipt.UNKNOWN
            }
            if (!closed) {
                reportAttempts[target.designId] = ReportAttempt(reason, result, reportAction)
                mutable.value = mutable.value.copy(reportReceipt = result)
            }
        }
    }

    fun dismiss() {
        if (!closed && !mutable.value.busy) {
            val current = mutable.value
            val reportDialog = current.report != null ||
                current.reportSent || current.reportReceipt != null
            receiptTarget = null
            if (current.creator != null && (reportDialog || current.failure != null)) {
                mutable.value = current.copy(
                    report = null,
                    reportSent = false,
                    reportReceipt = null,
                    failure = null
                )
                return
            }
            clearCreations()
            mutable.value = CommunityModerationUi()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        reportAttempts.clear()
        receiptTarget = null
        clearCreations()
        job?.cancel()
        mutable.value = CommunityModerationUi()
    }
}
