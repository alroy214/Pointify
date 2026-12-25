package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer

@Composable internal fun PointerGrid(
    entries: List<SavedPointer>,
    columns: Int,
    images: LocalImages,
    favorites: Set<String>,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    markEnd: Boolean = false,
    actions: DesignActions? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)) {
        val rows = entries.chunked(columns)
        rows.forEachIndexed { index, row ->
            val isEnd = index == rows.lastIndex && markEnd
            Row(
                modifier = if (isEnd) {
                    Modifier.fillMaxWidth().testTag(
                        "studio-detail-end"
                    )
                } else {
                    Modifier
                },
                horizontalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap),
                verticalAlignment = Alignment.Top
            ) {
                row.forEach { p ->
                    key(p.id) {
                        PointerTile(
                            p,
                            images,
                            p.id in favorites,
                            {
                                choose(p)
                            },
                            { favorite(p) },
                            Modifier.weight(1f),
                            actions?.takeIf {
                                p.id in
                                    it.ids
                            }
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Two equal cards in the viewport on every window size, matching the theme strip's RTL-aware scroll. */
@Composable
internal fun PointerCarousel(
    entries: List<SavedPointer>,
    images: LocalImages,
    favorites: Set<String>,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    actions: DesignActions
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tileWidth = ((maxWidth - StudioDimensions.ContentGap) / 2).coerceAtLeast(0.dp)
        Row(
            modifier = Modifier.fillMaxWidth().testTag("home-my-designs-carousel")
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap),
            verticalAlignment = Alignment.Top
        ) {
            entries.forEach { p ->
                key(p.id) {
                    PointerTile(
                        p,
                        images,
                        p.id in favorites,
                        { choose(p) },
                        { favorite(p) },
                        Modifier.width(tileWidth).testTag("home-saved-card-${p.id}"),
                        actions.takeIf { p.id in it.ids }
                    )
                }
            }
        }
    }
}

@Composable private fun PointerTile(
    p: SavedPointer,
    images: LocalImages,
    fav: Boolean,
    onChoose: () -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier,
    actions: DesignActions? = null
) {
    val displayName = p.displayName()
    val chooseDescription = stringResource(R.string.a11y_choose_design, displayName)
    val actionsDescription = stringResource(R.string.a11y_design_actions, displayName)
    var menuOpen by remember { mutableStateOf(false) }
    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.fillMaxWidth().height(
                    108.dp
                ).clip(
                    RoundedCornerShape(16.dp)
                ).background(MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clickable(role = Role.Button, onClick = onChoose).semantics {
                            contentDescription =
                                chooseDescription
                        },
                    contentAlignment = Alignment.Center
                ) {
                    PointerPreview(p.design, images, Modifier.size(66.dp))
                }
                if (actions != null) {
                    PointerTileMenu(
                        p,
                        actions,
                        actionsDescription,
                        menuOpen,
                        { menuOpen = it },
                        Modifier.align(Alignment.TopEnd)
                    )
                }
            }
            PointerTileFooter(displayName, fav, onChoose, onFavorite)
            StudioPublicationFooter(p)
        }
    }
}

@Composable
private fun StudioPublicationFooter(p: SavedPointer) {
    LocalRetryStudioPublication.current?.invoke(p)?.let { retry ->
        androidx.compose.material3.TextButton(onClick = retry) {
            Text(stringResource(R.string.library_community_share_retry))
        }
    }
}

@Composable
private fun PointerTileFooter(
    displayName: String,
    fav: Boolean,
    onChoose: () -> Unit,
    onFavorite: () -> Unit
) {
    val favoriteDescription = if (fav) {
        stringResource(R.string.a11y_remove_favorite, displayName)
    } else {
        stringResource(R.string.a11y_add_favorite, displayName)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            displayName,
            Modifier.weight(1f).clickable(role = Role.Button, onClick = onChoose),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1
        )
        IconButton(
            onClick = onFavorite,
            modifier = Modifier.semantics {
                contentDescription =
                    favoriteDescription
            }
        ) {
            Text(
                if (fav)"♥" else "♡",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 24.sp
            )
        }
    }
}

@Composable
private fun PointerTileMenu(
    p: SavedPointer,
    actions: DesignActions,
    actionsDescription: String,
    menuOpen: Boolean,
    setMenuOpen: (Boolean) -> Unit,
    modifier: Modifier
) {
    Box(modifier.padding(2.dp)) {
        FilledTonalIconButton(
            onClick = { setMenuOpen(true) },
            enabled = actions.enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.testTag("pointer-menu-${p.id}").semantics {
                contentDescription = actionsDescription
            }
        ) {
            StudioVectorIcon(
                R.drawable.ic_action_overflow,
                StudioDimensions.NavigationIcon
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { setMenuOpen(false) }) {
            QuickApplyTileMenuItem(p, actions, onDismiss = { setMenuOpen(false) })
            DropdownMenuItem(text = {
                Text(stringResource(R.string.ui_export))
            }, leadingIcon = { ActionGlyph(StudioGlyph.Export) }, onClick = {
                setMenuOpen(false)
                actions.export(p)
            })
            DropdownMenuItem(text = {
                Text(stringResource(R.string.ui_share))
            }, leadingIcon = { ActionGlyph(StudioGlyph.Share) }, onClick = {
                setMenuOpen(false)
                actions.share(p)
            })
            val knownCommunityStatus = LocalPublishedLibraryLabels.current[p.id] != null
            if (!knownCommunityStatus) {
                PublishTileMenuItem(actions.publishAction(p), onDismiss = { setMenuOpen(false) })
            }
            MiniDivider()
            DropdownMenuItem(text = {
                Text(
                    stringResource(R.string.ui_remove),
                    color = MaterialTheme.colorScheme.error
                )
            }, leadingIcon = {
                CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.error
                ) {
                    ActionGlyph(StudioGlyph.Remove)
                }
            }, onClick = {
                setMenuOpen(false)
                actions.remove(p)
            })
        }
    }
}

@Composable
private fun QuickApplyTileMenuItem(p: SavedPointer, actions: DesignActions, onDismiss: () -> Unit) {
    val apply = actions.quickApply ?: return
    if (p.id == actions.appliedProfileId) return
    DropdownMenuItem(
        text = { Text(stringResource(R.string.ui_apply)) },
        leadingIcon = { ActionGlyph(StudioGlyph.Apply) },
        enabled = actions.canQuickApply,
        modifier = Modifier.testTag("home-quick-apply"),
        onClick = {
            onDismiss()
            apply(p)
        }
    )
}

@Composable
private fun PublishTileMenuItem(publish: (() -> Unit)?, onDismiss: () -> Unit) {
    if (publish == null) return
    DropdownMenuItem(
        text = { Text(stringResource(R.string.library_community_publish)) },
        leadingIcon = { ActionGlyph(StudioGlyph.Community) },
        onClick = {
            onDismiss()
            publish()
        },
        modifier = Modifier.testTag("publish-library-design")
    )
}
