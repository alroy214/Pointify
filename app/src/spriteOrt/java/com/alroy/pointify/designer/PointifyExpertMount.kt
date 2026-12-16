package com.alroy.pointify.designer

import android.os.Build
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R

internal const val POINTIFY_EXPERT_MOUNTED = true

@Composable
internal fun PointifyExpertMount(content: @Composable () -> Unit) {
    if (!EmbeddedSpriteBackend.supports(Build.SUPPORTED_ABIS)) {
        content()
        return
    }
    val context = LocalContext.current.applicationContext
    val backend = remember(context) { EmbeddedSpriteBackend(context.assets) }
    val ready = ExpertLabSetup(true) { Text(stringResource(R.string.designer_expert_sprite_hint)) }
    CompositionLocalProvider(
        LocalExpertRasterBackend provides backend,
        LocalExpertLabSetup provides ready
    ) {
        content()
    }
}
