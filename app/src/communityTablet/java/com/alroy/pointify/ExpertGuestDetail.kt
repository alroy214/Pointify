package com.alroy.pointify

import android.content.Context
import android.content.Intent
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.CommunityCursorActions
import com.alroy.pointify.community.CommunityDetailCreatorLine
import com.alroy.pointify.community.CommunityDetailPage
import com.alroy.pointify.community.CommunityPreviewFrame
import com.alroy.pointify.community.firebase.ExpertGuestCredit
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import com.alroy.pointify.community.firebase.FirebaseExpertImageStars
import kotlinx.coroutines.Dispatchers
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
    val result = key(client, record) { rememberExpertDetailMedia(client, record, invalidAnimation) }
    val mediaVerified = result?.isSuccess == true
    val credit = key(thumbnails, record, mediaVerified) {
        val verified by produceState<ExpertGuestCredit?>(null) {
            if (mediaVerified && record.mime == "image/png") {
                value = guestRead { thumbnails.credit(record) }.getOrNull()
            }
        }
        verified
    }
    val creatorOpen = rememberExpertCreatorOpen(record, mediaVerified, credit)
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
            { CommunityDetailCreatorLine(verifiedExpertCreatorLabel(credit?.creator, true), onOpen = creatorOpen) }
        } else {
            null
        },
        metadata = { if (mediaVerified) ExpertTrustedAiBadge() },
        actions = {
            if (mediaVerified) ExpertDetailActionRow(record, label, capabilities)
        }
    )
}

@Composable
private fun rememberExpertCreatorOpen(
    record: ExpertGuestRecipe,
    mediaVerified: Boolean,
    credit: ExpertGuestCredit?
): (() -> Unit)? {
    val context = LocalContext.current
    val enabled = remember(context) {
        loadPreviewCommunityConfig(context)?.expertCreatorSourceAliasEnabled == true
    }
    val verifiedPng = mediaVerified && record.mime == "image/png"
    if (!enabled || !verifiedPng || credit == null) return null
    val alias = key(record, credit) {
        val verified by produceState<String?>(null) {
            value = guestRead {
                withContext(Dispatchers.IO) {
                    PublicCreatorClient().expertSourceAlias(
                        record.id,
                        record.digest,
                        credit.creator
                    )
                }
            }.getOrNull()
        }
        verified
    }
    return alias?.let { verifiedAlias ->
        {
            context.startActivity(expertCreatorOpenIntent(context, verifiedAlias))
        }
    }
}

internal fun expertCreatorOpenIntent(context: Context, verifiedAlias: String): Intent =
    Intent(context, PublicCreatorLinkActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setData(Uri.parse(PublicCreatorLink.url(verifiedAlias)))

@Composable
private fun rememberExpertDetailMedia(
    client: ExpertGuestSource,
    record: ExpertGuestRecipe,
    invalidAnimation: (String) -> Unit
): Result<Drawable>? {
    val preview by produceState<Result<Drawable>?>(null, client, record) {
        value = guestRead {
            val bytes = client.guest(record)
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
    LaunchedEffect(record.id, preview) {
        if (preview?.exceptionOrNull() is InvalidPublishedAnimation) invalidAnimation(record.id)
    }
    return preview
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
    capabilities: ExpertDetailCapabilities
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
            { ExpertImageStarButton(record, stars) }
        }
    )
}

private class InvalidPublishedAnimation : IllegalArgumentException()
