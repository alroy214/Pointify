package com.alroy.pointify.preview.keystore

import java.time.Instant

/** Production factory surface: no app-controlled policy or injectable certificate roots on this API. */
object GoogleOnlyVisibilityAttestation {
    @JvmStatic
    fun verify(
        evidence: String,
        expectedNonce: String,
        approvedCertSha256: String,
        approvedVersion: Long,
        nowEpoch: Long,
        snapshotEpoch: Long,
        serials: Array<String>,
    ): VerifiedKeystoreEvidence? {
        if (snapshotEpoch <= 0 || snapshotEpoch > nowEpoch || nowEpoch - snapshotEpoch >= 3600 ||
            serials.size > 50000
        ) return null
        return try {
            val now = Instant.ofEpochSecond(nowEpoch)
            val snapshot = GoogleStatusSnapshot(Instant.ofEpochSecond(snapshotEpoch), serials.toSet())
            val provider = previewKeystoreCandidate(approvedCertSha256, approvedVersion, { snapshot }, { now })
            KeystoreEnvelopeVerifier(provider).verify(evidence, expectedNonce)
        } catch (_: Exception) {
            null
        }
    }
}
