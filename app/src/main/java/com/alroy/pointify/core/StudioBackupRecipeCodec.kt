package com.alroy.pointify.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

internal fun DataOutputStream.writeRecipe(recipe: RetainedExpertRecipe?) {
    writeBoolean(recipe != null)
    if (recipe != null) {
        writeUTF(recipe.rasterSha256)
        writeLong(recipe.seed)
        recipe.tokens.forEach(::writeLong)
    }
}

internal fun DataInputStream.readRecipe(imageId: String?): RetainedExpertRecipe? {
    return when (readUnsignedByte()) {
        0 -> null
        1 -> RetainedExpertRecipe(
            requireNotNull(imageId),
            readUTF(),
            readLong(),
            List(RETAINED_EXPERT_TOKEN_COUNT) { readLong() }
        )
        else -> error("Invalid Expert recipe flag")
    }
}

internal fun List<SavedPointer>.recipeRecordsByImage(): Map<String, List<RetainedExpertRecipe>> =
    mapNotNull { it.design.expertRecipe }.groupBy { it.imageId }

internal fun RetainedExpertRecipe.matchesArchiveRaster(bytes: ByteArray): Boolean =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) } == rasterSha256
