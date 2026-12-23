package com.alroy.pointify.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.security.MessageDigest

/** Keep the original recipe if sanitizing a restored PNG changed only its byte encoding. */
internal fun LocalImages.rebindExpertRecipe(
    recipe: RetainedExpertRecipe,
    archived: ByteArray,
    restoredImageId: String
): RetainedExpertRecipe {
    require(recipe.matchesArchiveRaster(archived))
    val restored = exportBytes(restoredImageId)
    require(archived.contentEquals(restored) || equivalentRecipePixels(archived, restored)) {
        "Restored Expert image differs from its original raster"
    }
    val localDigest = MessageDigest.getInstance("SHA-256").digest(restored)
        .joinToString("") { "%02x".format(it) }
    return recipe.copy(imageId = restoredImageId, rasterSha256 = localDigest)
}

private data class RecipePixels(val width: Int, val height: Int, val colors: IntArray)

private fun equivalentRecipePixels(first: ByteArray, second: ByteArray): Boolean {
    val expected = recipePixels(first)
    val actual = recipePixels(second)
    return expected.width == actual.width && expected.height == actual.height &&
        expected.colors.contentEquals(actual.colors)
}

private fun recipePixels(bytes: ByteArray): RecipePixels {
    require(bytes.size in 1..MAX_POINTER_IMAGE_BYTES)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(
        bounds.outMimeType == "image/png" &&
            bounds.outWidth in 1..PointerLimits.NORMALIZED_IMAGE_DIMENSION &&
            bounds.outHeight in 1..PointerLimits.NORMALIZED_IMAGE_DIMENSION
    )
    val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    return try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        RecipePixels(bitmap.width, bitmap.height, pixels)
    } finally {
        bitmap.recycle()
    }
}
