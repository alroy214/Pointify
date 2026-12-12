package com.alroy.pointify

import android.content.ClipData
import android.content.Intent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class StudioFileActions(
    val designs: DesignActions,
    val importImage: () -> Unit,
    val importDesign: () -> Unit,
    val shareImage: (PointerDesign) -> Unit,
    val exportImage: (PointerDesign) -> Unit
)

/**
 * Owns Activity result contracts and the chooser, not storage or editor state.
 * The caller owns the screen's busy state and receives successful results.
 */
@Composable
internal fun rememberStudioFileActions(
    files: StudioFileOperations,
    profiles: List<SavedPointer>,
    enabled: Boolean,
    canStart: () -> Boolean,
    onBusy: (Boolean) -> Unit,
    onMessage: (String) -> Unit,
    onImageImported: (String) -> Unit,
    onDesignImported: () -> Unit,
    onRemove: (SavedPointer) -> Unit
): StudioFileActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportProfileId by rememberSaveable { mutableStateOf<String?>(null) }

    val executor = FileActionExecutor(scope, canStart, onBusy, onMessage)

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            executor.execute({
                it.message ?: context.getString(R.string.status_image_import_failed)
            }) {
                onImageImported(files.importer.importImage(uri))
                onMessage(context.getString(R.string.status_image_imported))
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val profile = profiles.firstOrNull { it.id == exportProfileId }
        exportProfileId = null
        if (uri != null && profile != null) {
            executor.execute({ context.getString(R.string.status_export_failed) }) {
                files.export(profile, uri)
                onMessage(context.getString(R.string.status_design_exported))
            }
        }
    }
    val imageExporter = rememberImageExporter(files, executor, canStart, onMessage)
    val profileImporter =
        rememberFileImporter(files, executor, onMessage, onImageImported, onDesignImported)
    val designs = DesignActions(
        ids = profiles.map { it.id }.toSet(),
        enabled = enabled,
        export = { profile ->
            if (canStart()) {
                exportProfileId = profile.id
                exportLauncher.launch(ProfileFiles.filename(profile))
            }
        },
        share = { profile ->
            executor.execute({ context.getString(R.string.status_share_failed) }) {
                val uri = files.prepareShare(profile)
                launchProfileShare(context, profile, uri)
            }
        },
        remove = onRemove
    )
    return StudioFileActions(
        designs = designs,
        importImage = { if (canStart()) importer.launch("image/*") },
        importDesign = { if (canStart()) profileImporter.launch(arrayOf("*/*")) },
        shareImage = { design ->
            executor.execute({ context.getString(R.string.status_share_failed) }) {
                val uri = files.prepareImageShare(design)
                launchImageShare(context, uri)
            }
        },
        exportImage = imageExporter
    )
}

internal fun pngExportContract() = ActivityResultContracts.CreateDocument("image/png")

@Composable
private fun rememberImageExporter(
    files: StudioFileOperations,
    executor: FileActionExecutor,
    canStart: () -> Boolean,
    onMessage: (String) -> Unit
): (PointerDesign) -> Unit {
    val context = LocalContext.current
    var pendingImage by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(pngExportContract()) { uri ->
        val snapshot = pendingImage
        pendingImage = null
        if (uri != null && snapshot != null) {
            executor.execute({ context.getString(R.string.status_image_export_failed) }) {
                files.exportImage(snapshot, uri)
                onMessage(context.getString(R.string.editor_download_saved))
            }
        }
    }
    return { design ->
        if (canStart() && pendingImage == null) {
            pendingImage = files.snapshotForImageExport(design)
            try {
                launcher.launch("Pointify.png")
            } catch (_: android.content.ActivityNotFoundException) {
                pendingImage = null
                onMessage(context.getString(R.string.status_image_export_failed))
            }
        }
    }
}

@Composable
private fun rememberFileImporter(
    files: StudioFileOperations,
    executor: FileActionExecutor,
    onMessage: (String) -> Unit,
    onImageImported: (String) -> Unit,
    onDesignImported: () -> Unit
): androidx.activity.compose.ManagedActivityResultLauncher<Array<String>, android.net.Uri?> {
    val context = LocalContext.current
    var importedGif by androidx.compose.runtime.remember {
        mutableStateOf<com.alroy.pointify.engine.CursorGif.Clip?>(null)
    }
    importedGif?.let { clip ->
        ImportedGifDialog(clip) { importedGif = null }
    }
    return rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            executor.execute({ error ->
                when {
                    error is StudioStaticImageImportFailure ->
                        context.getString(R.string.status_image_import_failed)
                    error is StudioGifImportFailure ->
                        context.getString(R.string.imported_gif_invalid)
                    error is StudioImportLimitFailure -> context.getString(
                        when (error.kind) {
                            StudioImportKind.Gif -> R.string.status_gif_import_too_large
                            StudioImportKind.Image -> R.string.status_image_import_too_large
                            StudioImportKind.Profile -> R.string.status_profile_import_too_large
                        }
                    )
                    else -> context.getString(
                        R.string.error_import_design,
                        error.message ?: context.getString(R.string.error_invalid_file)
                    )
                }
            }) {
                when (val result = files.importer.importFile(uri)) {
                    is StudioImportResult.Image -> {
                        onImageImported(result.id)
                        onMessage(context.getString(R.string.status_image_imported))
                    }
                    StudioImportResult.Profile -> {
                        onMessage(context.getString(R.string.status_design_imported))
                        onDesignImported()
                    }
                    is StudioImportResult.Gif -> importedGif = result.clip
                }
            }
        }
    }
}

private class FileActionExecutor(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val canStart: () -> Boolean,
    private val onBusy: (Boolean) -> Unit,
    private val onMessage: (String) -> Unit
) {
    fun execute(errorMessage: (Exception) -> String, action: suspend () -> Unit) {
        if (!canStart()) return
        onBusy(true)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recoverOperation(onFailure = { error ->
                    Log.w("Pointify", "Studio file action failed", error)
                    onMessage(errorMessage(error))
                }) {
                    coroutineContext.ensureActive()
                    action()
                }
            } finally {
                onBusy(false)
            }
        }
    }
}

private fun launchProfileShare(
    context: android.content.Context,
    profile: SavedPointer,
    uri: android.net.Uri
) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(profile.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(intent, context.getString(R.string.share_chooser_title))
    )
}

private fun launchImageShare(context: android.content.Context, uri: android.net.Uri) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("Pointify", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(intent, context.getString(R.string.editor_share_image))
    )
}
