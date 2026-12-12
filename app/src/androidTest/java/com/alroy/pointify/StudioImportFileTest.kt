package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioImportFileTest {
    @Test
    fun importsByBytesAndKeepsStaticImagesLocalToTheDraft() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val images = LocalImages(context)
        val operations = StudioFileOperations(context, store, images)
        val initialIds = store.states.first().saved.map { it.id }.toSet()
        val input = File.createTempFile("import-cursor", ".pointify", context.cacheDir)
        val uri = Uri.fromFile(input)
        val profileName = "Test " + UUID.randomUUID().toString().take(8)
        var imageId: String? = null
        try {
            val png = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try {
                png.setPixel(1, 1, Color.RED)
                input.outputStream().use { check(png.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                png.recycle()
            }
            val image = operations.importer.importFile(uri) as StudioImportResult.Image
            imageId = image.id
            assertTrue(images.contains(image.id))
            assertEquals(initialIds, store.states.first().saved.map { it.id }.toSet())

            input.writeBytes(input.readBytes().take(8).toByteArray())
            val malformed = runCatching { operations.importer.importFile(uri) }.exceptionOrNull()
            assertTrue(malformed is StudioStaticImageImportFailure)
            assertTrue(images.contains(image.id))
            assertEquals(initialIds, store.states.first().saved.map { it.id }.toSet())

            input.writeBytes(
                ProfileFiles.encode(SavedPointer("tmp", profileName, PointerDesign()), images)
            )
            assertEquals(StudioImportResult.Profile, operations.importer.importFile(uri))
            val saved = store.states.first().saved.single { it.name == profileName }

            input.writeText("GIF89a")
            assertEquals(StudioImportResult.GifNotSupported, operations.importer.importFile(uri))
            assertEquals(initialIds + saved.id, store.states.first().saved.map { it.id }.toSet())
        } finally {
            imageId?.let(images::remove)
            store.change { state ->
                state.copy(
                    saved = state.saved.filterNot {
                        it.name ==
                            profileName
                    }
                )
            }
            input.delete()
        }
        Unit
    }
}
