package com.alroy.pointify.community.firebase

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SparkPresetBytesTest {
    @Test fun acceptsOnlyExactCanonicalEncodingAndBoundedLength() {
        assertArrayEquals(byteArrayOf(1, 2, 3), safeSparkPresetBase64("AQID"))
        assertArrayEquals(byteArrayOf(77), safeSparkPresetBase64("TQ=="))
        val max = ByteArray(12_288)
        assertArrayEquals(max, safeSparkPresetBase64(Base64.getEncoder().encodeToString(max)))
        for (bad in listOf("", "TQ", "TR==", "TQ= ", "TQ==\n", "_w==", "A===", "AAAA" + "A".repeat(16_384))) {
            assertThrows(IllegalArgumentException::class.java) { safeSparkPresetBase64(bad) }
        }
    }
}
