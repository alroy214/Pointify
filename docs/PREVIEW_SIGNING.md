# Permanent Preview signing

Main and Preview are separate Android applications and use separate existing signing certificates.

| Channel | Application ID | Environment |
| --- | --- | --- |
| Main | com.alroy.pointify | pointify-signing |
| Preview | com.alroy.pointify.preview | pointify-preview-signing |

Never regenerate either key for routine updates. Preview uses globally increasing Android version codes independently of the displayed per-PR preview number.

## One-time environment migration

After this workflow revision has been reviewed and merged, the repository owner must configure **only** the existing `pointify-preview-signing` environment:

1. Retain the existing secrets `POINTIFY_PREVIEW_KEYSTORE_BASE64`, `POINTIFY_PREVIEW_STORE_PASSWORD` and variable `POINTIFY_PREVIEW_CERT_SHA256`. Do not replace the certificate.
2. Restrict deployment branches/tags to the single branch `main`; remove the temporary `ui/linked-studio-navigation` allowance. Do not allow tags or arbitrary PR branches.
3. Verify the trusted publisher is present on protected main and there is no branch signing bridge. Only then remove the required reviewer gate for the Preview environment if routine automatic publication is desired.
4. Keep the production environment and all main branch protection unchanged.

Environment settings require owner-level repository access and are not changed by this pull request.

## Routine publication

- A same-repository PR starts the candidate workflow. No signing secrets are supplied to Gradle or the PR checkout.
- The candidate and checks use the same exact PR source SHA. Checks include lint, unit tests and phone/tablet instrumentation.
- The candidate is uploaded only when the matching PR checks succeed.
- The publisher defined on main independently checks the source workflow identity, current open PR head, same-repository origin, and matching successful checks.
- It downloads the candidate without checking out or executing PR code, validates the application ID and expected version code, and signs it using the existing dedicated Preview certificate.
- The publisher verifies the certificate SHA-256, checks that the PR head is still current, writes fresh checksums, and publishes a direct APK as a non-latest prerelease.

Missing secrets, failed checks, unexpected package/version, stale commits and certificate mismatches fail closed. Fork PRs do not receive signed builds. The preview release must never replace the latest main release.

## Acceptance

A subsequent same-repository PR must publish automatically, without manual approval after the environment migration, and install as an update to permanently signed Preview 71. Verify the certificate, version code and application ID. A legacy debug-signed installation still needs a one-time migration; save important designs first.

Private keys and passwords belong in secure storage, never source control, logs or chat.
