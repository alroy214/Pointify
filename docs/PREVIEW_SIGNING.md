# Permanent Preview signing

Main and Preview are separate Android applications and use separate existing signing certificates.

| Channel | Application ID | Environment |
| --- | --- | --- |
| Main | com.alroy.pointify | pointify-signing |
| Preview | com.alroy.pointify.preview | pointify-preview-signing |

Never regenerate either key for routine updates. Preview uses the candidate workflow's global run number for both the displayed Preview number and Android version code (100000 + run number). New PRs do not reset the counter; failed runs may leave gaps and reruns retain their original number. CI-built APK versionName includes the same number (`0.2.x-preview-N`). Historical releases are preserved. Stable version numbering and both signing identities are unchanged.

## Environment configuration

Restrict the existing pointify-preview-signing environment to main. Keep the existing POINTIFY_PREVIEW_KEYSTORE_BASE64 and POINTIFY_PREVIEW_STORE_PASSWORD secrets and POINTIFY_PREVIEW_CERT_SHA256 certificate pin. Only the trusted main publisher may access them. Keep production signing and branch protection separate.

## Routine publication

- A same-repository PR starts the candidate workflow. No signing secrets are supplied to Gradle or the PR checkout.
- The candidate and checks use the same exact PR source SHA. Checks include lint, unit tests and phone/tablet instrumentation.
- The candidate is uploaded only when the matching PR checks succeed.
- The publisher defined on main independently checks the source workflow identity, current open PR head, same-repository origin, and matching successful checks.
- It downloads the candidate without checking out or executing PR code, validates the application ID and expected version code, and signs it using the existing dedicated Preview certificate.
- The publisher verifies the certificate SHA-256, checks that the PR head is still current, writes fresh checksums, and publishes a direct APK as a non-latest prerelease.

Missing secrets, failed checks, unexpected package/version, stale commits and certificate mismatches fail closed. Fork PRs do not receive signed builds. The preview release must never replace the latest main release.

## Installation and updates

Install Preview separately from Main. Permanently signed updates use the same certificate and increasing version codes. Legacy debug-signed previews may require one-time migration; export important profiles before uninstalling.

Private keys and passwords belong in secure storage, never source control, logs or chat.
