package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.notifications.BackgroundWorkKind
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_MILLIS = 600L

@Composable
internal fun UpdateDownloadControls(target: UpdateDownloadTarget) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val transfer = remember(context) { AppUpdateDownload(context) }
    val scope = rememberCoroutineScope()
    val notice = rememberUpdateDownloadNotice(target)
    val title = stringResource(R.string.updates_download)
    var status by remember(target) { mutableStateOf(UpdateProgress(UpdateTransfer.IDLE)) }
    LaunchedEffect(transfer, target) {
        while (true) {
            val poll = captureUpdateProgress { transfer.progress(target) }
            if (poll.failure != null && poll.failure != status.failure) reportUpdateFailure(poll)
            if (poll.stage != UpdateTransfer.IDLE || status.stage != UpdateTransfer.FAILED) {
                status = poll
                notice.observe(poll.stage)
            }
            delay(POLL_MILLIS)
        }
    }
    when (status.stage) {
        UpdateTransfer.IDLE, UpdateTransfer.FAILED -> DownloadButton(title, status.stage) {
            UpdateDiagnosticLog.settingsTap()
            scope.launch {
                val attempt = notice.begin()
                status = captureUpdateProgress {
                    updateStep(UpdateFailure.ENQUEUE) { transfer.start(target, title) }
                    notice.accepted(attempt)
                    transfer.progress(target)
                }
                reportUpdateFailure(status)
                notice.observe(status.stage)
            }
        }
        UpdateTransfer.READY -> InstallUpdateButton(
            target,
            prepare = { transfer.installIntent(target) },
            discard = { transfer.cancel(target) }
        )
        else -> TransferProgress(target.release.bytes, status) {
            notice.cancel()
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
private fun rememberUpdateDownloadNotice(target: UpdateDownloadTarget): UpdateDownloadNotice {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notice = remember(context, lifecycle, target) {
        UpdateDownloadNotice {
            if (lifecycle.currentState == Lifecycle.State.RESUMED) {
                BackgroundWorkNotifications.offer(context, BackgroundWorkKind.DOWNLOAD)
            }
        }
    }
    DisposableEffect(lifecycle, notice) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) notice.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            notice.cancel()
        }
    }
    return notice
}

@Composable
private fun DownloadButton(title: String, stage: UpdateTransfer, start: () -> Unit) {
    if (stage == UpdateTransfer.FAILED) Text(stringResource(R.string.updates_transfer_failed))
    Button(onClick = start, modifier = Modifier.fillMaxWidth().testTag("update-install")) {
        Text(title)
    }
}

@Composable
private fun InstallUpdateButton(
    target: UpdateDownloadTarget,
    prepare: suspend () -> Intent,
    discard: suspend () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var launchFailed by remember(target) { mutableStateOf(false) }
    val installer = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val requestedKey = installingKey
        installingKey = null
        if (UpdateInstaller.shouldDiscard(result.resultCode, requestedKey, target.key)) {
            scope.launch { safely { discard() } }
        }
    }
    Text(stringResource(R.string.updates_transfer_ready))
    Button(
        enabled = installingKey == null,
        onClick = {
            launchFailed = false
            if (context.packageManager.canRequestPackageInstalls()) {
                installingKey = target.key
                scope.launch {
                    val request = safely(prepare)
                    val handedOff = request != null && openInstaller { installer.launch(request) }
                    if (!handedOff) {
                        installingKey = null
                        launchFailed = true
                    }
                }
            } else {
                val permission = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null)
                )
                launchFailed = !openInstaller { context.startActivity(permission) }
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("update-install-ready")
    ) { Text(stringResource(R.string.updates_install_apk)) }
    if (launchFailed) Text(stringResource(R.string.updates_install_unavailable))
}

private fun openInstaller(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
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

private suspend fun captureUpdateProgress(block: suspend () -> UpdateProgress): UpdateProgress =
    try {
        block()
    } catch (e: UpdateFailed) {
        UpdateProgress(UpdateTransfer.FAILED, failure = e.failure)
    } catch (_: IOException) {
        UpdateProgress(UpdateTransfer.FAILED, failure = UpdateFailure.UNEXPECTED_IO)
    } catch (_: SecurityException) {
        UpdateProgress(UpdateTransfer.FAILED, failure = UpdateFailure.UNEXPECTED_SECURITY)
    } catch (_: IllegalArgumentException) {
        UpdateProgress(UpdateTransfer.FAILED, failure = UpdateFailure.UNEXPECTED_ARGUMENT)
    }

private fun reportUpdateFailure(progress: UpdateProgress) {
    progress.failure?.let(UpdateDiagnosticLog::transferFailure)
}
