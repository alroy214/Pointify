# Pointify Sandbox / pointer lab 0.2

Standalone Android app for issue #27. Open THIS directory in Android Studio (not the root Pointify project). Requires JDK 17, Gradle 9.3.1, Android SDK 36 and Maven access. Build: `gradle :app:assembleDebug`. Output: app/build/outputs/apk/debug/app-debug.apk. Separate package com.alroy.pointify.sandbox, disposable debug signing, no production credentials.

Features: visible framework method discovery (hidden API filtering possible), explicit fixed su identity command with timeout, optional Shizuku/Sui binder connection and permission request, shell/root UID distinction, local pointer control and reset, manual copyable logs. Shizuku API 13.1.5 follows https://github.com/RikkaApps/Shizuku-API. No network permission, arbitrary shell interface, overlay permission, boot receiver, input interception or system pointer writes.

This is an initial diagnostics/control application, not proof of global pointer functionality. The real RRO experiment remains independent in ../pointer-rro and is restricted to a disposable emulator. Global privileged pointer tests are not implemented. No APK has been built or runtime-verified yet. Test on emulator before physical devices. Inspect merged manifest permissions and verify on API 29/35/37 before distributing.

## 0.2 root probe
Explicit read-only app_process launched with the installed APK as classpath and a fixed entry point. Reports UID, visible pointer/cursor API signatures and input Binder descriptor. Does not call setters or bypass hidden API policy. Root manager approval required. No guaranteed reflection visibility or app_process execution under device SELinux. Debug signing may differ between CI runners: if update fails with signature mismatch, uninstall ONLY com.alroy.pointify.sandbox (loses its local data and may require renewed root approval), then install the new APK. 0.1 installed and UID 0 confirmed on Pixel API 37; 0.2 not yet built or tested.

## 0.3 resource/rollback discovery
Root native probe now reports runtime vector flags, candidate framework resource IDs/paths, overlay Binder identity and available registration/unregistration/commit APIs. Read-only; no FRRO is registered or enabled. A visible rollback API is not proof of permission or cleanup success. Physical API 37 supports the shell fabricate command and both bitmap/vector resources; shell aflags requires root. Next test is a disposable emulator FRRO transaction with verified removal before physical-device writes.

## Emulator FRRO trial
The isolated workflow now runs one API 35 emulator test after APK compilation. A root-only emulator-guarded entry point attempts a bitmap FRRO registration, enable, query, unregister and baseline lookup comparison. No app UI launches this experiment and the helper refuses physical hardware. Negative policy/idmap results remain failures with cleanup evidence; a changed resource lookup does not establish a visible system-wide pointer change. No vector experiment or physical device writes yet. Discard emulator after execution, particularly on interruption.

### FRRO diagnostic control
Run scalar framework color registration without enabling it, then unregister and verify baseline. Only after successful scalar cleanup attempt binary cursor registration. Check file descriptor length and collect crash-buffer and idmap2 logs. This isolates the failing stage without weakening overlay policy. Successful scalar registration does not prove cursor overlayability. Failure remains a test failure; no physical device actions.
