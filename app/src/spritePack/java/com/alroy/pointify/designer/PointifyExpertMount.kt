package com.alroy.pointify.designer

import android.os.Build
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

internal const val POINTIFY_EXPERT_MOUNTED = true

@Composable
internal fun PointifyExpertMount(content: @Composable () -> Unit) {
    if (!EmbeddedSpriteBackend.supports(Build.SUPPORTED_ABIS)) {
        content()
        return
    }
    val context = LocalContext.current.applicationContext
    val privateDirectory = remember(context) { File(context.noBackupFilesDir, "expert-models") }
    val backend = remember(context) {
        EmbeddedSpriteBackend(context.assets) {
            val weights = ExpertSpritePack.file(privateDirectory)
            check(weights.length() == ExpertSpritePack.BYTES)
            weights.readBytes()
        }
    }
    var ready by remember(backend) { mutableStateOf(false) }
    LaunchedEffect(privateDirectory) {
        ready = runCatching { ExpertSpritePack.available(privateDirectory) }.getOrDefault(false)
    }
    val setup = ExpertLabSetup(ready) {
        if (ready) {
            Text(stringResource(R.string.designer_expert_sprite_hint))
        } else {
            DownloadSpriteSetup(privateDirectory) { ready = true }
        }
    }
    CompositionLocalProvider(
        LocalExpertRasterBackend provides backend,
        LocalExpertLabSetup provides setup,
        content = content
    )
}

@Composable
private fun DownloadSpriteSetup(directory: File, onReady: () -> Unit) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf(0L) }
    var message by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    Text(stringResource(R.string.designer_expert_pack_description))
    message?.let { Text(stringResource(it)) }
    if (job != null) {
        LinearProgressIndicator(progress = { progress.toFloat() / ExpertSpritePack.BYTES })
        TextButton(onClick = { job?.cancel() }) { Text(stringResource(android.R.string.cancel)) }
    } else {
        TextButton(onClick = {
            message = null
            progress = 0L
            job = scope.launch {
                try {
                    ExpertSpritePack.download(directory) { progress = it }
                    onReady()
                } catch (_: ExpertSpritePack.NoSpace) {
                    message = R.string.designer_expert_pack_space
                } catch (_: TimeoutCancellationException) {
                    message = R.string.designer_expert_pack_failed
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    message = R.string.designer_expert_pack_failed
                } finally {
                    job = null
                }
            }
        }) {
            Text(stringResource(R.string.designer_expert_pack_download))
        }
    }
}
