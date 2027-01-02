package com.alroy.pointify.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

internal fun DataOutputStream.writeRecipe(recipe: RetainedExpertRecipe?, version: Int) {
    writeBoolean(recipe != null)
    if (recipe != null) {
        writeUTF(recipe.rasterSha256)
        writeLong(recipe.seed)
        recipe.tokens.forEach(::writeLong)
        if (version >= StudioBackups.VERSION) writeUTF(recipe.originalRasterSha256)
    }
}

internal fun DataInputStream.readRecipe(imageId: String?, version: Int): RetainedExpertRecipe? =
    when (readUnsignedByte()) {
        0 -> null
        1 -> readRecipeBody(requireNotNull(imageId), version)
        else -> error("Invalid Expert recipe flag")
    }

private fun DataInputStream.readRecipeBody(imageId: String, version: Int): RetainedExpertRecipe {
    val rasterSha256 = readUTF()
    val seed = readLong()
    val tokens = List(RETAINED_EXPERT_TOKEN_COUNT) { readLong() }
    val original = if (version >= StudioBackups.VERSION) readUTF() else rasterSha256
    return RetainedExpertRecipe(imageId, rasterSha256, seed, tokens, original)
}

internal fun List<SavedPointer>.recipeRecordsByImage(): Map<String, List<RetainedExpertRecipe>> =
    mapNotNull { it.design.expertRecipe }.groupBy { it.imageId }

internal fun RetainedExpertRecipe.matchesArchiveRaster(bytes: ByteArray): Boolean =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) } == rasterSha256
