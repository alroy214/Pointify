# Permanent Nano Sandbox signing

Nano Sandbox has a separate application ID (`com.alroy.pointify.nanosandbox`), but intentionally shares the **existing Preview signing certificate** following the owner's decision. Main retains its separate production certificate. No new key, password, secret, or environment is required. This supersedes the earlier proposed dedicated Nano key.

## Existing environment

Use `pointify-preview-signing`, restricted to the exact branch `main` (no tags or experimental branches), and its existing `POINTIFY_PREVIEW_KEYSTORE_BASE64`, `POINTIFY_PREVIEW_STORE_PASSWORD`, and `POINTIFY_PREVIEW_CERT_SHA256`. The key alias is `pointify-preview`. Never regenerate the key for routine updates; do not copy signing secrets to the experimental branch or repository-wide secrets. If configuration is missing, the publisher fails closed. The existing Preview and Main signing workflows are unchanged.

Sharing Preview's signing identity increases the trust boundary: signature-level permissions and certificate-based trust can span separately installed packages. Nano must not use a shared Android UID or privileged signature-based access to Preview. Review this boundary before adding any such features; a separate Nano key would be appropriate if stronger isolation is required. No production signing identity is shared.

## CI/CD

The unprivileged experiment builds, tests, validates and stages both APK variants without secrets. The publisher defined on protected main validates the successful source workflow, current branch SHA, latest run and attempt, candidate package, versionCode, minSdk, no-INTERNET policy and absence of a shared UID. It does not check out or execute candidate code. It re-signs both APKs with the existing Preview key, verifies the pinned certificate, and delivers raw APKs and fresh checksums as workflow artifacts. It does not change GitHub Releases.

Both variants intentionally share the Nano app ID and versionCode for a given run; they replace one another rather than coexisting. Subsequent runs use `100000 + run_number * 100 + run_attempt`. Older runs are rejected when a newer run exists. Only successfully signed downloads are permanent update candidates. First migration from the disposable debug key requires one-time uninstall. The Sandbox keeps no saved designs.

After merging this publisher into main, dispatch it on main with the latest successful Nano candidate run ID. Future successful runs trigger it automatically. Verify an actual signed installation and a subsequent update on the physical device before considering DevOps complete. Passing CI alone does not prove hardware inference or update behavior.

## Certificate verification

The publisher uses the SDK apksig verifier API to verify each APK and compare the single non-rotated signer's DER certificate SHA-256 with the existing Preview pin. No dependency on the human-readable apksigner output. A throwaway test certificate checks both acceptance of the expected pin and rejection of the permanent pin before publication; the test APK is never delivered. Java 17 is pinned. The source candidate, freshness, manifest and permission checks remain unchanged. First publisher run 47949314047 failed after signing; the old output parser is the leading hypothesis, not independently proven by the log. No changes to the existing Preview or production certificates.

## Versioned downloads

The trusted publisher reads and validates the APK versionName, requires matching debug and optimized version names (apart from the optimized suffix), then publishes `Pointify-Nano-Sandbox-<version>-debug.apk` and `Pointify-Nano-Sandbox-<version>-optimized.apk` with fresh checksums. Internal candidate filenames stay fixed. Neither application ID nor signing identity changes.
