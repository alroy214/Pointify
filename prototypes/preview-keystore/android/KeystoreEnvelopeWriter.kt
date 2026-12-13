package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

/** Used by the native acquisition prototype; Android API 26+ Base64. */
internal object KeystoreEnvelopeWriter {
    fun fitsBeforeSigning(chain: List<ByteArray>): Boolean =
        chain.size in 3..6 && chain.all { it.size in 1..4096 } &&
            2 + chain.sumOf { 2 + it.size } + 2 + 72 <= 6144

    fun encode(chain: List<ByteArray>, signature: ByteArray): String? {
        if (!fitsBeforeSigning(chain) || signature.size !in 8..72) return null
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { data ->
            data.writeByte(1)
            data.writeByte(chain.size)
            for (der in chain) {
                data.writeShort(der.size)
                data.write(der)
            }
            data.writeShort(signature.size)
            data.write(signature)
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer.toByteArray())
            .takeIf { it.length <= 8192 }
    }
}
