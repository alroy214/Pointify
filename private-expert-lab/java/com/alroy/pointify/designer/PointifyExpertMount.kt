package com.alroy.pointify.designer

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R
import com.alroy.pointify.designer.offline.SdTurboCpu
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal const val POINTIFY_EXPERT_MOUNTED = true

@Composable
internal fun PointifyExpertMount(content: @Composable () -> Unit) {
    if (!SdTurboCpu.available) {
        content()
        return
    }
    val context = LocalContext.current.applicationContext
    val directory = remember(context) { File(context.noBackupFilesDir, "expert-lab-models") }
    val ownership = remember(directory) { Mutex() }
    val backend = remember(directory) {
        PackedExpertRasterBackend(directory, ownership, AndroidCpuExpertProbe())
    }
    val installer = remember(directory) {
        ExpertPackInstaller(directory, context.contentResolver, ownership) { SdTurboCpu.busy }
    }
    var installed by remember(directory) { mutableStateOf(directory.isDirectory) }
    val setup = ExpertLabSetup(installed) {
        if (installed) {
            RemoveExpertPack(installer) { installed = false }
        } else {
            ExpertPackPicker(installer) { installed = true }
        }
    }
    CompositionLocalProvider(
        LocalExpertRasterBackend provides backend,
        LocalExpertLabSetup provides setup
    ) {
        content()
    }
}

private class OpenLocalModel : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
private fun ExpertPackPicker(installer: ExpertPackInstaller, complete: () -> Unit) {
    val scope = rememberCoroutineScope()
    var diffusion by remember { mutableStateOf<Uri?>(null) }
    var alpha by remember { mutableStateOf<Uri?>(null) }
    var importing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val diffusionPicker =
        rememberLauncherForActivityResult(remember { OpenLocalModel() }) {
            if (it != null) diffusion = it
        }
    val alphaPicker = rememberLauncherForActivityResult(remember { OpenLocalModel() }) {
        if (it != null) alpha = it
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.expert_lab_import_hint))
        if (failed) Text(stringResource(R.string.expert_lab_import_failed))
        if (importing) LinearProgressIndicator()
        val selectedDiffusion = diffusion
        val selectedAlpha = alpha
        ModelFileButton(
            importing,
            selectedDiffusion,
            R.string.expert_lab_pick_sd,
            R.string.expert_lab_sd_selected
        ) {
            diffusionPicker.launch(arrayOf("*/*"))
        }
        ModelFileButton(
            importing,
            selectedAlpha,
            R.string.expert_lab_pick_alpha,
            R.string.expert_lab_alpha_selected
        ) {
            alphaPicker.launch(arrayOf("*/*"))
        }
        Button(
            enabled = !importing && selectedDiffusion != null && selectedAlpha != null,
            onClick = {
                if (selectedDiffusion != null && selectedAlpha != null && !importing) {
                    importing = true
                    failed = false
                    scope.launch {
                        try {
                            installer.install(selectedDiffusion, selectedAlpha)
                            complete()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            importing = false
                        }
                    }
                }
            }
        ) {
            Text(stringResource(R.string.expert_lab_import))
        }
    }
}

@Composable
private fun ModelFileButton(
    importing: Boolean,
    selected: Uri?,
    pickLabel: Int,
    selectedLabel: Int,
    pick: () -> Unit
) {
    Button(enabled = !importing, onClick = pick) {
        Text(stringResource(if (selected == null) pickLabel else selectedLabel))
    }
}
