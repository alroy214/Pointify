package com.alroy.pointify.core

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.designer.rehydrateSavedExpertPublication
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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

    @Test fun exactExpertRecipeSurvivesPortableV3AndKeepsLegacyFingerprints() {
        val source = syntheticExpertImage()
        var restoredImage: String? = null
        try {
            val recipe = syntheticRecipe(source)
            val original = SavedPointer(
                "local-id",
                "Expert",
                PointerDesign(imageId = source, expertRecipe = recipe)
            )
            val encoded = ProfileFiles.encode(original, images)
            val metadata = JSONObject(encoded.toString(Charsets.UTF_8))
            assertEquals(3, metadata.getInt("version"))
            assertFalse(metadata.has("imageId"))
            val restored = ProfileFiles.decode(encoded, images)
            restoredImage = restored.design.imageId
            assertEquals(
                recipe.copy(imageId = requireNotNull(restoredImage)),
                restored.design.expertRecipe
            )
            val candidate = requireNotNull(rehydrateSavedExpertPublication(restored, images))
            assertEquals(restored, candidate.candidate.savedSource)
            assertEquals(recipe.tokens, candidate.candidate.recipe.tokens().toList())
            val legacy = ProfileFiles.encode(original, images, includeExpertRecipe = false)
            assertEquals(1, JSONObject(legacy.toString(Charsets.UTF_8)).getInt("version"))
            assertFalse(JSONObject(legacy.toString(Charsets.UTF_8)).has("expertSeed"))
        } finally {
            images.remove(source)
            restoredImage?.let(images::remove)
        }
    }

    @Test fun studioSnapshotRetainsOnlyExactTypedRecipeMetadata() {
        val source = syntheticExpertImage()
        try {
            val recipe = syntheticRecipe(source)
            val design = PointerDesign(imageId = source, expertRecipe = recipe)
            val store = StudioStore(InstrumentationRegistry.getInstrumentation().targetContext)
            val snapshot = store.encodeDraftSnapshot(design)
            assertEquals(design, store.decodeDraftSnapshot(snapshot))
            val corrupt = JSONObject(snapshot)
            corrupt.getJSONObject("expertRecipe").getJSONArray("tokens").put(0, 3.5)
            val rejected = store.decodeDraftSnapshot(corrupt.toString())
            assertNull(rejected.expertRecipe)
            assertEquals(source, rejected.imageId)
        } finally {
            images.remove(source)
        }
    }

    @Test fun losslessPngSanitationPreservesOriginalRecipeButNotChangedPixels() {
        val source = syntheticExpertImage()
        val archived = pngWithText(images.exportBytes(source))
        val originalSha = rasterDigest(archived)
        val recipe = syntheticRecipe(source).copy(
            rasterSha256 = originalSha,
            originalRasterSha256 = originalSha
        )
        val restored = images.importUserBytes(archived)
        val changed = syntheticExpertImage(0xffabcdef.toInt())
        try {
            val rebound = images.rebindExpertRecipe(recipe, archived, restored)
            assertEquals(recipe.originalRasterSha256, rebound.originalRasterSha256)
            assertEquals(recipe.tokens, rebound.tokens)
            assertNotEquals(recipe.rasterSha256, rebound.rasterSha256)
            assertTrue(rebound.matchesArchiveRaster(images.exportBytes(restored)))
            assertTrue(
                runCatching { images.rebindExpertRecipe(recipe, archived, changed) }.isFailure
            )
        } finally {
            listOf(source, restored, changed).forEach(images::remove)
        }
    }

    private fun pngWithText(bytes: ByteArray): ByteArray {
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val payload = "Fixture\u0000removed on normalization".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }
        val chunk = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(payload.size)
                data.write(type)
                data.write(payload)
                data.writeInt(crc.value.toInt())
            }
        }.toByteArray()
        val iend = bytes.size - 12
        return bytes.copyOfRange(0, iend) + chunk + bytes.copyOfRange(iend, bytes.size)
    }

    private fun syntheticExpertImage(color: Int = 0xff123456.toInt()): String {
        val bitmap = Bitmap.createBitmap(18, 18, Bitmap.Config.ARGB_8888)
        for (x in 7..10) for (y in 7..10) bitmap.setPixel(x, y, color)
        val bytes = ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
        }.toByteArray()
        return images.saveGeneratedBytes(bytes)
    }

    private fun syntheticRecipe(imageId: String): RetainedExpertRecipe {
        val digest = rasterDigest(images.exportBytes(imageId))
        return RetainedExpertRecipe(imageId, digest, 19L, listOf(3L) + List(11) { 0L })
    }

    private fun rasterDigest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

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
