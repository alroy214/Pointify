package com.alroy.pointify

import java.nio.ByteBuffer

/**
 * Candidate payload for a schema-2 document. The entire original schema-1 backup is kept intact
 * so migration cannot accidentally discard fields the profiles feature does not own.
 * Never pass the encoded result to the schema-1 save path.
 */
internal object PrivateCursorBackupEnvelope {
    private const val MAGIC = 0x50464232
    private const val HEADER_BYTES = Int.SIZE_BYTES * 3

    fun encode(legacy: ByteArray, profiles: ByteArray): ByteArray {
        require(legacy.isNotEmpty() && profiles.isNotEmpty())
        val size = HEADER_BYTES.toLong() + legacy.size + profiles.size
        require(size <= MAX_CLOUD_BACKUP_BYTES)
        return ByteBuffer.allocate(size.toInt())
            .putInt(MAGIC)
            .putInt(legacy.size)
            .putInt(profiles.size)
            .put(legacy)
            .put(profiles)
            .array()
    }

    fun decode(bytes: ByteArray): Parts? {
        val input = ByteBuffer.wrap(bytes).takeIf {
            bytes.size in HEADER_BYTES..MAX_CLOUD_BACKUP_BYTES && it.int == MAGIC
        } ?: return null
        return readParts(input)
    }

    private fun readParts(input: ByteBuffer): Parts? {
        val legacySize = input.int
        val profilesSize = input.int
        if (legacySize <= 0 || profilesSize <= 0 ||
            legacySize.toLong() + profilesSize != input.remaining().toLong()
        ) {
            return null
        }
        return Parts(
            ByteArray(legacySize).also { input.get(it) },
            ByteArray(profilesSize).also { input.get(it) }
        )
    }

    data class Parts(val legacy: ByteArray, val profiles: ByteArray)
}
