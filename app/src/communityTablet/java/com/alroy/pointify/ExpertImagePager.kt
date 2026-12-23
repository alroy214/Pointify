package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class ExpertImagePage(val records: List<ExpertGuestRecipe>, val next: String?)

internal class ExpertImagePager(private val scope: CoroutineScope) {
    val source = FirestoreExpertGuestSource()
    var recent by mutableStateOf<Result<List<ExpertGuestRecipe>>?>(null)
        private set
    var olderLoading by mutableStateOf(false)
        private set
    var olderFailed by mutableStateOf(false)
        private set
    private var next by mutableStateOf<String?>(null)
    val hasOlder: Boolean get() = next != null
    var revision by mutableStateOf(0)
        private set
    private var loadedRevision: Int? = null
    private var request: Job? = null
    private val used = mutableSetOf<String>()

    fun refresh(wantedRevision: Int, force: Boolean = false) {
        if (loadedRevision == wantedRevision && !force) return
        request?.cancel()
        loadedRevision = wantedRevision
        revision++
        recent = null
        next = null
        used.clear()
        olderLoading = false
        olderFailed = false
        request = scope.launch {
            recent = guestRead { source.page(null) }.map { page ->
                next = page.next
                page.records
            }
        }
    }

    fun loadOlder() {
        val cursor = next ?: return
        val current = recent?.getOrNull()?.takeUnless { olderLoading } ?: return
        olderLoading = true
        olderFailed = false
        request = scope.launch {
            guestRead { source.page(cursor) { it !in used } }.fold(
                onSuccess = { page ->
                    used += cursor
                    next = page.next
                    recent = Result.success(current + page.records)
                },
                onFailure = { olderFailed = true }
            )
            olderLoading = false
        }
    }
}

@Composable
internal fun ExpertGuestRetry(feed: ExpertGuestFeed, images: ExpertImagePager?, revision: Int) {
    val retry = {
        if (images != null) {
            images.refresh(revision, force = true)
        } else {
            feed.load(revision, force = true)
        }
    }
    TextButton(onClick = retry) {
        Text(stringResource(R.string.expert_v2_retry))
    }
}

@Composable
internal fun ExpertOlderImages(pager: ExpertImagePager) {
    when {
        pager.olderLoading -> CircularProgressIndicator()
        pager.hasOlder -> {
            if (pager.olderFailed) Text(stringResource(R.string.expert_v2_older_unavailable))
            TextButton(
                onClick = pager::loadOlder,
                modifier = Modifier.testTag("community-expert-older-images")
            ) {
                Text(stringResource(R.string.expert_v2_older_images))
            }
        }
        else -> Unit
    }
}

@Composable
internal fun ExpertGalleryHeader(showBadge: Boolean, paged: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            stringResource(R.string.expert_v2_recent),
            style = MaterialTheme.typography.titleMedium
        )
        if (showBadge) ExpertTrustedAiBadge()
    }
    if (!paged) {
        Text(
            stringResource(R.string.expert_v2_recent_only),
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/** Display only for an already verified native Expert record. */
@Composable
internal fun ExpertTrustedAiBadge() {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            stringResource(R.string.expert_v2_ai_badge),
            Modifier.testTag("community-trusted-ai").padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
