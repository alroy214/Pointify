# Native Keystore acquisition proof (unmounted)

Source-only prototype. It implements the exact #183 `PreviewChallengeAttestor`
boundary and #192 possession domain/ASCII nonce. No activity, build target,
endpoint, verifier, permissions, provider, or account action is enabled.

One explicit action can create one random-alias AndroidKeyStore EC P-256 key
with the server challenge, check local secure-hardware/non-exportability,
obtain the real leaf-first X.509 certificate chain and sign the challenge.
There is no software fallback or request for identifiers. A finally block
attempts alias deletion before returning proof, including errors/cancellation;
provider cleanup failure denies proof rather than promising an alias was removed.
The server remains authoritative for hardware, boot, package and signing identity.

This only proposes a bounded transport encoding: base64url/no padding of v1
byte, certificate count byte, ordered X.509 DER certificates each prefixed by
unsigned 16-bit big-endian length, then ECDSA DER signature prefixed likewise.
Limits: 3–6 certificates, maximum 4,096 bytes per certificate, 8–72 signature
bytes, maximum 8,192 encoded characters (conservative pre-sign limit). An
oversized chain is rejected, never truncated. #192 had no wire parser; this
format is not a deployed or approved backend contract. A strict trusted decoder,
real revocation, and signed tablet acquisition/chain-size validation remain
open. No Firebase bearer, account ID, recipe, or scope fields enter this encoding.

Compile against Android API 37 using Kotlin 2.2.21 and coroutines 1.10.2,
adding `PreviewPrivacyProof.kt` from exact #183
`cd81176ada4fff0b59c46dfa686706b11b52c48e` to the same compilation unit.
Run `com.alroy.pointify.community.firebase.NativeKeystoreEvidenceCheckKt`
on JDK 17 with Kotlin standard library and coroutines. The fixture exercises
exact challenge bytes and the existing coordinator, wire limits, software/failure
denial, cancellation and cleanup. Fixture certificate/signature bytes are
structural test data, not cryptographic or Android hardware evidence. The
compilation does use the actual Android SDK API signatures; the fixture does
not call the AndroidKeyStore runtime.
