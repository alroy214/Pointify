package com.alroy.pointify.preview.keystore

import com.android.keyattestation.verifier.AttestationApplicationId
import com.android.keyattestation.verifier.AttestationPackageInfo
import com.android.keyattestation.verifier.AuthorizationList
import com.android.keyattestation.verifier.GoogleTrustAnchors
import com.android.keyattestation.verifier.KeyDescription
import com.android.keyattestation.verifier.Origin
import com.android.keyattestation.verifier.RootOfTrust
import com.android.keyattestation.verifier.SecurityLevel
import com.android.keyattestation.verifier.VerificationResult
import com.android.keyattestation.verifier.VerifiedBootState
import com.android.keyattestation.verifier.Verifier
import com.android.keyattestation.verifier.challengecheckers.ChallengeMatcher
import com.android.keyattestation.verifier.testing.KeyAttestationCertFactory
import com.android.keyattestation.verifier.testing.TestUtils
import com.google.protobuf.ByteString
import java.math.BigInteger
import java.security.Signature
import java.security.cert.TrustAnchor
import java.time.Instant
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Test

class PointifyKeystoreEnvelopeTest {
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
    fun syntheticChainAcceptsOnlyExactClaimsAndPossessionUnderExplicitTestRoot() {
        val verifier = PreviewKeystoreCandidate(cert, 7, { GoogleStatusSnapshot(now, emptySet()) }, { now }) {
            setOf(TrustAnchor(fixture.root, null))
        }
        val proof = signature()
        assertNotNull(verifier.verify(chain(), proof, challenge))
        assertNull(verifier.verify(chain(claims(locked = false)), proof, challenge))
        assertNull(verifier.verify(chain(claims(state = VerifiedBootState.UNVERIFIED)), proof, challenge))
        assertNull(verifier.verify(chain(claims(version = 8)), proof, challenge))
        assertNull(verifier.verify(chain(claims(extraSigner = true)), proof, challenge))
        assertNull(verifier.verify(chain(), proof, "B".repeat(43)))
        assertNull(verifier.verify(chain(), ByteArray(72), challenge))
    }

    @Test
    fun fixtureRootNeverPassesGoogleAndRevokedOrStaleProviderDataIsDenied() {
        val chain = chain()
        val proof = signature()
        assertNull(previewKeystoreCandidate(cert, 7, { GoogleStatusSnapshot(now, emptySet()) }, { now })
            .verify(chain, proof, challenge))
        val root = { setOf(TrustAnchor(fixture.root, null)) }
        val revoked = GoogleStatusSnapshot(now, setOf(chain.first().serialNumber.toString(16)))
        assertNull(PreviewKeystoreCandidate(cert, 7, { revoked }, { now }, root).verify(chain, proof, challenge))
        val stale = GoogleStatusSnapshot(now.minusSeconds(86_400), emptySet())
        assertNull(PreviewKeystoreCandidate(cert, 7, { stale }, { now }, root).verify(chain, proof, challenge))
    }

    @Test
    fun officialPublishedGoogleChainPathIsNotPointifyAppProof() {
        val name = "tegu/sdk36/TEE_EC_2026_ROOT"
        val capture = Instant.ofEpochMilli(1771894563060)
        val chain = TestUtils.readCertList("$name.pem")
        val claims = TestUtils.readJson("$name.json")
        val result = Verifier(GoogleTrustAnchors, { emptySet() }, { capture })
            .verify(chain, ChallengeMatcher(claims.attestationChallenge))
        assertIs<VerificationResult.Success>(result)
        // This public capture attests Google's test package, not the live signed Pointify APK.
        assertNull(previewKeystoreCandidate(cert, 7, { GoogleStatusSnapshot(capture, emptySet()) }, { capture })
            .verify(chain, signature(), challenge))
    }
}
