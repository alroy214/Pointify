package com.alroy.pointify.community.firebase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBackupErasureSchemaTest {
    @Test
    fun bothSupportedSchemasRemainErasable() {
        assertTrue(isErasablePrivateBackupSchema("1"))
        assertTrue(isErasablePrivateBackupSchema("2"))
    }

    @Test
    fun malformedAndUnknownSchemasRemainUnsupported() {
        listOf("", "0", "3", "02", "2.0").forEach {
            assertFalse(isErasablePrivateBackupSchema(it))
        }
    }
}
