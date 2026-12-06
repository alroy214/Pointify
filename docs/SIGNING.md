# Permanent APK signing

The manual Signed Pointify APK workflow exports a development/debug APK, not an official release. It builds only from main and verifies a permanent signing certificate before uploading the APK and checksum. Existing PR checks remain unchanged.

## One-time setup on the owner's trusted computer

Generate a dedicated PKCS12 keystore with JDK keytool. Choose a strong password and back up the encrypted keystore and password securely and separately.

```sh
keytool -genkeypair -keystore pointify.p12 -storetype PKCS12 -alias pointify -keyalg RSA -keysize 3072 -validity 10000
keytool -list -v -keystore pointify.p12 -alias pointify
```

In GitHub Settings > Environments, create an environment named pointify-signing. Restrict deployment branches to the exact branch main (no tags). Configure these **environment** secrets, not repository-wide secrets:

- POINTIFY_KEYSTORE_BASE64: base64 of the complete PKCS12 file.
- POINTIFY_STORE_PASSWORD: the keystore password.

On Linux/macOS use `base64 < pointify.p12 | tr -d '\n'`. On Windows PowerShell use `[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path 'pointify.p12').Path))`. Never put the encoded keystore or password in Git, chat, an issue, or a PR.

Create environment variable POINTIFY_CERT_SHA256 containing the keytool certificate SHA-256 fingerprint without colons (64 hexadecimal characters). Do not rotate the key or pin without explicitly planning a migration.

After reviewing and merging this PR, and after the environment and secrets are configured, select Actions > Signed Pointify APK > Run workflow > main. Download the Pointify-signed-test-APK artifact from the completed run. A missing signing configuration or mismatched certificate fails the job; there is no disposable debug-key fallback for export.

Protect main, require the existing CI checks before merges, and review changes to workflows/build scripts. Do not expose signing credentials to pull-request workflows. The signed APK workflow is intentionally manual and is not a required PR check. The repository owner must configure the environment and dispatch the workflow; end-to-end signing remains unverified until then.
