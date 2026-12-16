package com.alroy.pointify.community

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A private image, deliberately not a field of the public profile or avatar model. */
class LocalExpertAvatar private constructor(private val encoded: ByteArray) {
    internal fun bytes(): ByteArray = encoded.copyOf()

    internal fun bitmap(): Bitmap? = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)

    companion object {
        private const val MAX_SIDE = 128
        internal const val MAX_BYTES = 262_144

        internal fun fromMedia(media: CommunityExpertMedia): LocalExpertAvatar? {
            if (media.mime != "image/png" || media.frameCount != 1) return null
            return decode(media.bytesCopy(), media.canvasWidth, media.canvasHeight)
        }

        internal fun decode(
            bytes: ByteArray,
            expectedWidth: Int? = null,
            expectedHeight: Int? = null
        ): LocalExpertAvatar? {
            if (bytes.size !in 1..MAX_BYTES) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outMimeType != "image/png" ||
                bounds.outWidth !in 1..MAX_SIDE || bounds.outHeight !in 1..MAX_SIDE ||
                expectedWidth?.let { it != bounds.outWidth } == true ||
                expectedHeight?.let { it != bounds.outHeight } == true
            ) {
                return null
            }
            return LocalExpertAvatar(bytes.copyOf())
        }
    }
}

/** One small account-scoped app-private image, excluded from Android and Cloud backup. */
class LocalExpertAvatarStore(context: Context, accountId: String) {
    private val file = AtomicFile(
        File(
            context.noBackupFilesDir,
            "pointify-avatar-" + MessageDigest.getInstance("SHA-256")
                .digest(accountId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        )
    )

    suspend fun read(): LocalExpertAvatar? = withContext(Dispatchers.IO) {
        try {
            file.openRead().use { input ->
                val buffer = ByteArray(LocalExpertAvatar.MAX_BYTES + 1)
                var used = 0
                while (used < buffer.size) {
                    val count = input.read(buffer, used, buffer.size - used)
                    if (count <= 0) break
                    used += count
                }
                LocalExpertAvatar.decode(buffer.copyOf(used))
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    suspend fun write(avatar: LocalExpertAvatar?) = withContext(Dispatchers.IO) {
        if (avatar == null) {
            file.delete()
        } else {
            val output = file.startWrite()
            try {
                output.write(avatar.bytes())
                file.finishWrite(output)
            } catch (error: IOException) {
                file.failWrite(output)
                throw error
            }
        }
    }
}
