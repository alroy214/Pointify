# Galaxy Store candidate

On the existing Pointify main release workflow's qualifying main pushes (including merged app changes), or an existing manual run on main, two jobs use **the same checkout, version name, and version code**. Existing path exclusions and Stable/Preview choices still apply.

- **GitHub:** the existing signed APK and publishing job are unchanged in destination and signing. Its updater remains available. The packaging check verifies that it was not dropped.
- **Galaxy Store:** a separate, unsigned optimized APK in the workflow artifact named `Pointify-GalaxyStore-unsigned`, with a SHA-256 file and exact commit/version. It is intentionally not in GitHub Releases and is not an installable release. No Galaxy credentials, signing identity or automatic upload are configured here.

The Galaxy build excludes the GitHub updater sources, manifest service, endpoints, UI resources and updater-specific permissions. It still uses the existing device/app ID as a candidate; this does not choose a store signer, authorize cross-store updates, or promise Samsung approval. The optional Enabler has no in-app direct download path. Before store submission, resolve the approved signing/upgrade strategy, verify the physical pointer behavior, and review the listing and privacy wording for the actual store package against the [Samsung guide](https://developer.samsung.com/galaxy-store/distribution-guide.html).

Local packaging check from a clean checkout without signing variables:

```sh
gradle :app:assembleRelease -PpointifyStore=true -PpointifyVersion=0.2.99 -PpointifyVersionCode=101
python3 scripts/verify-apk-distribution.py galaxy "$ANDROID_HOME/build-tools/37.0.0/aapt2" \
  app/build/outputs/apk/release/app-release-unsigned.apk 0.2.99 101
```
