package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_MILLIS = 600L
private const val APK_MIME = "application/vnd.android.package-archive"

@Composable
internal fun UpdateDownloadControls(target: UpdateDownloadTarget) {
    val context = LocalContext.current.applicationContext
    val transfer = remember(context) { AppUpdateDownload(context) }
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.updates_download)
    var status by remember(target) { mutableStateOf(UpdateProgress(UpdateTransfer.IDLE)) }
    LaunchedEffect(transfer, target) {
        while (true) {
            val poll = safely { transfer.progress(target) } ?: UpdateProgress(UpdateTransfer.FAILED)
            if (poll.stage != UpdateTransfer.IDLE || status.stage != UpdateTransfer.FAILED) {
                status = poll
            }
            delay(POLL_MILLIS)
        }
    }
    when (status.stage) {
        UpdateTransfer.IDLE, UpdateTransfer.FAILED -> DownloadButton(title, status.stage) {
            scope.launch {
                status = safely {
                    transfer.start(target, title)
                    transfer.progress(target)
                } ?: UpdateProgress(UpdateTransfer.FAILED)
            }
        }
        UpdateTransfer.READY -> SaveUpdateButton(target) { transfer.export(target, it) }
        else -> TransferProgress(target.release.bytes, status) {
            scope.launch {
                status = safely {
                    transfer.cancel(target)
                    UpdateProgress(UpdateTransfer.IDLE)
                } ?: UpdateProgress(UpdateTransfer.FAILED)
            }
        }
    }
}

@Composable
private fun DownloadButton(title: String, stage: UpdateTransfer, start: () -> Unit) {
    if (stage == UpdateTransfer.FAILED) Text(stringResource(R.string.updates_transfer_failed))
    Button(onClick = start, modifier = Modifier.fillMaxWidth().testTag("update-install")) {
        Text(title)
    }
}

@Composable
private fun SaveUpdateButton(target: UpdateDownloadTarget, export: suspend (Uri) -> Unit) {
    val scope = rememberCoroutineScope()
    var saved by remember(target) { mutableStateOf<Boolean?>(null) }
    var savingKey by rememberSaveable { mutableStateOf<String?>(null) }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(APK_MIME)) { uri ->
            val stillSelected = savingKey == target.key
            savingKey = null
            if (uri != null && stillSelected) {
                scope.launch { saved = safely { export(uri) } != null }
            }
        }
    Text(stringResource(R.string.updates_transfer_ready))
    Button(
        enabled = savingKey == null,
        onClick = {
            savingKey = target.key
            try {
                save.launch("Pointify.${target.release.version}.apk")
            } catch (_: ActivityNotFoundException) {
                savingKey = null
                saved = false
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("update-save")
    ) { Text(stringResource(R.string.updates_save_apk)) }
    saved?.let { result ->
        Text(
            stringResource(
                if (result) R.string.updates_saved_apk else R.string.updates_transfer_failed
            )
        )
    }
}

@Composable
private fun TransferProgress(bytes: Long, status: UpdateProgress, cancel: () -> Unit) {
    val progress = (status.bytes.toFloat() / bytes).coerceIn(0f, 1f)
    val label = if (status.stage == UpdateTransfer.PAUSED) {
        R.string.updates_transfer_paused
    } else {
        R.string.updates_transfer_running
    }
    Text(stringResource(label))
    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
}

internal suspend fun <T> safely(block: suspend () -> T): T? = try {
    block()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
