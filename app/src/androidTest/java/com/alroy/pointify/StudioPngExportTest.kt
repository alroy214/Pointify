package com.alroy.pointify

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.StudioStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioPngExportTest {
    @Test
    fun exportsToChosenDestinationWithTransparentCornersAndOriginalDraftColor() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = pngExportContract().createIntent(context, "Pointify.png")
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("image/png", intent.type)
        assertEquals("Pointify.png", intent.getStringExtra(Intent.EXTRA_TITLE))

        val files = StudioFileOperations(context, StudioStore(context), LocalImages(context))
        val snapshot = files.snapshotForImageExport(
            PointerDesign(shape = Shape.Dot, fill = Color.BLUE, strokeDp = 0f)
        )
        val destination = File.createTempFile("chosen-cursor", ".png", context.cacheDir)
        try {
            files.exportImage(snapshot, Uri.fromFile(destination))
            val bitmap = requireNotNull(BitmapFactory.decodeFile(destination.absolutePath))
            try {
                assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
                assertEquals(Color.BLUE, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            } finally {
                bitmap.recycle()
            }
        } finally {
            destination.delete()
        }
    }
}
