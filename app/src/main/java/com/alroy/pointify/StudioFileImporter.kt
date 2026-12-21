package com.alroy.pointify

import android.content.Context
import android.net.Uri
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.importUserBytes
import com.alroy.pointify.engine.CursorGif
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class StudioStaticImageImportFailure(cause: Exception) : IOException(cause)
internal class StudioGifImportFailure(cause: Exception) : IOException(cause)

internal class StudioFileImporter(
    private val app: Context,
    private val store: StudioStore,
    private val images: LocalImages,
    private val namedSave: CaptureNamedCursorSave = { null }
) {
    suspend fun importImage(uri: Uri): String = importImageWith { images.import(uri) }

    suspend fun importFile(uri: Uri): StudioImportResult {
        val sync = namedSave()
        val input = withContext(Dispatchers.IO) {
            app.contentResolver.openInputStream(uri)?.use { it.readStudioImportInput() }
                ?: throw IOException("File unavailable")
        }
        return when (input.kind) {
            StudioImportKind.Image -> importStaticFile(input.bytes)
            StudioImportKind.Gif -> importGif(input.bytes)
            StudioImportKind.Profile -> {
                importDesign(input.bytes, sync)
                StudioImportResult.Profile
            }
        }
    }

    suspend fun importPointifyProfile(uri: Uri, sync: (suspend (SavedPointer) -> Unit)?) {
        require(uri.scheme == "content")
        val input = withContext(Dispatchers.IO) {
            app.contentResolver.openInputStream(uri)?.use { it.readStudioImportInput() }
                ?: throw IOException("File unavailable")
        }
        if (input.kind != StudioImportKind.Profile) throw IOException("Not a Pointify profile")
        importDesign(input.bytes, sync)
    }

    private suspend fun importGif(bytes: ByteArray): StudioImportResult.Gif =
        withContext(Dispatchers.Default) {
            try {
                StudioImportResult.Gif(CursorGif.decode(bytes.inputStream()))
            } catch (error: IllegalArgumentException) {
                throw StudioGifImportFailure(error)
            } catch (error: IllegalStateException) {
                throw StudioGifImportFailure(error)
            }
        }

    private suspend fun importStaticFile(bytes: ByteArray): StudioImportResult.Image = try {
        StudioImportResult.Image(importImageWith { images.importUserBytes(bytes) })
    } catch (error: IOException) {
        throw StudioStaticImageImportFailure(error)
    } catch (error: IllegalArgumentException) {
        throw StudioStaticImageImportFailure(error)
    }

    private suspend fun importImageWith(read: () -> String): String {
        var importedId: String? = null
        var completed = false
        try {
            withContext(Dispatchers.IO) { importedId = read() }
            val id = requireNotNull(importedId)
            completed = true
            return id
        } finally {
            if (!completed) {
                withContext(NonCancellable + Dispatchers.IO) { importedId?.let(images::remove) }
            }
        }
    }

    private suspend fun importDesign(bytes: ByteArray, sync: (suspend (SavedPointer) -> Unit)?) {
        var imported: SavedPointer? = null
        var committed = false
        try {
            withContext(Dispatchers.IO) { imported = ProfileFiles.decode(bytes, images) }
            val profile = requireNotNull(imported)
            coroutineContext.ensureActive()
            var saved = profile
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
                    saved = profile.copy(name = name)
                    current.copy(saved = current.saved + saved)
                }
                committed = true
            }
            sync?.invoke(saved)
        } finally {
            if (!committed) {
                withContext(NonCancellable + Dispatchers.IO) {
                    imported?.design?.imageId?.let(images::remove)
                }
            }
        }
    }
}
