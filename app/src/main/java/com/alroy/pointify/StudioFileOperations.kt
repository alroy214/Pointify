package com.alroy.pointify

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.validateProfileName
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** File and persistence transactions. Activity launchers and feedback belong to the UI. */
internal class StudioFileOperations(
    context: Context,
    private val store: StudioStore,
    private val images: LocalImages
) {
    private val app = context.applicationContext
    private val shareFolder = File(app.cacheDir, "shared-profiles")

    suspend fun importImage(uri: Uri): String {
        var importedId: String? = null
        var completed = false
        try {
            withContext(Dispatchers.IO) { importedId = images.import(uri) }
            val id = requireNotNull(importedId)
            completed = true
            return id
        } finally {
            if (!completed) {
                withContext(NonCancellable + Dispatchers.IO) { importedId?.let(images::remove) }
            }
        }
    }

    suspend fun importDesign(uri: Uri) {
        var imported: SavedPointer? = null
        var committed = false
        try {
            withContext(Dispatchers.IO) { imported = ProfileFiles.read(app, uri, images) }
            val profile = requireNotNull(imported)
            coroutineContext.ensureActive()
            // Finish the bounded persistence transaction once started. Cancellation
            // after a committed write must never delete the referenced image.
            withContext(NonCancellable) {
                store.change { current ->
                    val name =
                        uniqueImportedDesignName(
                            profile.name,
                            current.saved.map {
                                it.name
                            }.toSet()
                        )
                    current.copy(saved = current.saved + profile.copy(name = name))
                }
                committed = true
            }
        } finally {
            if (!committed) {
                withContext(NonCancellable + Dispatchers.IO) {
                    imported?.design?.imageId?.let(images::remove)
                }
            }
        }
    }

    suspend fun export(profile: SavedPointer, uri: Uri) = withContext(Dispatchers.IO) {
        val bytes = ProfileFiles.encode(profile, images)
        app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: error("File unavailable")
    }

    private fun createShareFolder(): File {
        check(shareFolder.mkdirs() || shareFolder.isDirectory)
        val cutoff = System.currentTimeMillis() - SHARE_RETENTION_MS
        shareFolder.listFiles()?.filter {
            it.lastModified() < cutoff
        }?.forEach { it.deleteRecursively() }
        val folder = File(shareFolder, UUID.randomUUID().toString())
        check(folder.mkdir())
        return folder
    }

    suspend fun prepareShare(profile: SavedPointer): Uri = withContext(Dispatchers.IO) {
        val folder = createShareFolder()
        var completed = false
        try {
            val file = File(folder, ProfileFiles.filename(profile))
            file.writeBytes(ProfileFiles.encode(profile, images))
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.profiles", file)
            completed = true
            uri
        } finally {
            if (!completed) folder.deleteRecursively()
        }
    }

    suspend fun prepareImageShare(design: PointerDesign): Uri = withContext(Dispatchers.IO) {
        val folder = createShareFolder()
        var completed = false
        try {
            val file = File(folder, "Pointify.png")
            file.outputStream().use { writeImage(design, it) }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.profiles", file)
            completed = true
            uri
        } finally {
            if (!completed) folder.deleteRecursively()
        }
    }

    fun snapshotForImageExport(design: PointerDesign): String = store.encodeDraftSnapshot(design)

    suspend fun exportImage(snapshot: String, destination: Uri) = withContext(Dispatchers.IO) {
        val design = store.decodeDraftSnapshot(snapshot)
        requireNotNull(app.contentResolver.openOutputStream(destination)).use {
            writeImage(design, it)
        }
    }

    private fun writeImage(design: PointerDesign, output: OutputStream) {
        val source = images.get(design.imageId)
        try {
            val density = PointerLimits.MAX_BITMAP_PX.toFloat() / design.validated().sizeDp
            val rendered = PointerRenderer.render(design, density, source)
            try {
                check(rendered.bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output))
            } finally {
                rendered.bitmap.recycle()
            }
        } finally {
            source?.recycle()
        }
    }

    suspend fun clearAll(): Boolean = withContext(Dispatchers.IO) {
        val local = images.clearAll()
        val shared = shareFolder.deleteRecursively()
        local && shared
    }

    companion object {
        private const val PNG_QUALITY = 100
        private const val SHARE_RETENTION_MS = 86_400_000L
    }
}

internal fun uniqueImportedDesignName(rawName: String, existing: Set<String>): String {
    val name = validateProfileName(rawName)
    if (name !in existing) return name
    return generateSequence(2) { it + 1 }.map { number ->
        val suffix = " ($number)"
        // Kotlin take() counts UTF-16 code units; do not split an emoji.
        val prefix = name.take(PointerLimits.MAX_NAME_LENGTH - suffix.length).trimEnd()
        validateProfileName(prefix.dropLastWhile { Character.isHighSurrogate(it) } + suffix)
    }.first { it !in existing }
}
