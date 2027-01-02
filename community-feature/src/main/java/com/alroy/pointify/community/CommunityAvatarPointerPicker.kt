package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun CommunityAvatarPointerPicker(
    state: CommunityProfileUi,
    sources: List<LocalPublicationSource>,
    controller: CommunityProfileController,
    preview: @Composable (GalleryDesign, Modifier) -> Unit
) {
    val current = state.draft.avatar
    val selectedVector = selectedAvatarVector(sources, current)
    val selectedExpert = selectedAvatarExpert(state.expertSources, current)
    AlertDialog(
        onDismissRequest = controller::closePicker,
        title = { Text(stringResource(R.string.community_avatar_pointer)) },
        text = {
            LazyColumn(
                Modifier.heightIn(max = 320.dp).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(sources, key = { "local:" + it.id }) { source ->
                    AvatarChoiceRow(source.title, source.id == selectedVector, !state.busy, {
                        controller.pickPointer(source.id)
                    }) { modifier ->
                        val pointer = source.avatarPointer
                        if (pointer != null) {
                            val design = GalleryDesign(
                                source.id,
                                "avatar",
                                "",
                                source.title,
                                "",
                                CommunityCategory.CLASSIC,
                                0,
                                pointer
                            )
                            preview(design, modifier)
                        }
                    }
                }
                items(state.expertSources, key = { "public:" + it.id }) { source ->
                    val selected = source.id == selectedExpert
                    AvatarChoiceRow(source.title, selected, !state.busy, {
                        controller.pickExpertAvatar(source.id)
                    }) { modifier ->
                        if (selected) {
                            CommunityAvatarIcon(current, preview, modifier)
                        } else {
                            preview(source, modifier)
                        }
                    }
                }
                if (state.expertCursor != null) item {
                    TextButton(onClick = controller::moreExpertAvatars, enabled = !state.busy) {
                        Text(stringResource(R.string.community_load_more))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = controller::closePicker, enabled = !state.busy) {
                Text(stringResource(R.string.community_close))
            }
        }
    )
}

@Composable
private fun AvatarChoiceRow(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    thumbnail: @Composable (Modifier) -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                thumbnail(Modifier.size(30.dp))
            }
            Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (selected) Text("✓", color = MaterialTheme.colorScheme.primary)
        }
    }
}

internal fun selectedAvatarVector(
    sources: List<LocalPublicationSource>,
    avatar: CommunityAvatar
): String? = avatar.pointer?.takeIf { avatar.publicExpert == null }?.let { pointer ->
        sources.singleOrNull { it.avatarPointer == pointer }?.id
    }

private fun selectedAvatarExpert(sources: List<GalleryDesign>, avatar: CommunityAvatar): String? =
    avatar.publicExpert?.digest?.let { digest ->
        sources.singleOrNull { it.nativeExpertDigest == digest }?.id
    }
