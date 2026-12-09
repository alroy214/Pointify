# Galaxy Store candidate

On the existing Pointify main release workflow's qualifying main pushes (including merged app changes), or an existing manual run on main, two jobs use **the same checkout, version number, and version code**. Existing path exclusions and Stable/Preview choices still apply.

- **GitHub:** the existing signed APK and publishing job are unchanged in destination and signing. Its updater remains available. The packaging check verifies that it was not dropped.
- **Galaxy Store:** the optimized `Pointify.<version>-gx.apk` has a `-gx` suffix in Android's displayed version name. The build job first produces an unsigned artifact; the existing protected signing job then signs it with the same Pointify key as the GitHub APK and verifies the same certificate pin. The signed Galaxy APK, checksum and commit/version record are in `Pointify-GalaxyStore-signed` in Actions only. No Galaxy Store credentials or automatic upload are configured here.

The Galaxy build excludes the GitHub updater sources, manifest service, endpoints, UI resources and updater-specific permissions. It keeps the existing application ID and certificate, so the builds cannot be installed side by side and may replace each other when Android accepts the version and installer. The `-gx` suffix distinguishes them but does not isolate updates. The optional Enabler has no in-app direct download path. Before store submission, test an upgrade or switch from the existing package, verify the physical pointer behavior, and review the listing and privacy wording for the actual store package against the [Samsung guide](https://developer.samsung.com/galaxy-store/distribution-guide.html).

Local packaging check from a clean checkout without signing variables:

```sh
gradle :app:assembleRelease -PpointifyStore=true -PpointifyVersion=0.2.99 -PpointifyVersionCode=101
python3 scripts/verify-apk-distribution.py galaxy "$ANDROID_HOME/build-tools/37.0.0/aapt2" \
  app/build/outputs/apk/release/app-release-unsigned.apk 0.2.99-gx 101
```
