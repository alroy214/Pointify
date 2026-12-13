package com.alroy.pointify.preview.keystore

import com.android.keyattestation.verifier.AttestationApplicationId
import com.android.keyattestation.verifier.AttestationApplicationIdConstraint
import com.android.keyattestation.verifier.AttestationPackageInfo
import com.android.keyattestation.verifier.GoogleTrustAnchors
import com.android.keyattestation.verifier.KeyDescription
import com.android.keyattestation.verifier.SecurityLevel
import com.android.keyattestation.verifier.VerificationResult
import com.android.keyattestation.verifier.VerifiedBootState
import com.android.keyattestation.verifier.Verifier
import com.android.keyattestation.verifier.challengecheckers.ChallengeMatcher
import com.android.keyattestation.verifier.constraintConfig
import com.android.keyattestation.verifier.provider.KeyAttestationCertPath
import com.google.protobuf.ByteString
import java.math.BigInteger
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant

private const val PACKAGE = "com.alroy.pointify.preview"
private const val PROJECT = "pointify-community-preview"
private val CERT = Regex("[a-f0-9]{64}")
private val SERIAL = Regex("[a-f0-9]{1,128}")

/** Inject only data from a separately authenticated/fresh Google certificate status retrieval. */
data class GoogleStatusSnapshot(val fetched: Instant, val revokedOrSuspendedSerials: Set<String>)

/** Maps to #188 VerifiedAppAttestation, not to a Firebase identity or a visibility ticket. */
data class VerifiedKeystoreEvidence(
    val project: String,
    val packageName: String,
    val certSha256: String,
    val nonce: String,
    val expiresAt: Long,
)

/** Unmounted candidate. The only runtime trust source here is the official Google roots. */
fun previewKeystoreCandidate(
    signingSha256: String,
    approvedVersion: Long,
    googleStatus: () -> GoogleStatusSnapshot?,
    now: () -> Instant,
): PreviewKeystoreCandidate = PreviewKeystoreCandidate(signingSha256, approvedVersion, googleStatus, now, GoogleTrustAnchors)

class PreviewKeystoreCandidate internal constructor(
    private val signingSha256: String,
    private val approvedVersion: Long,
    private val googleStatus: () -> GoogleStatusSnapshot?,
    private val now: () -> Instant,
    private val roots: () -> Set<TrustAnchor>,
) {
    fun verify(chain: List<X509Certificate>, signature: ByteArray, challenge: String): VerifiedKeystoreEvidence? {
        // Production wire parsing and #188 ingress are deliberately not mounted.
        return try {
            val instant = now()
            val status = googleStatus() ?: return null
            val age = Duration.between(status.fetched, instant)
            val revoked = status.revokedOrSuspendedSerials.toSet()
            if (!CERT.matches(signingSha256) || approvedVersion < 1 || age.isNegative ||
                age >= Duration.ofHours(24) || !revoked.all(SERIAL::matches) ||
                chain.size !in 3..6 || chain.any { it.encoded.size !in 1..4096 }
            ) return null
            KeystorePossession.signedMessage(challenge) // length and character set; no bearer/UID in evidence
            val expected = AttestationApplicationId(
                setOf(AttestationPackageInfo(PACKAGE, BigInteger.valueOf(approvedVersion))),
                setOf(ByteString.copyFrom(signingSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray())),
            )
            if (chain.any { it.serialNumber.toString(16) in revoked }) return null
            val activeRoots = roots().filter {
                val cert = it.trustedCert
                cert != null && cert.serialNumber.toString(16) !in revoked
            }.toSet()
            if (activeRoots.isEmpty()) return null
            val verifier = Verifier(
                { activeRoots }, { revoked }, { instant }, expected,
                constraintConfig { attestationApplicationId { AttestationApplicationIdConstraint.STRICT } },
            )
            val verified = verifier.verify(chain, ChallengeMatcher(ByteString.copyFromUtf8(challenge)))
                as? VerificationResult.Success ?: return null
            if (verified.securityLevel !in setOf(SecurityLevel.TRUSTED_ENVIRONMENT, SecurityLevel.STRONG_BOX) ||
                verified.verifiedBootState != VerifiedBootState.VERIFIED || !verified.deviceLocked
            ) return null
            val keyCertificate = KeyAttestationCertPath(chain).leafCert()
            if (keyCertificate.publicKey != verified.publicKey) return null
            val claims = KeyDescription.parseFrom(keyCertificate) ?: return null
            // The library's expected-package constraint permits acceptable subsets/minimum versions.
            // Pointify deliberately requires an exact singleton package/version and signing certificate.
            val keys = claims.hardwareEnforced
            if (claims.softwareEnforced.attestationApplicationId != expected || !claims.uniqueId.isEmpty ||
                keys.purposes != setOf(BigInteger.valueOf(2)) || keys.digests != setOf(BigInteger.valueOf(4)) ||
                !KeystorePossession.verifies(verified.publicKey, challenge, signature)
            ) return null
            val end = minOf(instant.plusSeconds(30), status.fetched.plus(Duration.ofHours(24)), keyCertificate.notAfter.toInstant())
            if (end.epochSecond <= instant.epochSecond) return null
            VerifiedKeystoreEvidence(PROJECT, PACKAGE, signingSha256, challenge, end.epochSecond)
        } catch (_: Exception) {
            null
        }
    }
}
