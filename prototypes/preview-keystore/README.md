# Preview Android Keystore proof demonstration (unmounted)

A local candidate for signed-and-sideloaded Pointify on a stock tablet,
separate from the Play-only evaluation. No APK dependency, attestation
registration, network service, endpoints, credentials, #95 change, or
configuration/billing change. The only built-in candidate trust is the
official Google anchors; synthetic roots exist exclusively in tests.

Uses the official Apache-2.0 `android/keyattestation`
[v0.4 source release](https://github.com/android/keyattestation/releases/tag/v0.4),
exact `621149c4ebaeeea844d6f43098687c73c4d370a3`. Upstream describes this
as a pre-v1 test release, not a mature production dependency. The official
verifier requires server JDK 21 and Kotlin 2.2. The independent JCA proof
uses JDK 17+ and does not substitute for official attestation verification.

The prototype asks the upstream verifier to validate the chain and challenge.
It also checks a recent trusted Google revocation snapshot, TEE/StrongBox,
locked + verified boot, the same verified key, exact singleton Preview
package/version/SHA-256 signing certificate (stricter than upstream's
minimum-version/subset semantics), hardware EC signing purpose and SHA-256,
and actual P-256 key possession by signature over the scoped challenge.
No device identifiers are requested, used as identity, or logged.
This code is off the runtime paths and does not implement wire parsing.

## Local evidence and commands

With the pinned upstream source checkout:

```sh
bash check-crypto.sh /path/to/keyattestation
bash check-official.sh /path/to/keyattestation /path/to/gradle
```

- **Executed:** the JCA subproof validates the upstream public Google-rooted
  historical Pixel 9a certificate chain at the capture time, with no live
  revocation claim. A generated P-256 key signs the domain-separated scoped
  challenge; the compiled verifier rejects wrong challenge, key, signature
  and oversized or malformed input. This is not simulated crypto.
- **Blocked here:** the exact official Gradle build cannot resolve its existing
  `org.gradle.toolchains.foojay-resolver-convention:0.8.0` plugin. Public Maven
  Central and Google Maven artifact attempts timed out. The upstream integration
  runner and synthetic signed-chain/official vector/negative tests are staged
  but must run with those official dependencies available before considering
  the candidate verified. Do not replace them with handwritten chain parsing
  or infer an official result from the JCA subproof.

## #188 integration boundary and physical gate

The existing issuer will continue to validate revocation-aware Preview Firebase
identity and bind its one-use, bounded server challenge to the exact bearer,
owner, action and revision. After approval, a native app creates a
hardware-backed signing key for that challenge, returns its chain and signs
`ASCII("pointify-preview-keystore-possession-v1") || 0x00 || ASCII(challenge)`.
The provider adapter must map verified evidence into #188's existing
`VerifiedAppAttestation` (project, package, app signing certificate, nonce,
expiry), never a UID or a direct visibility operation. #188 still handles
the ticket, CAS, ownership and authorization. There's no mounted mapping here.
Measure the actual DER-chain envelope on the stock signed tablet and reconcile
it with the existing bounded proof input before proposing any transport change.

The [official Keystore guidance](https://developer.android.com/privacy-and-security/security-key-attestation)
and [attestation schema](https://source.android.com/docs/security/features/keystore/attestation#schema)
describe hardware provisioning, trust anchors and rotation, boot/app identity,
and public certificate revocation. They do not require Play distribution/API
linking for this Keystore check. The user's exact physical device,
signed installer, current Google trust/provisioning, approved trusted revocation
refresh and Preview ingress remain unverified. Do not enable a fallback.
