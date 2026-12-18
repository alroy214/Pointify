package com.alroy.pointify

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateCursorBackupEnvelopeTest {
    @Test
    fun preservesOriginalBackupByteForByteAcrossProfileUpdates() {
        val original = ByteArray(256) { it.toByte() }
        val encoded = PrivateCursorBackupEnvelope.encode(original, byteArrayOf(2, 3))
        val read = checkNotNull(PrivateCursorBackupEnvelope.decode(encoded))
        val updated = PrivateCursorBackupEnvelope.encode(read.legacy, byteArrayOf(4))
        val restored = checkNotNull(PrivateCursorBackupEnvelope.decode(updated))
        assertArrayEquals(original, restored.legacy)
        assertArrayEquals(byteArrayOf(4), restored.profiles)
    }

    @Test
    fun rejectsUnknownFormatAndMalformedLengths() {
        val valid = PrivateCursorBackupEnvelope.encode(byteArrayOf(1), byteArrayOf(2, 3))
        assertNull(PrivateCursorBackupEnvelope.decode(byteArrayOf(1)))
        assertNull(PrivateCursorBackupEnvelope.decode(valid.copyOf(valid.size - 1)))
        assertNull(PrivateCursorBackupEnvelope.decode(valid + byteArrayOf(0)))
        ByteBuffer.wrap(valid).putInt(Int.SIZE_BYTES, Int.MAX_VALUE)
        assertNull(PrivateCursorBackupEnvelope.decode(valid))
    }

    @Test(expected = IllegalArgumentException::class)
    fun migrationOverLimitFailsRatherThanTruncatingTheOriginalBackup() {
        PrivateCursorBackupEnvelope.encode(ByteArray(MAX_CLOUD_BACKUP_BYTES), byteArrayOf(1))
    }
}
