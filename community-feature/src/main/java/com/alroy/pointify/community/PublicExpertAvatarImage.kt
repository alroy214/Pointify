package com.alroy.pointify.community

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.security.MessageDigest

/** Transient verified public media: never serialized to local/profile storage. */
class PublicExpertAvatarImage(encoded: ByteArray) {
    private val bytes = encoded.copyOf()
    val digest: String

    init {
        require(bytes.size in 1..262_144)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType == "image/png" && bounds.outWidth in 1..128 && bounds.outHeight in 1..128)
        digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun bitmap(): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    override fun equals(other: Any?): Boolean = other is PublicExpertAvatarImage && digest == other.digest
    override fun hashCode(): Int = digest.hashCode()
}

data class PublicExpertAvatarReview(
    val source: String,
    val locator: String,
    val image: PublicExpertAvatarImage,
)
