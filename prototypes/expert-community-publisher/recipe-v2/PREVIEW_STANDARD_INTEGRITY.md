# Unmounted Preview Standard Play Integrity verifier

This source is a candidate for the reversible, in-app Hide/Restore proof only.
Nothing calls it at runtime. It adds no SDK, app provider, endpoint, keys,
registered device, paid service, project setting or deployment.

Given the #188 server-issued challenge, a future Android **Standard** request
computes `requestHash` as unpadded base64url of
`SHA256(ASCII("pointify-preview-native-visibility-v1") || 0x00 || ASCII(challenge))`.
#188 already binds that challenge to the precise authenticated Preview bearer,
owner, action and revision. Do not include credentials or personal identifiers
in the provider-visible hash input. Classic nonce, raw Firebase App Check
tokens, caller JSON, and debug/test integrity responses are not substitutes.

The optional server verifier accepts only the official Standard decode format
from an explicitly injected, server-authorized decoder:
`POST https://playintegrity.googleapis.com/v1/com.alroy.pointify.preview:decodeIntegrityToken`
with OAuth scope `https://www.googleapis.com/auth/playintegrity`. The decoder
must use Google's TLS endpoint, must independently acquire its server-only token,
and must not substitute a caller-supplied response or follow redirects. This
repository does not implement that transport, look up ADC or request access.
It requires a fresh matching requestHash, exact Preview request/app package,
configured signing SHA-256 and approved version, `PLAY_RECOGNIZED`, and
`MEETS_DEVICE_INTEGRITY`. #188 continues to enforce its revocation-aware
Firebase identity, one-use proof and atomic Firestore scope. Play licensing
is not used as a proxy for either Firebase identity or app recognition.

## Deployment prerequisites, not verified

The official setup documents enabling the Play Integrity API on the associated
Google Cloud project, using its project number for the applicable Android
request path, and authorizing a server identity in that project to decode the
verdict. Play-distributed apps use the linked project in Play Console, and
features/quota changes may have additional setup. No Console linking, access,
quotas or Firebase Spark/billing changes were requested or performed.

The real production candidate cannot be enabled from this proof. A GitHub
sideload on the stock tablet may not produce `PLAY_RECOGNIZED`, even when
installed and signed normally. Check the exact approved install channel,
Preview Android package/version/signing fingerprint and real returned verdict
before mounting. Do not loosen recognition or trust device-supplied certificate
claims to make a sideload pass. The optional verifier does not install anything
on the tablet, and no physical attestation was tested.

- [Standard requests and server decode](https://developer.android.com/google/play/integrity/standard)
- [Decoded verdict fields and signing digest format](https://developer.android.com/google/play/integrity/verdicts)
- [Play Integrity project setup](https://developer.android.com/google/play/integrity/setup)

Run `python3 -m unittest -v test_preview_standard_integrity` from
`recipe-v2` with the parent publisher directory on `PYTHONPATH`.
Point `FIRESTORE_EMULATOR_HOST` at a **disposable** IPv4-loopback
`demo-pointify-durable-proof` emulator to include the joined #188 case.
The decoder in all tests is synthetic. No request is sent to Google.
