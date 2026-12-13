package com.alroy.pointify.preview.keystore

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

/** Unmounted ingress adapter. The nonce must come from the authenticated #188 attempt record. */
internal class KeystoreEnvelopeVerifier(private val verifier: PreviewKeystoreCandidate) {
    fun verify(encoded: String, issuedChallenge: String): VerifiedKeystoreEvidence? {
        if (encoded.length !in 1..8192 || !CREDENTIAL.matches(encoded)) return null
        return try {
            val bytes = Base64.getUrlDecoder().decode(encoded)
            if (bytes.size > 6144 || Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != encoded) {
                return null
            }
            val certificates = CertificateFactory.getInstance("X.509")
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                if (data.readUnsignedByte() != 1) return null
                val count = data.readUnsignedByte()
                if (count !in 3..6) return null
                val chain = List(count) {
                    val der = data.boundedPart(1, 4096) ?: return null
                    val source = ByteArrayInputStream(der)
                    val cert = certificates.generateCertificate(source) as? X509Certificate ?: return null
                    if (source.available() != 0 || !cert.encoded.contentEquals(der)) return null
                    cert
                }
                val signature = data.boundedPart(8, 72) ?: return null
                if (data.read() != -1) return null
                verifier.verify(chain, signature, issuedChallenge)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun DataInputStream.boundedPart(min: Int, max: Int): ByteArray? {
        val length = readUnsignedShort()
        if (length !in min..max || length > available()) return null
        return ByteArray(length).also { readFully(it) }
    }

    private companion object {
        val CREDENTIAL = Regex("[A-Za-z0-9_-]+")
    }
}
