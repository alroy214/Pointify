package com.alroy.pointify.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    val color = avatarColors[avatar.doodle % avatarColors.size]
    Box(modifier.clip(CircleShape).background(color.copy(alpha = .24f)),
        contentAlignment = Alignment.Center) {
        if (avatar.pointer != null) {
            val pointer = avatar.pointer
            preview(GalleryDesign("avatar", "avatar", "", "Avatar", "",
                CommunityCategory.CLASSIC, 0, pointer), Modifier.size(72.dp))
        } else {
            Image(
                painterResource(communityAvatarArt[avatar.doodle]),
                contentDescription = stringArrayResource(R.array.community_avatar_names)[avatar.doodle],
                modifier = Modifier.fillMaxSize(.84f),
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.community_my_profile), style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CommunityAvatarIcon(draft.avatar, preview, Modifier.size(76.dp)
                .clip(CircleShape).clickable(enabled = state.loaded && !state.busy) {
                    controller.beginEdit()
                    picker = true
                })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(draft.name.ifBlank { stringResource(R.string.community_profile_create) },
                    style = MaterialTheme.typography.titleMedium)
                if (draft.handle.isNotBlank()) Text("@" + draft.handle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.loaded && !state.editing) TextButton(onClick = controller::beginEdit,
                    enabled = !state.busy) { Text(stringResource(R.string.community_profile_edit)) }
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
    if (picker) AvatarPicker(preview, { avatar ->
        controller.edit(draft.copy(avatar = avatar)); picker = false
    }, { picker = false; controller.choosePointer() }, { picker = false })
    state.sources?.let { sources ->
        AlertDialog(onDismissRequest = controller::closePicker,
            title = { Text(stringResource(R.string.community_avatar_pointer)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(sources, key = { it.id }) { source ->
                        TextButton(onClick = { controller.pickPointer(source.id) }, enabled = !state.busy) {
                            Text(source.title)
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
    val invalidHandle = draft.handle.isNotBlank() && !validHandle(draft.handle)
    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(draft.name, { controller.edit(draft.copy(name = it.take(40))) },
            label = { Text(stringResource(R.string.community_display_name)) },
            singleLine = true, enabled = !state.busy, shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(draft.handle, { controller.edit(draft.copy(handle = it.take(20))) },
            label = { Text(stringResource(R.string.community_handle)) },
            prefix = { Text("@") }, isError = invalidHandle,
            supportingText = { if (invalidHandle) Text(stringResource(R.string.community_handle_format)) },
            singleLine = true, enabled = !state.busy, shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = controller::save, enabled = !state.busy &&
                validHandle(draft.handle) && draft.name.isNotBlank()) {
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
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    choose: (CommunityAvatar) -> Unit,
    choosePointer: () -> Unit,
    close: () -> Unit,
) {
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(R.string.community_avatar_choose)) },
        text = {
            LazyVerticalGrid(columns = GridCells.Fixed(4), modifier = Modifier.heightIn(max = 300.dp)) {
                itemsIndexed(communityAvatarDoodles) { index, _ ->
                    TextButton(onClick = { choose(CommunityAvatar(index)) }) {
                        CommunityAvatarIcon(CommunityAvatar(index), preview, Modifier.size(48.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = choosePointer) {
            Text(stringResource(R.string.community_avatar_pointer))
        } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.community_cancel)) } },
    )
}
