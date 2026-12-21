package com.alroy.pointify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.core.SavedPointer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CommunityPublicVectorShare(
    design: GalleryDesign,
    host: NativeHostState,
    enabled: Boolean = true
) {
    if (design.pointer == null || design.hasImage || design.expertMime != null) return
    val transfer = host.controllers?.transfer
    val context = LocalContext.current
    val files = remember(context, host) { StudioFileOperations(context, host.store, host.images) }
    CommunityShareButton(design.id, enabled && transfer != null) {
        // Never export a cache/favorite. This read confirms published status on the server.
        val published = requireNotNull(transfer).downloadForFavorite(design.id)
        val profile = publicVectorShareProfile(design, published)
        val uri = files.prepareShare(profile)
        check(host.controllers?.transfer === transfer)
        launchProfileShare(context, profile, uri)
    }
}

internal fun publicVectorShareProfile(
    card: GalleryDesign,
    published: DownloadedDesign
): SavedPointer {
    require(published.id == card.id && published.creatorId == card.creatorId)
    require(!card.hasImage && card.expertMime == null && card.pointer == published.payload.pointer)
    require(!published.payload.hasCustomImage && published.payload.expertMedia == null)
    // ProfileFiles encodes only the public title and pointer parameters; no account or network data.
    return SavedPointer(
        UUID.randomUUID().toString(),
        published.title,
        published.payload.pointer.toNativePointer()
    )
}

@Composable
internal fun CommunityShareButton(
    id: String,
    enabled: Boolean,
    tag: String = "community-card-share-$id",
    share: suspend () -> Unit,
) {
    var pending by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.share_chooser_title)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(
            onClick = {
                if (!pending && enabled) {
                    pending = true
                    failed = false
                    scope.launch {
                        try {
                            share()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            pending = false
                        }
                    }
                }
            },
            enabled = !pending && enabled,
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier.testTag(tag).semantics {
                contentDescription =
                    label
            }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    if (pending) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(painterResource(R.drawable.ic_action_share), contentDescription = null)
                    }
                }
                CommunityActionCaption(R.string.community_card_share_label)
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.community_share_current_failed),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
internal fun CommunityActionCaption(labelRes: Int) {
    Text(
        stringResource(labelRes),
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center
    )
}
