package com.alroy.pointify

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.alroy.pointify.community.CommunityHostControllers
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.firebase.CommunityFirebaseConfig
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.FirebaseEnvironment
import com.alroy.pointify.community.firebase.accepts
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import org.json.JSONObject

internal class PreviewCommunityConfig(
    val firebase: CommunityFirebaseConfig,
    val webClientId: String?
)

/** No asset is shipped by default. Missing or mismatched client configuration fails closed. */
internal fun loadPreviewCommunityConfig(context: Context): PreviewCommunityConfig? =
    runCatching {
        val json = context.assets.open("pointify-community-preview.json").bufferedReader().use {
            JSONObject(it.readText())
        }
        val config = CommunityFirebaseConfig(
            json.getString("projectId"),
            json.getString("appId"),
            json.getString("senderId"),
            json.getString("apiKey")
        )
        require(FirebaseEnvironment.PREVIEW.accepts(context.packageName, config))
        PreviewCommunityConfig(config, json.optString("webClientId").takeIf { it.isNotBlank() })
    }.getOrNull()

private class NativeHostState {
    var owner by mutableStateOf<FirebaseCommunityHostSession?>(null)
    var controllers by mutableStateOf<CommunityHostControllers?>(null)
    var candidate by mutableStateOf<NativeCommunityPreview?>(null)
    var failed by mutableStateOf(false)

    fun clearGallery() {
        controllers = null
        candidate = null
    }
}

/** Created after an explicit entry tap; no default app or automatic sign-in. */
@Composable
internal fun NativeCommunityHost(
    activity: Activity,
    config: PreviewCommunityConfig,
    store: StudioStore,
    images: LocalImages,
    onExit: () -> Unit
) {
    val state = remember { NativeHostState() }
    val bridge = remember(store, images) {
        NativeCommunityStudioBridge(store, images) { state.candidate = it }
    }
    DisposableEffect(activity, config) {
        state.owner = runCatching {
            FirebaseCommunityHostSession(
                activity,
                config.firebase,
                config.webClientId,
                state::clearGallery
            )
        }.getOrNull()
        state.failed = state.owner == null
        onDispose {
            state.owner?.close()
            state.owner = null
            state.clearGallery()
        }
    }
    Dialog(
        onDismissRequest = onExit,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize()) {
            val owner = state.owner
            if (owner == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = onExit) {
                        Text(stringResource(R.string.community_host_review_failed))
                    }
                }
            } else {
                CommunityHostRoute(
                    account = owner.account,
                    googleAvailable = owner.googleAvailable,
                    session = state.controllers,
                    onOpenGallery = {
                        state.failed = false
                        state.controllers = runCatching { owner.openGallery(bridge) }.getOrNull()
                        state.failed = state.controllers == null
                    },
                    onCloseGallery = owner::closeGallery,
                    onExit = onExit,
                    preview = { _, modifier ->
                        // The catalog carries metadata, not trusted image bytes.
                        Box(modifier, contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.community_host_preview_label))
                        }
                    },
                    openFailed = state.failed
                )
            }
        }
    }
    state.candidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { state.candidate = null },
            title = { Text(candidate.title) },
            text = { LocalCandidateImage(candidate) },
            confirmButton = {
                TextButton(onClick = { state.candidate = null }) {
                    Text(stringResource(R.string.ui_done))
                }
            }
        )
    }
}
