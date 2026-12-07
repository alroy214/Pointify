# Pointify Sandbox / pointer lab 0.1

Standalone Android app for issue #27. Open THIS directory in Android Studio (not the root Pointify project). Requires JDK 17, Gradle 9.3.1, Android SDK 36 and Maven access. Build: `gradle :app:assembleDebug`. Output: app/build/outputs/apk/debug/app-debug.apk. Separate package com.alroy.pointify.sandbox, disposable debug signing, no production credentials.

Features: visible framework method discovery (hidden API filtering possible), explicit fixed su identity command with timeout, optional Shizuku/Sui binder connection and permission request, shell/root UID distinction, local pointer control and reset, manual copyable logs. Shizuku API 13.1.5 follows https://github.com/RikkaApps/Shizuku-API. No network permission, arbitrary shell interface, overlay permission, boot receiver, input interception or system pointer writes.

This is an initial diagnostics/control application, not proof of global pointer functionality. The real RRO experiment remains independent in ../pointer-rro and is restricted to a disposable emulator. Global privileged pointer tests are not implemented. No APK has been built or runtime-verified yet. Test on emulator before physical devices. Inspect merged manifest permissions and verify on API 29/35/37 before distributing.
