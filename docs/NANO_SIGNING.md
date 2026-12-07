# Permanent Nano Sandbox signing

The experimental Nano app uses its own package ID (`com.alroy.pointify.nanosandbox`) and permanent certificate, separate from Main and Preview. This publisher does not publish a GitHub Release or alter the latest production release.

## One-time owner setup (Windows PowerShell)

Create a new GitHub environment [pointify-nano-signing](https://github.com/alroy214/Pointify/settings/environments). Under Deployment branches and tags, select only the exact branch `main`, not the experimental branch and not tags. Configure this before enabling the publisher. Do not reuse or rotate Main/Preview keys. Keep the encrypted Nano keystore and its password backed up separately and securely.

On a trusted computer with JDK and authenticated GitHub CLI:

```powershell
$dir = Join-Path $env:LOCALAPPDATA 'Pointify\Signing'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$key = Join-Path $dir 'pointify-nano.p12'
$cert = Join-Path $dir 'pointify-nano.der'
if (Test-Path $key) { throw 'Nano key already exists. Do not overwrite it.' }
keytool -genkeypair -keystore $key -storetype PKCS12 -alias pointify-nano -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Pointify Nano Sandbox'
if ($LASTEXITCODE -ne 0) { throw 'Key generation failed' }
keytool -exportcert -keystore $key -alias pointify-nano -file $cert
if ($LASTEXITCODE -ne 0) { throw 'Certificate export failed' }
$pin = (Get-FileHash $cert -Algorithm SHA256).Hash
[Convert]::ToBase64String([IO.File]::ReadAllBytes($key)) | gh secret set POINTIFY_NANO_KEYSTORE_BASE64 --env pointify-nano-signing --repo alroy214/Pointify
if ($LASTEXITCODE -ne 0) { throw 'Key upload failed; preserve the generated key' }
gh secret set POINTIFY_NANO_STORE_PASSWORD --env pointify-nano-signing --repo alroy214/Pointify
if ($LASTEXITCODE -ne 0) { throw 'Password upload failed; preserve the generated key' }
gh variable set POINTIFY_NANO_CERT_SHA256 --body $pin --env pointify-nano-signing --repo alroy214/Pointify
if ($LASTEXITCODE -ne 0) { throw 'Certificate pin upload failed' }
```

Use the same password at the GitHub CLI secret prompt as for the keystore. Never paste it or the key in chat, source control or logs. Before running the generation step verify the Nano environment does not already contain signing credentials. If a setup step fails, preserve the existing key and resume only the incomplete configuration; never regenerate a routine signing key.

## CI/CD

The unprivileged experimental branch builds both APK variants, tests them, checks manifests and uploads the candidate pair. It has no signing secrets. The publisher defined on protected main validates the successful source workflow, current branch SHA, latest run and attempt, candidate package, versionCode, minSdk and no-INTERNET policy. It does not check out or execute candidate code. It signs both APKs with the dedicated key, checks the pinned certificate and publishes raw download artifacts and fresh checksums, without changing Main/Preview releases.

Both variants intentionally share the same app ID and versionCode for a given run; they replace one another, rather than coexisting. Subsequent runs use `100000 + run_number * 100 + run_attempt`. Retrying an older run after a newer run exists is rejected. Only successfully signed downloads are permanent update candidates. The first migration from the disposable debug key requires a one-time uninstall. The Sandbox keeps no saved designs.

The publisher can also be manually dispatched on main with the latest successful Nano candidate run ID after the environment is configured. Existing signing systems and production APKs are unchanged. Passing CI does not prove hardware inference or Android update behavior; verify a signed install and subsequent update on device.
