package com.alroy.pointify

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityGallery
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryFilter
import com.alroy.pointify.community.GalleryState
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal const val COMMUNITY_TABLET_ENABLED = true
private const val DEMO_OUTLINE = -16777216
private const val DEMO_SIZE_DP = 32.0
private const val DEMO_STROKE_DP = 1.5
private const val DEMO_HOTSPOT_X = .16
private const val DEMO_HOTSPOT_Y = .12

@Composable
internal fun CommunityTabletPage(store: StudioStore, images: LocalImages) {
    val context = LocalContext.current
    val available = remember(context) { loadPreviewCommunityConfig(context) != null }
    // Do not restore consent across activity/process recreation or leaving the tab.
    var connected by remember { mutableStateOf(false) }
    if (available && connected) {
        BackHandler { connected = false }
        CommunityStudioScope(store, images) {
            val host = LocalNativeCommunityHost.current
            if (host != null) {
                NativeCommunityHost(host) { connected = false }
            } else {
                Text(stringResource(R.string.community_host_unavailable), Modifier.padding(16.dp))
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            if (available) {
                TextButton(
                    onClick = { connected = true },
                    modifier = Modifier.padding(
                        horizontal = 8.dp
                    ).testTag("community-connect-preview")
                ) {
                    Text(stringResource(R.string.ui_community_connect))
                }
            }
            CommunityOfflineCatalog(onlineAvailable = available)
        }
    }
}

@Composable
private fun CommunityOfflineCatalog(onlineAvailable: Boolean) {
    var search by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<CommunityCategory?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val credit = stringResource(R.string.ui_community_fixture_credit)
    val designs = listOf(
        demo(
            "arrow",
            credit,
            stringResource(R.string.ui_community_arrow),
            CommunityCategory.CLASSIC,
            "Arrow",
            0xff7875e8.toInt()
        ),
        demo(
            "diamond",
            credit,
            stringResource(R.string.ui_community_diamond),
            CommunityCategory.MINIMAL,
            "Diamond",
            0xffeb805f.toInt()
        )
    )
    CommunityGallery(
        state = GalleryState(filter = GalleryFilter(search, category), designs = designs),
        onSearchChange = { search = it },
        onCategoryChange = { category = it },
        onDesignSelected = { selectedId = it.id },
        preview = { item, modifier -> CommunityCatalogPreview(item, modifier) },
        header = {
            Text(
                stringResource(
                    if (onlineAvailable) {
                        R.string.ui_community_before_connect
                    } else {
                        R.string.ui_community_demo
                    }
                ),
                Modifier.fillMaxWidth().padding(8.dp).testTag("community-offline-demo")
            )
        }
    )
    designs.firstOrNull { it.id == selectedId }?.let { item ->
        AlertDialog(
            onDismissRequest = { selectedId = null },
            title = { Text(item.title) },
            text = { CommunityCatalogPreview(item, Modifier.size(120.dp)) },
            confirmButton = {
                TextButton(onClick = { selectedId = null }) {
                    Text(stringResource(R.string.ui_done))
                }
            }
        )
    }
}

private fun demo(
    id: String,
    credit: String,
    title: String,
    category: CommunityCategory,
    shape: String,
    fill: Int
) = GalleryDesign(
    id,
    "pointify-demo",
    credit,
    title,
    "",
    category,
    0,
    CommunityPointer(
        shape,
        fill,
        DEMO_OUTLINE,
        DEMO_SIZE_DP,
        DEMO_STROKE_DP,
        1.0,
        DEMO_HOTSPOT_X,
        DEMO_HOTSPOT_Y
    )
)
