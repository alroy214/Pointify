package com.alroy.pointify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal class NativeHostState(val store: StudioStore, images: LocalImages) {
    val favorites = NativeCommunityFavorites(store, images)
    val bridge = NativeCommunityStudioBridge(store, images) { candidate = it }
    var owner by mutableStateOf<FirebaseCommunityHostSession?>(null)
    var controllers by mutableStateOf<CommunityHostControllers?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var failed by mutableStateOf(false)

    fun clearGallery() {
        controllers = null
        candidate = null
        failed = false
    }
}
