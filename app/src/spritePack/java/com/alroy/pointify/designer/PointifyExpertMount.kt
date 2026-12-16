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
import com.alroy.pointify.notifications.BackgroundWorkKind
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val POINTIFY_EXPERT_MOUNTED = true
private const val TRANSFER_POLL_MS = 750L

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
    val transfer = remember(context, privateDirectory) {
        ExpertSpriteTransfer(AndroidExpertSpriteDownloads(context)) { input ->
            ExpertSpritePack.install(privateDirectory, input)
        }
    }
    var ready by remember(backend) { mutableStateOf(false) }
    LaunchedEffect(privateDirectory, transfer) {
        if (runCatching { ExpertSpritePack.available(privateDirectory) }.getOrDefault(false)) {
            ready = true
            transfer.cancel()
        }
    }
    val setup = ExpertLabSetup(ready) {
        if (ready) {
            Text(stringResource(R.string.designer_expert_sprite_hint))
        } else {
            DownloadSpriteSetup(transfer) { ready = true }
        }
    }
    CompositionLocalProvider(
        LocalExpertRasterBackend provides backend,
        LocalExpertLabSetup provides setup,
        content = content
    )
}

@Composable
private fun DownloadSpriteSetup(transfer: ExpertSpriteTransfer, onReady: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember(transfer) {
        mutableStateOf(ExpertTransferStatus(ExpertTransferState.IDLE))
    }
    var changing by remember(transfer) { mutableStateOf(false) }
    LaunchedEffect(transfer) {
        while (true) {
            val next = transfer.refresh()
            if (next.state == ExpertTransferState.READY) {
                onReady()
                break
            }
            if (!changing && (next.state != ExpertTransferState.IDLE || status.state.isActive())) {
                status = next
            }
            delay(TRANSFER_POLL_MS)
        }
    }
    Text(stringResource(R.string.designer_expert_pack_description))
    DownloadPackMessage(status.state)
    if (status.state.isActive()) {
        LinearProgressIndicator(progress = { status.bytes.toFloat() / ExpertSpritePack.BYTES })
        TextButton(
            enabled = !changing,
            onClick = {
                changing = true
                scope.launch {
                    status = transfer.cancel()
                    changing = false
                }
            }
        ) { Text(stringResource(android.R.string.cancel)) }
    } else {
        TextButton(
            enabled = !changing,
            onClick = {
                changing = true
                scope.launch {
                    status = transfer.start()
                    changing = false
                    if (status.state == ExpertTransferState.ACTIVE) {
                        BackgroundWorkNotifications.offer(context, BackgroundWorkKind.DOWNLOAD)
                    }
                }
            }
        ) { Text(stringResource(R.string.designer_expert_pack_download)) }
    }
}

@Composable
private fun DownloadPackMessage(state: ExpertTransferState) {
    val message = when (state) {
        ExpertTransferState.PAUSED -> R.string.designer_expert_pack_paused
        ExpertTransferState.NO_SPACE -> R.string.designer_expert_pack_space
        ExpertTransferState.FAILED -> R.string.designer_expert_pack_failed
        else -> null
    }
    message?.let { Text(stringResource(it)) }
}

private fun ExpertTransferState.isActive() =
    this == ExpertTransferState.ACTIVE || this == ExpertTransferState.PAUSED
