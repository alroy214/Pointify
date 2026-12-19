package com.alroy.pointify.core

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileFilesTest {
    private val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun vectorRoundTripCreatesIndependentIdentity() {
        val original =
            SavedPointer(
                "local-id",
                "My pointer",
                PointerDesign().withShape(Shape.ModernDex).copy(sizeDp = 44f, opacity = .25f)
            )
        val restored = ProfileFiles.decode(ProfileFiles.encode(original, images), images)
        assertNotEquals(original.id, restored.id)
        assertEquals(original.name, restored.name)
        assertEquals(original.design, restored.design)
    }

    @Test fun customScalingRoundTripsInVersionTwo() {
        val original = SavedPointer(
            "id",
            "Scaled",
            PointerDesign(defaultScale = 1.25f, externalScaleOverride = .75f)
        )
        val bytes = ProfileFiles.encode(original, images)
        assertEquals(2, JSONObject(bytes.toString(Charsets.UTF_8)).getInt("version"))
        assertEquals(original.design, ProfileFiles.decode(bytes, images).design)
        val inherited = original.copy(design = original.design.copy(externalScaleOverride = null))
        val inheritedBytes = ProfileFiles.encode(inherited, images)
        assertEquals(inherited.design, ProfileFiles.decode(inheritedBytes, images).design)
    }

    @Test fun imageRoundTripEmbedsImageNotLocalId() {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff123456.toInt())
        val bytes = ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
        }.toByteArray()
        val id = images.importBytes(bytes)
        var imported: String? = null
        try {
            val profile = SavedPointer("original", "Image", PointerDesign(imageId = id))
            val encoded = ProfileFiles.encode(profile, images)
            assertFalse(encoded.toString(Charsets.UTF_8).contains(id))
            val result = ProfileFiles.decode(encoded, images)
            imported = result.design.imageId
            assertNotEquals(id, imported)
            val loaded = images.get(imported)!!
            try {
                assertEquals(0xff123456.toInt(), loaded.getPixel(0, 0))
            } finally {
                loaded.recycle()
            }
            assertEquals(profile.design.copy(imageId = imported), result.design)
        } finally {
            images.remove(id)
            imported?.let { images.remove(it) }
        }
    }

    @Test fun expertGalleryDownloadImportsWithItsPublishedHotspotAndImage() {
        val fixture = InstrumentationRegistry.getInstrumentation().context.assets
            .open("qa/expert-gallery-cursor.pointify").use { it.readBytes() }
        val restored = ProfileFiles.decode(fixture, images)
        val image = requireNotNull(restored.design.imageId)
        try {
            assertEquals("Community cursor", restored.name)
            assertEquals(.25f, restored.design.hotspotX, 0f)
            assertEquals(.25f, restored.design.hotspotY, 0f)
            assertEquals(PointerLimits.DEFAULT_DISPLAY_SCALE, restored.design.defaultScale, 0f)
            val bitmap = requireNotNull(images.get(image))
            try {
                assertEquals(0xffff0000.toInt(), bitmap.getPixel(0, 0))
            } finally {
                bitmap.recycle()
            }
        } finally {
            images.remove(image)
        }
    }

    @Test fun rejectsInvalidVersionAndOutOfRangeSize() {
        val data = ProfileFiles.encode(SavedPointer("id", "Pointer", PointerDesign()), images)
        for (invalid in listOf(
            JSONObject(data.toString(Charsets.UTF_8)).put("version", 2),
            JSONObject(data.toString(Charsets.UTF_8)).put("size", 1000)
        )) {
            assertTrue(
                runCatching {
                    ProfileFiles.decode(invalid.toString().toByteArray(), images)
                }.isFailure
            )
        }
    }
}
