package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Both entry paths can supply the same explicit two sections; no preview is played in the rows. */
@Composable
internal fun VerifiedCreatorInventoryPage(
    name: String,
    regular: CreatorInventorySectionUi,
    expert: CreatorInventorySectionUi,
    close: () -> Unit,
    onSelect: (CreatorEntry) -> Unit
) {
    CommunityCreatorProfilePage(back = close) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(name, style = MaterialTheme.typography.headlineSmall)
            CreatorInventorySection(CreatorKind.REGULAR, regular, onSelect)
            CreatorInventorySection(CreatorKind.EXPERT, expert, onSelect)
        }
    }
}

internal data class CreatorInventorySectionUi(
    val label: String,
    val emptyLabel: String,
    val rows: List<CreatorInventoryItem>,
    val loadMoreLabel: String,
    val loadMore: (() -> Unit)?
)

@Composable
private fun CreatorInventorySection(
    kind: CreatorKind,
    section: CreatorInventorySectionUi,
    onSelect: (CreatorEntry) -> Unit
) {
    Text(section.label, style = MaterialTheme.typography.titleMedium)
    val rows = section.rows.filter { it.entry.kind == kind }
    if (rows.isEmpty() && section.loadMore == null) Text(section.emptyLabel)
    rows.forEach { item ->
        TextButton(onClick = { onSelect(item.entry) }) { Text(item.title) }
    }
    section.loadMore?.let { next ->
        TextButton(onClick = next) { Text(section.loadMoreLabel) }
    }
}
