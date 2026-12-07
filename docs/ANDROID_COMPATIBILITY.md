# Android compatibility

This change targets installation compatibility from Android 10 (API 29) through Android 17 (API 37). The native mouse pointer setter is a Samsung-specific firmware API, not an Android SDK contract; installation and UI compatibility do not imply that native pointer application works on every Samsung device.

- minSdk 29, compileSdk 37.0 (explicit minor API), targetSdk 37. Install `platforms;android-37.0`, not `platforms;android-37`; use Build Tools 37.0.0 and updated command-line tools. The Android 17 emulator uses the Google APIs 16 KB image.
- AGP 9.1.1, Gradle 9.3.1, JDK 17, built-in Kotlin and Compose compiler 2.2.10.
- Wallpaper-derived dynamic colors require API 31. On older devices the app keeps manual palettes available without invoking newer color APIs.
- CI checks the full Debug instrumentation suite on phone and tablet and installs the optimized Release preview on representative API 29, 31, 35 and 37 emulator images. All matrix entries must pass before publishing a signed preview.
- Physical Samsung verification remains necessary: apply/restore pointer, preserve settings during update, verify reboot behavior, and test tablet/external display transitions. Older firmware support remains unverified until tested on physical hardware.
- Existing application IDs, signing certificates, release optimization and permissions are unchanged.

References: [AGP compatibility](https://developer.android.com/build/releases/agp-9-1-0-release-notes), [built-in Kotlin migration](https://developer.android.com/build/migrate-to-built-in-kotlin), [Android 17 SDK](https://developer.android.com/about/versions/17/setup-sdk).
