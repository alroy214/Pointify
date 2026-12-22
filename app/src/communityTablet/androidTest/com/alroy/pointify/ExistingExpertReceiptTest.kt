package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Color
import com.alroy.pointify.community.firebase.ExpertRecipeJob
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ExistingExpertReceiptTest {
    private val published = ExpertRecipeJob("job", "published", "public")

    @Test
    fun sameArtworkAndPinnedJobRecoverItsReceipt() = runBlocking {
        val png = exactExpertPng(Color.RED)
        val receipt = readPreviouslyPublishedExpert(
            published,
            png,
            readPng = { id ->
                assertEquals("public", id)
                png
            },
            readState = { published }
        )
        assertNotNull(receipt)
        assertEquals("job", receipt?.jobId)
        assertEquals("public", receipt?.publicId)
        assertEquals(64, receipt?.digest?.length)
    }

    @Test
    fun differentArtworkOrAnUnpinnedRecordNeverAcquiresAReceipt() = runBlocking {
        val png = exactExpertPng(Color.RED)
        val mismatch = readPreviouslyPublishedExpert(
            published,
            png,
            readPng = { exactExpertPng(Color.BLUE) },
            readState = { error("A pixel mismatch must stop the readback") }
        )
        val moved = readPreviouslyPublishedExpert(
            published,
            png,
            readPng = { png },
            readState = { ExpertRecipeJob("next", "published", "other") }
        )
        assertNull(mismatch)
        assertNull(moved)
    }

    private fun exactExpertPng(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(18, 18, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
