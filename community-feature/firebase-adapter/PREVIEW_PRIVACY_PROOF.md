# Native Preview account-privacy proof preparation

This source does not change normal Community login, publishing, private backup,
APK defaults, or account capabilities. There is no web fallback, endpoint,
provider registration, API key, installer signature change, or live route.
It only sequences the prospective native same-account proof for reversible
Hide/Restore. The account UI remains off without its existing trusted gateway.

The proof coordinator uses the same immutable verified Preview account binding,
intent and revision throughout Firebase bearer acquisition, challenge, provider
evidence and server ticket issuance. If the account changes during any request
or before use, discard the request. The ticket goes out of band in
`X-Pointify-App-Proof` with the same Firebase Authorization bearer, never a
package assertion or a raw app token. The trusted backend still enforces
revocation, fresh challenge, exact account/operation/revision, expiry and replay.

The optional official Firebase SDK input can be compiled independently with
`-PpointifyNativePrivacySdkProof=true`. It uses the existing 34.17.0 BOM, the
named Preview FirebaseApp, and `getLimitedUseAppCheckToken()`. Default builds
do not compile/package this SDK input. That token alone neither binds an
arbitrary server challenge nor proves the same Firebase Auth account. This
file is **not** a challenge attestor and is not wired into the coordinator.
Do not activate it by installing a fallback provider or weakening the policy.

Focused test task (normal source, no network or account fixtures):
`gradle :community-feature:firebase-adapter:testDebugUnitTest --tests '*PreviewPrivacyProofTest'`.
The five tests use only synthetic call boundaries and verify default-off,
same-bearer/revision behavior, account replacement, one-time header material,
invalid input and cancellation. Official SDK integration, approved ingress,
provider challenge binding, and signed stock/rooted Preview device proof remain
unverified and must precede any live enable.
