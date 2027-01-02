package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.firebase.ExpertRecipeJob
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ExpertShareStatus { Stopped, Publishing, Published, Failed }

@Composable
internal fun ExplicitDesignShareDialog(
    request: Any,
    allowed: Boolean,
    startPending: Boolean,
    retryAllowed: Boolean = true,
    onStarted: () -> Unit,
    onClose: () -> Unit,
    publish: suspend () -> Unit
) {
    var status by remember(request) { mutableStateOf(ExpertShareStatus.Stopped) }
    val scope = rememberCoroutineScope()
    fun start() {
        if (!allowed || !status.canStart()) return
        onStarted()
        status = ExpertShareStatus.Publishing
        scope.launch {
            try {
                publish()
                status = ExpertShareStatus.Published
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status = ExpertShareStatus.Failed
            }
        }
    }
    LaunchedEffect(request) {
        if (startPending) {
            if (allowed) start() else onStarted()
        }
    }
    val busy = status == ExpertShareStatus.Publishing || (startPending && allowed)
    ExplicitDesignShareStatus(
        allowed = allowed,
        busy = busy,
        status = status,
        showRetry = retryAllowed && allowed && status.canStart(),
        onRetry = ::start,
        onClose = onClose
    )
}

private fun ExpertShareStatus.canStart(): Boolean =
    this == ExpertShareStatus.Stopped || this == ExpertShareStatus.Failed

@Composable
private fun ExplicitDesignShareStatus(
    allowed: Boolean,
    busy: Boolean,
    status: ExpertShareStatus,
    showRetry: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.editor_share_to_community)) },
        text = {
            val label = when {
                !allowed -> R.string.community_share_needs_verified_account
                busy -> R.string.community_share_publishing
                status == ExpertShareStatus.Published -> R.string.pointify_expert_publish_done
                else -> R.string.pointify_expert_publish_error
            }
            Text(stringResource(label))
        },
        confirmButton = {
            if (showRetry && !busy) {
                TextButton(onClick = onRetry) {
                    Text(stringResource(R.string.community_retry_action))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onClose) {
                Text(stringResource(R.string.ui_done))
            }
        }
    )
}

internal data class ConfirmedStudioExpertReceipt(
    val jobId: String,
    val publicId: String,
    val digest: String
)

internal suspend fun publishExactExpertReceipt(
    client: ExpertRecipePublicationClient,
    submission: NativeExpertReceipt,
    local: ByteArray
): ConfirmedStudioExpertReceipt? {
    val slot = submission.slot
    val initial = client.state(slot.slot, slot.ownerUid)
    val id = submission.pin(initial.id)
    val refreshed = client.refreshReceipt(slot.slot, slot.ownerUid, id, initial)
    val ready = client.awaitReview(slot.slot, slot.ownerUid, refreshed)
    require(submission.pin(ready.id) == id)
    return when (ready.status) {
        "published" -> readPreviouslyPublishedExpert(
            ready,
            local,
            readPng = client::publishedPng,
            readState = { client.state(slot.slot, slot.ownerUid) }
        )
        "hidden" -> null
        else -> confirmStudioExpert(client, slot.slot, id, slot.ownerUid, ready.status, local)
    }
}

internal suspend fun readPreviouslyPublishedExpert(
    job: ExpertRecipeJob,
    local: ByteArray,
    readPng: suspend (String) -> ByteArray,
    readState: suspend () -> ExpertRecipeJob
): ConfirmedStudioExpertReceipt? {
    val publicId = requireNotNull(job.publicId)
    val png = readPng(publicId)
    if (!canonicalExpertPixelsMatch(local, png)) return null
    val current = readState()
    val stillPublished = current.id == job.id && current.publicId == publicId &&
        current.status == "published"
    return if (stillPublished) {
        val digest = MessageDigest.getInstance("SHA-256").digest(png).joinToString("") {
            "%02x".format(it)
        }
        ConfirmedStudioExpertReceipt(job.id, publicId, digest)
    } else {
        null
    }
}

private suspend fun confirmStudioExpert(
    client: ExpertRecipePublicationClient,
    slot: Int,
    id: String,
    owner: String,
    status: String,
    local: ByteArray
): ConfirmedStudioExpertReceipt {
    require(status == "ready_for_review")
    val reviewed = client.review(id, owner)
    require(
        reviewed.hotspotX == CANONICAL_EXPERT_HOTSPOT &&
            reviewed.hotspotY == CANONICAL_EXPERT_HOTSPOT
    )
    require(canonicalExpertPixelsMatch(local, reviewed.bytes())) {
        "The hosted render differs from the selected design"
    }
    val publicId = confirmOrReadExactExpertReceipt(
        id,
        confirm = { client.confirm(reviewed) },
        read = { client.state(slot, owner) }
    )
    return ConfirmedStudioExpertReceipt(id, publicId, reviewed.digest)
}

internal suspend fun confirmOrReadExactExpertReceipt(
    jobId: String,
    confirm: suspend () -> String,
    read: suspend () -> ExpertRecipeJob
): String = try {
    confirm()
} catch (responseError: IOException) {
    // The write may have committed even if its response did not arrive. Never replay it here.
    val job = read()
    job.publicId?.takeIf { job.id == jobId && job.status in setOf("published", "hidden") }
        ?: throw responseError
}

private const val CANONICAL_EXPERT_EDGE = 18
private const val CANONICAL_EXPERT_HOTSPOT = 9.5 / CANONICAL_EXPERT_EDGE

internal fun canonicalExpertPixelsMatch(local: ByteArray, reviewed: ByteArray): Boolean {
    val expected = canonicalExpertPixels(local)
    val actual = canonicalExpertPixels(reviewed)
    return expected != null && actual != null && expected.contentEquals(actual)
}

private fun canonicalExpertPixels(png: ByteArray): IntArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    if (bounds.outMimeType != "image/png" || bounds.outWidth != CANONICAL_EXPERT_EDGE ||
        bounds.outHeight != CANONICAL_EXPERT_EDGE
    ) {
        return null
    }
    val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size, options)
    return bitmap?.let(::readCanonicalPixels)
}

private fun readCanonicalPixels(bitmap: Bitmap): IntArray = try {
    IntArray(CANONICAL_EXPERT_EDGE * CANONICAL_EXPERT_EDGE).also { pixels ->
        bitmap.getPixels(
            pixels,
            0,
            CANONICAL_EXPERT_EDGE,
            0,
            0,
            CANONICAL_EXPERT_EDGE,
            CANONICAL_EXPERT_EDGE
        )
    }
} finally {
    bitmap.recycle()
}
