# Permanent preview signing

Preview builds use package `com.alroy.pointify.preview` and monotonically
increasing version codes, independently of main. Debug signatures from previous
runs cannot be replaced by a new certificate as an in-place Android update.

## One-time owner setup

Create the GitHub environment `pointify-preview-signing` under Settings >
Environments. Restrict deployment branches to main and the explicitly reviewed
`ui/linked-studio-navigation` branch while PR #9 is open. If available, require
owner approval for the manual signing job. Remove the temporary branch rule
after merging. Do not place the production signing secrets in this environment.

Generate a dedicated PKCS12 key (RSA 3072, alias pointify-preview) locally.
Keep an encrypted backup of the key and its password. Configure these environment
secrets and variable:

- secret POINTIFY_PREVIEW_KEYSTORE_BASE64: base64 of the PKCS12 bytes.
- secret POINTIFY_PREVIEW_STORE_PASSWORD: its password.
- variable POINTIFY_PREVIEW_CERT_SHA256: lowercase SHA-256 of the exported
  binary DER signing certificate, without separators.

With JDK keytool and authenticated GitHub CLI installed, this PowerShell example
creates a new key only if none already exists. Run from a private local directory:

```powershell
$repo = "alroy214/Pointify"
$envName = "pointify-preview-signing"
$key = Join-Path $PWD "pointify-preview.p12"
$cert = Join-Path $PWD "pointify-preview.der"
if (Test-Path $key) { throw "Key already exists; do not replace it." }
$env:PREVIEW_PASSWORD = [Guid]::NewGuid().ToString("N") + [Guid]::NewGuid().ToString("N")
keytool -genkeypair -storetype PKCS12 -keystore $key -alias pointify-preview -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Pointify Preview" -storepass:env PREVIEW_PASSWORD -keypass:env PREVIEW_PASSWORD
if ($LASTEXITCODE -ne 0) { throw "Key generation failed" }
keytool -exportcert -keystore $key -alias pointify-preview -storepass:env PREVIEW_PASSWORD -file $cert
if ($LASTEXITCODE -ne 0) { throw "Certificate export failed" }
[Convert]::ToBase64String([IO.File]::ReadAllBytes($key)) | gh secret set POINTIFY_PREVIEW_KEYSTORE_BASE64 -R $repo --env $envName
if ($LASTEXITCODE -ne 0) { throw "Keystore upload failed" }
$env:PREVIEW_PASSWORD | gh secret set POINTIFY_PREVIEW_STORE_PASSWORD -R $repo --env $envName
if ($LASTEXITCODE -ne 0) { throw "Password upload failed" }
$pin = (Get-FileHash $cert -Algorithm SHA256).Hash.ToLowerInvariant()
gh variable set POINTIFY_PREVIEW_CERT_SHA256 -R $repo --env $envName --body $pin
if ($LASTEXITCODE -ne 0) { throw "Certificate pin setup failed" }
# Save the password in your password manager before removing the environment variable.
# Do not paste the password or keystore into chat or commit either to Git.
```

## Test PR #9 before merging

In Actions > Pointify PR preview > Run workflow, select
`ui/linked-studio-navigation`. The owner-triggered signing job does not check out
or execute PR code; review the workflow itself before authorizing that job.
The job re-signs only the preview APK and verifies its certificate pin.
Download the direct APK from the resulting pointify-stable-preview prerelease.
Automatic PR publications still use the old main publisher until the workflow
change is merged; those are not permanently signed.

After merging, the main-branch workflow_run publisher signs eligible same-repo
PR artifacts with this key. The key is never supplied to the Gradle build.
Missing signing configuration fails closed. Never reuse the production key.

An installation with a different old signature cannot be updated in place.
Do not uninstall until you have preserved any important designs. The main app
uses a separate application ID and signing key and is not affected.
