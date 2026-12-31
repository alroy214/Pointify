package com.alroy.pointify

import android.content.Context
import android.content.Intent
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.CommunityCursorActions
import com.alroy.pointify.community.CommunityDetailCreatorLine
import com.alroy.pointify.community.CommunityDetailPage
import com.alroy.pointify.community.CommunityPreviewFrame
import com.alroy.pointify.community.firebase.ExpertGuestCredit
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class ExpertDetailCapabilities(
    val favorite: ExpertImageFavoriteAction?,
    val share: (() -> Unit)?,
    val stars: FirebaseExpertImageStars?
)

@Composable
internal fun ExpertSelectedDetail(
    client: ExpertGuestSource,
    record: ExpertGuestRecipe,
    thumbnails: ExpertGuestThumbnails,
    favorites: ExpertImageFavoritesUi,
    share: ((ExpertGuestRecipe) -> Unit)?,
    stars: FirebaseExpertImageStars?,
    invalidAnimation: (String) -> Unit,
    close: () -> Unit
) {
    val canUsePngActions = record.mime == "image/png"
    val capabilities = ExpertDetailCapabilities(
        favorite = if (canUsePngActions) favorites.action(record, thumbnails) else null,
        share = if (canUsePngActions) share?.let { action -> { action(record) } } else null,
        stars = stars.takeIf { canUsePngActions }
    )
    ExpertGuestDetail(client, record, thumbnails, capabilities, invalidAnimation, close)
}

@Composable
private fun ExpertGuestDetail(
    client: ExpertGuestSource,
    record: ExpertGuestRecipe,
    thumbnails: ExpertGuestThumbnails,
    capabilities: ExpertDetailCapabilities,
    invalidAnimation: (String) -> Unit,
    close: () -> Unit
) {
    BackHandler(onBack = close)
    val result = rememberExpertDetailMedia(client, thumbnails, record, invalidAnimation)
    val mediaVerified = result?.isSuccess == true
    val credit = rememberExpertDetailCredit(thumbnails, record, mediaVerified)
    val detailActive = rememberExpertDetailActive(record, thumbnails)
    val creator = rememberExpertCreatorPresentation(thumbnails, record, mediaVerified, true)
    val canonicalShare = capabilities.share ?: rememberCanonicalExpertShare(
        thumbnails,
        record,
        creator.proof,
        mediaVerified
    )
    val title = verifiedExpertPngTitle(
        record.mime,
        record.digest,
        mediaVerified,
        credit?.title ?: record.publicTitle
    )
    val label = title ?: stringResource(
        if (record.mime == "image/gif") {
            R.string.expert_v2_preview_gif
        } else {
            R.string.expert_v2_preview_png
        }
    )
    CommunityDetailPage(
        title = label,
        onBack = close,
        artwork = { ExpertDetailArtwork(record, label, result) },
        creator = if (mediaVerified) {
            { ExpertDetailCreatorLine(thumbnails, record, creator, credit, detailActive) }
        } else {
            null
        },
        metadata = { if (mediaVerified) ExpertTrustedAiBadge() },
        actions = {
            if (mediaVerified) {
                ExpertDetailActionRow(
                    record,
                    label,
                    capabilities.copy(share = canonicalShare),
                    thumbnails.starSnapshots
                )
            }
        }
    )
}

@Composable
private fun rememberExpertDetailCredit(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    mediaVerified: Boolean
): ExpertGuestCredit? {
    val credit by produceState<ExpertGuestCredit?>(null, thumbnails, record, mediaVerified) {
        value = null
        if (mediaVerified && record.mime == "image/png") {
            value = guestRead { thumbnails.credit(record) }.getOrNull()
        }
    }
    return credit
}

@Composable
private fun rememberExpertDetailActive(
    record: ExpertGuestRecipe,
    thumbnails: ExpertGuestThumbnails
): AtomicBoolean {
    val detailActive = remember(record, thumbnails) { AtomicBoolean(false) }
    DisposableEffect(detailActive) {
        detailActive.set(true)
        onDispose { detailActive.set(false) }
    }
    return detailActive
}

@Composable
private fun ExpertDetailCreatorLine(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertCreatorPresentation,
    credit: ExpertGuestCredit?,
    detailActive: AtomicBoolean
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    CommunityDetailCreatorLine(
        verifiedExpertCreatorLabel(
            creator.proof?.name ?: credit?.creator,
            true,
            creator.availability
        ),
        onOpen = creator.proof?.let { proof ->
            {
                if (canOpenExpertCreator(
                        thumbnails,
                        record,
                        creator,
                        detailActive.get(),
                        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    )
                ) {
                    context.startActivity(
                        expertSourceCreatorIntent(context, proof, record.id, record.digest)
                    )
                }
            }
        }
    )
}

internal data class ExpertCreatorPresentation(
    val receipt: ExpertCreatorReceipt?,
    val availability: ExpertCreatorAvailability,
    val revision: Long
) {
    val proof: ExpertSourceCreator? get() = receipt?.takeIf { it.isFresh() }?.proof
}

internal fun canOpenExpertCreator(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    creator: ExpertCreatorPresentation,
    visible: Boolean,
    foreground: Boolean
): Boolean = visible && foreground && thumbnails.creatorProofCurrent(record, creator.revision) &&
    creator.proof?.matches(record.id, record.digest) == true

@Composable
internal fun rememberExpertCreatorPresentation(
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    mediaVerified: Boolean,
    visible: Boolean
): ExpertCreatorPresentation {
    val context = LocalContext.current
    val proofEnabled = remember(context) {
        loadPreviewCommunityConfig(context)?.expertCreatorSourceAliasEnabled == true
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val expected = thumbnails.creatorProofRevision
    val eligible = proofEnabled && visible && mediaVerified && record.mime == "image/png" &&
        lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val currentSnapshot = eligible && thumbnails.creatorProofCurrent(record, expected)
    var attempt by remember(thumbnails, record, expected) { mutableStateOf(0L) }
    val result by produceState<Pair<Long, Result<ExpertCreatorReceipt?>>?>(
        null,
        thumbnails,
        record,
        expected,
        currentSnapshot,
        attempt
    ) {
        value = null
        if (currentSnapshot) {
            value = expected to guestRead { thumbnails.creatorProof(record) }
        }
    }
    // An equal media refresh never renews proof. Only the existing successful
    // quiet pass may re-prove a still-visible expired positive receipt.
    val previous = result?.takeIf {
        currentSnapshot && it.first == expected &&
            thumbnails.creatorProofCurrent(record, expected)
    }?.second
    val received = previous?.getOrNull()
    LaunchedEffect(thumbnails, record, expected, thumbnails.creatorReconciliationEpoch) {
        if (currentSnapshot && received?.isFresh() == false) attempt++
    }
    var expired by remember(received) { mutableStateOf(false) }
    LaunchedEffect(received) {
        if (received != null) {
            delay((received.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            expired = true
        }
    }
    return expertCreatorPresentation(previous, received, expired, eligible, record, expected)
}

internal fun expertSourceCreatorIntent(
    context: Context,
    creator: ExpertSourceCreator,
    publicationId: String,
    digest: String
): Intent {
    require(creator.matches(publicationId, digest))
    return Intent(context, PublicCreatorLinkActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setData(Uri.parse(PublicCreatorLink.url(creator.alias)))
}

@Composable
private fun rememberExpertDetailMedia(
    client: ExpertGuestSource,
    thumbnails: ExpertGuestThumbnails,
    record: ExpertGuestRecipe,
    invalidAnimation: (String) -> Unit
): Result<Drawable>? = key(client, thumbnails, record) {
    val cached = remember { thumbnails.cachedDetail(record)?.let { Result.success(it) } }
    val preview by produceState(cached) {
        if (cached == null) {
            value = guestRead {
                thumbnails.loadDetail(record) { bytes ->
                    withContext(Dispatchers.Default) {
                        if (record.mime == "image/gif" && !hasActualExpertMotion(bytes)) {
                            throw InvalidPublishedAnimation()
                        }
                        if (record.mime == "image/png") guestPngBounds(bytes)
                        val decoded = requireNotNull(decodeExpertCommunityMedia(bytes, record.mime))
                        if (record.mime == "image/gif") require(decoded is AnimatedImageDrawable)
                        decoded
                    }
                }
            }
        }
    }
    LaunchedEffect(record.id, preview) {
        if (preview?.exceptionOrNull() is InvalidPublishedAnimation) invalidAnimation(record.id)
    }
    preview
}

@Composable
private fun ExpertDetailArtwork(
    record: ExpertGuestRecipe,
    label: String,
    result: Result<Drawable>?
) {
    val drawable = result?.getOrNull()
    if (drawable != null && record.mime == "image/png") {
        StudioCursorMotionPreviews(
            designKey = record,
            selected = null,
            onSelected = null,
            appliesToCursor = false,
            hotspotX = record.hotspotX.toFloat(),
            hotspotY = record.hotspotY.toFloat(),
            compactCard = true,
            cycleLabel = true
        ) { motion ->
            CommunityPreviewFrame(Modifier) {
                RecipeDrawable(
                    drawable,
                    label,
                    Modifier.testTag("community-expert-v2-media").then(motion)
                )
            }
        }
    } else {
        CommunityPreviewFrame(Modifier) {
            when {
                result == null -> CircularProgressIndicator()
                drawable == null -> Text(stringResource(R.string.expert_v2_media_unavailable))
                else -> RecipeDrawable(
                    drawable,
                    label,
                    Modifier.testTag("community-expert-v2-media")
                )
            }
        }
    }
}

@Composable
private fun ExpertDetailActionRow(
    record: ExpertGuestRecipe,
    label: String,
    capabilities: ExpertDetailCapabilities,
    snapshots: ExpertStarSnapshots
) {
    if (capabilities.favorite == null && capabilities.share == null && capabilities.stars == null) {
        return
    }
    val favorite = capabilities.favorite
    val share = capabilities.share
    CommunityCursorActions(
        favorite = if (favorite != null) {
            {
                FavoriteSaveButton(
                    id = label,
                    favorite = favorite.label == R.string.expert_image_favorite_remove,
                    pending = null,
                    enabled = favorite.canRun(true)
                ) { favorite.run() }
            }
        } else {
            null
        },
        share = if (share != null) {
            { CommunityShareButton(label, true, "expert-detail-share") { share() } }
        } else {
            null
        },
        star = capabilities.stars?.let { stars ->
            { ExpertImageStarButton(record, stars, snapshots = snapshots) }
        }
    )
}

private class InvalidPublishedAnimation : IllegalArgumentException()
