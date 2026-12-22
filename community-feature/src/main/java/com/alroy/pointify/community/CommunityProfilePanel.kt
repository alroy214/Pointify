package com.alroy.pointify.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private val avatarColors = listOf(
    Color(0xFFB2C4FF), Color(0xFFA4DFBF), Color(0xFFFFBF9E),
    Color(0xFFC8B5FA), Color(0xFF8ED9E5), Color(0xFFF5A2AC),
    Color(0xFFE8D28D), Color(0xFFE2B7ED),
)

@Composable
internal fun CommunityAvatarIcon(
    avatar: CommunityAvatar,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bitmap = remember(avatar.publicExpert) { avatar.publicExpert?.bitmap() }
    DisposableEffect(bitmap) { onDispose { bitmap?.recycle() } }
    val color = avatarColors[avatar.effectiveBackgroundIndex]
    Box(modifier.clip(CircleShape).background(color.copy(alpha = .24f)),
        contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.community_avatar_expert),
                modifier = Modifier.fillMaxSize(.84f).testTag("public-expert-avatar"),
            )
        } else if (avatar.pointer != null) {
            val pointer = avatar.pointer
            preview(GalleryDesign("avatar", "avatar", "", "Avatar", "",
                CommunityCategory.CLASSIC, 0, pointer), Modifier.fillMaxSize(.84f))
        } else {
            Image(
                painterResource(communityAvatarArt[avatar.doodle]),
                contentDescription = stringArrayResource(R.array.community_avatar_names)[avatar.doodle],
                modifier = Modifier.fillMaxSize(.38f),
                colorFilter = ColorFilter.tint(color),
            )
        }
    }
}

@Composable
internal fun CommunityProfilePanel(
    controller: CommunityProfileController,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
) {
    val state by controller.state.collectAsState()
    val draft = state.draft
    var picker by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller) { controller.load() }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CommunityAvatarIcon(
            draft.avatar, preview,
            Modifier.size(76.dp).testTag("community-own-avatar")
                .clip(CircleShape).clickable(enabled = state.loaded && !state.busy) {
                    controller.beginEdit()
                    picker = true
                },
        )
        Text(
            publicHandle(draft.handle).ifBlank { stringResource(R.string.community_profile_create) },
            style = MaterialTheme.typography.titleMedium,
        )
        if (state.loaded && !state.editing) {
            TextButton(onClick = controller::beginEdit, enabled = !state.busy) {
                Text(stringResource(R.string.community_profile_edit))
            }
        }
        if (state.editing) {
            ProfileFields(state, controller)
        } else if (!state.loaded && state.failed) {
            TextButton(onClick = controller::load) { Text(stringResource(R.string.community_retry)) }
        }
        if (state.failed) Text(stringResource(R.string.community_profile_failed),
            color = MaterialTheme.colorScheme.error)
    }
    if (picker) AvatarPicker(draft.avatar, preview, { avatar ->
        controller.chooseStandardAvatar(avatar); picker = false
    }, { avatar ->
        controller.edit(draft.copy(avatar = draft.avatar.copy(backgroundIndex = avatar.backgroundIndex)))
        picker = false; controller.choosePointer()
    }, { picker = false })
    state.sources?.let { sources ->
        AlertDialog(onDismissRequest = controller::closePicker,
            title = { Text(stringResource(R.string.community_avatar_pointer)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(sources, key = { "local:" + it.id }) { source ->
                        TextButton(onClick = { controller.pickPointer(source.id) }, enabled = !state.busy) {
                            Text(source.title)
                        }
                    }
                    items(state.expertSources, key = { "public:" + it.id }) { source ->
                        TextButton(onClick = { controller.pickExpertAvatar(source.id) }, enabled = !state.busy) {
                            Text(source.title)
                        }
                    }
                    if (state.expertCursor != null) item {
                        TextButton(onClick = controller::moreExpertAvatars, enabled = !state.busy) {
                            Text(stringResource(R.string.community_load_more))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = controller::closePicker) {
                Text(stringResource(R.string.community_close))
            } })
    }
}

@Composable
private fun ProfileFields(state: CommunityProfileUi, controller: CommunityProfileController) {
    val draft = state.draft
    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(publicHandle(draft.handle), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = controller::rerollHandle, enabled = !state.busy) {
                Text(stringResource(R.string.community_handle_reroll))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = controller::save, enabled = !state.busy &&
                validHandle(draft.handle)) {
                Text(stringResource(R.string.community_save_profile))
            }
            TextButton(onClick = controller::cancelEdit, enabled = !state.busy) {
                Text(stringResource(R.string.community_cancel))
            }
        }
    }
}

@Composable
private fun AvatarPicker(
    selected: CommunityAvatar,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    choose: (CommunityAvatar) -> Unit,
    choosePointer: (CommunityAvatar) -> Unit,
    close: () -> Unit,
) {
    var pending by remember(selected) { mutableStateOf(selected) }
    AlertDialog(onDismissRequest = close,
        modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(.94f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(stringResource(R.string.community_avatar_choose)) },
        text = {
            LazyVerticalGrid(columns = GridCells.Fixed(4),
                modifier = Modifier.heightIn(max = 440.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AvatarBackgroundPicker(pending) { pending = pending.copy(backgroundIndex = it) }
                }
                itemsIndexed(communityAvatarDoodles) { index, _ ->
                    val active = pending.publicExpert == null && pending.pointer == null && pending.doodle == index
                    val candidate = pending.copy(doodle = index, pointer = null, publicExpert = null)
                    val color = avatarColors[candidate.effectiveBackgroundIndex]
                    Box(Modifier.aspectRatio(1f).clip(CircleShape)
                        .border(if (active) 2.dp else 0.dp,
                            if (active) color else Color.Transparent, CircleShape)
                        .selectable(selected = active, role = Role.RadioButton,
                            onClick = { pending = candidate }),
                        contentAlignment = Alignment.Center) {
                        CommunityAvatarIcon(candidate, preview,
                            Modifier.fillMaxSize().padding(3.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choose(pending) }) {
                Text(stringResource(R.string.community_avatar_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = { choosePointer(pending) }) {
                Text(stringResource(R.string.community_avatar_pointer))
            }
        },
    )
}

@Composable
private fun AvatarBackgroundPicker(avatar: CommunityAvatar, choose: (Int?) -> Unit) {
    val names = stringArrayResource(R.array.community_avatar_background_names)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.community_avatar_background),
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { choose(null) }) {
                Text(stringResource(R.string.community_avatar_background_reset))
            }
        }
        repeat(2) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(4) { column ->
                    val index = row * 4 + column
                    val selected = avatar.backgroundIndex == index
                    Box(Modifier.weight(1f).height(48.dp),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(40.dp).clip(CircleShape)
                            .background(avatarColors[index])
                            .border(if (selected) 3.dp else 0.dp,
                                if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                CircleShape)
                            .selectable(selected = selected, role = Role.RadioButton,
                                onClick = { choose(index) })
                            .semantics { contentDescription = names[index] })
                    }
                }
            }
        }
    }
}
