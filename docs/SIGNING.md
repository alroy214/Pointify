# Permanent APK signing

The Signed Pointify APK workflow builds an optimized Release APK from main, verifies the permanent signing certificate and publishes the signed APK with SHA-256 checksums to GitHub Releases. It runs on qualifying main pushes or manual dispatch.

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

For manual publication, select Actions > Signed Pointify APK > Run workflow > main. The workflow publishes a direct APK and checksum on GitHub Releases. Missing signing configuration or a mismatched certificate fails the job; no disposable debug-key fallback is used.

Protect main and review all workflow changes. Keep signing credentials out of pull-request workflows and preserve the existing certificate for updates.

## Certificate verification

Main verifies the certificate exported from the configured keystore against the existing pinned SHA-256, then verifies the actual APK with the SDK's ApkVerifier API rather than parsing version-dependent CLI output. Both checks must succeed. The verifier requires a single non-rotated signer and runs positive and negative controls using a disposable certificate; the test APK is never published. A genuine key/pin mismatch is a hard failure and must be investigated, not fixed by replacing the pin. No signing identity, environment, secrets or versioning changes.
