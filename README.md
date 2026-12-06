# Pointify | Custom Mouse Pointers

A Samsung-first Android 15+ pointer customization studio that integrates with the native OEM pointer API rather than drawing a simulated cursor over other apps.

![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF) ![Status](https://img.shields.io/badge/Status-Development%20preview-64748b)

## Engineering approach

- **Platform integration:** an independent implementation of the observed Samsung `semSetDefaultPointerIcon` API, with runtime capability detection and native Apply/Restore.
- **Rendering:** density-aware ARGB bitmaps, vector shapes and imported images, configurable fill, stroke, opacity and pointer hotspot. Android renders the resulting `PointerIcon`.
- **Design state:** a persistent local library, favorites, editable drafts and display-size preferences backed by DataStore.
- **Scope:** no accessibility-based input capture, overlay cursor, Internet permission or background service. Root and automatic Smart Transition are planned, not implemented features.

## Using the studio

Browse Windows-style, Samsung-style, iOS-style and studio pointer designs; edit a design or import an image. Choose a display on Home and adjust the external-screen size factor (1× to 2×) before applying. The resulting pointer size is system-wide. Settings includes an optional Remouse on boot switch to reapply the last pointer and size after Android starts.

API detection alone does not guarantee firmware compatibility. Physical Samsung device and visual validation remain important; independent per-display cursor sizing is not established.

## Experimental APKs

- [Pointify 0.2.2](https://github.com/alroy214/Pointify/releases/tag/v0.2.2): experimental signed APK from main.
- [Development previews and checksums](https://github.com/alroy214/Pointify/releases): preview builds may use a separate application ID and signing identity. Read the release notes before installing.

Published experimental builds are not a guarantee of stable device compatibility.

## Build and checks

Use JDK 17, Android SDK 35 and Gradle 8.11.1.

```bash
gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

CI is configured for build, lint, unit and instrumentation checks. Source review is not Android build verification; device testing is separate.

## Project status

Development preview. Changes require pull requests, checks and Eitan's explicit approval before merge. Public review repository; project license is pending.
