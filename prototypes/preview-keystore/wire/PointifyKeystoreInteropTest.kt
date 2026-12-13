package com.alroy.pointify.preview.keystore

import com.alroy.pointify.community.firebase.KeystoreEnvelopeWriter
import com.android.keyattestation.verifier.AttestationApplicationId
import com.android.keyattestation.verifier.AttestationPackageInfo
import com.android.keyattestation.verifier.AuthorizationList
import com.android.keyattestation.verifier.KeyDescription
import com.android.keyattestation.verifier.Origin
import com.android.keyattestation.verifier.RootOfTrust
import com.android.keyattestation.verifier.SecurityLevel
import com.android.keyattestation.verifier.VerifiedBootState
import com.android.keyattestation.verifier.testing.KeyAttestationCertFactory
import com.google.protobuf.ByteString
import java.math.BigInteger
import java.util.Base64
import java.security.Signature
import java.security.cert.TrustAnchor
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Test

class PointifyKeystoreInteropTest {
    private val challenge = "A".repeat(43)
    private val cert = "ab".repeat(32)
    private val fixture = KeyAttestationCertFactory()
    private val now = fixture.fakeCalendar.now()

    private fun claims(
        locked: Boolean = true,
        version: Long = 7,
        extraSigner: Boolean = false,
        state: VerifiedBootState = VerifiedBootState.VERIFIED,
    ): KeyDescription {
        val signatures = setOf(ByteString.copyFrom(ByteArray(32) { 0xab.toByte() })) +
            if (extraSigner) setOf(ByteString.copyFrom(ByteArray(32) { 1 })) else emptySet()
        val app = AttestationApplicationId(
            setOf(AttestationPackageInfo("com.alroy.pointify.preview", BigInteger.valueOf(version))),
            signatures,
        )
        return KeyDescription(
            BigInteger.valueOf(400), SecurityLevel.TRUSTED_ENVIRONMENT,
            BigInteger.valueOf(400), SecurityLevel.TRUSTED_ENVIRONMENT,
            ByteString.copyFromUtf8(challenge), ByteString.empty(),
            AuthorizationList(attestationApplicationId = app),
            AuthorizationList(
                purposes = setOf(BigInteger.valueOf(2)),
                algorithms = BigInteger.valueOf(3),
                keySize = BigInteger.valueOf(256),
                digests = setOf(BigInteger.valueOf(4)),
                ecCurve = BigInteger.ONE,
                origin = Origin.GENERATED,
                rootOfTrust = RootOfTrust(ByteString.copyFrom(ByteArray(32) { 4 }), locked, state),
            ),
        )
    }

    private fun chain(description: KeyDescription = claims()) = listOf(
        fixture.generateLeafCert(extension = description.asExtension()),
        fixture.factoryAttestation,
        fixture.factoryIntermediate,
        fixture.root,
    )

    private fun signature() = Signature.getInstance("SHA256withECDSA").run {
        initSign(fixture.leafKey.private)
        update(KeystorePossession.signedMessage(challenge))
        sign()
    }

    @Test
    fun signedNativeEnvelopePassesExactOfficialVerifierOnlyWithScopedClaims() {
        val policy = PreviewKeystoreCandidate(cert, 7, { GoogleStatusSnapshot(now, emptySet()) }, { now }) {
            setOf(TrustAnchor(fixture.root, null))
        }
        val receiver = KeystoreEnvelopeVerifier(policy)
        val sent = assertNotNull(KeystoreEnvelopeWriter.encode(chain().map { it.encoded }, signature()))
        val verdict = assertNotNull(receiver.verify(sent, challenge))
        check(verdict.packageName == "com.alroy.pointify.preview" && verdict.project == "pointify-community-preview")
        check(verdict.nonce == challenge && verdict.certSha256 == cert)
        assertNull(receiver.verify(sent, "B".repeat(43)))
        for (wrong in listOf(claims(locked = false), claims(version = 8), claims(extraSigner = true))) {
            val alternate = assertNotNull(KeystoreEnvelopeWriter.encode(chain(wrong).map { it.encoded }, signature()))
            assertNull(receiver.verify(alternate, challenge))
        }
        val googleOnly = previewKeystoreCandidate(cert, 7, { GoogleStatusSnapshot(now, emptySet()) }, { now })
        assertNull(KeystoreEnvelopeVerifier(googleOnly).verify(sent, challenge))
    }

    @Test
    fun boundsCanonicalBase64AndExactEnvelopeDenyBeforeTrustEvaluation() {
        val policy = PreviewKeystoreCandidate(cert, 7, { error("malformed wire must not reach verifier") }, { now }) {
            error("malformed wire must not reach roots")
        }
        val receiver = KeystoreEnvelopeVerifier(policy)
        val sent = assertNotNull(KeystoreEnvelopeWriter.encode(chain().map { it.encoded }, signature()))
        val bytes = Base64.getUrlDecoder().decode(sent)
        val corrupt = listOf(
            sent + "=", sent + "\n", "+" + sent, "A".repeat(8193),
            pack(bytes + byteArrayOf(0)), pack(bytes.copyOf(bytes.size - 1)),
            pack(bytes.clone().apply { this[0] = 2 }),
            pack(bytes.clone().apply { this[1] = 7 }),
            pack(bytes.clone().apply { this[2] = 127; this[3] = 127 }),
            pack(bytes.clone().apply { this[4] = 0 }),
            // Same decoded bytes as canonical version due to unused low pad bits.
            "AQN",
        )
        for (value in corrupt) assertNull(receiver.verify(value, challenge))
        assertNull(KeystoreEnvelopeWriter.encode(List(3) { ByteArray(3000) }, signature()))
    }

    private fun pack(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
