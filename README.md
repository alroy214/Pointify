<div align="center">

<img src="docs/assets/pointify-banner.svg" alt="Pointify — Your cursor. Your style." width="100%">

<br>

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="Pointify app icon" width="72">

**Design a pointer that feels like yours.**

A native mouse pointer studio for Samsung Galaxy, built with Kotlin and Material 3.

[![Download APK](https://img.shields.io/badge/Download-APK-7454C7?style=for-the-badge&logo=android&logoColor=white)](https://github.com/alroy214/Pointify/releases/latest)
[![Preview releases](https://img.shields.io/badge/Explore-Preview-316B79?style=for-the-badge&logo=github&logoColor=white)](https://github.com/alroy214/Pointify/releases)

[![Latest main release](https://img.shields.io/github/v/release/alroy214/Pointify?style=flat-square&color=7454C7&label=Main)](https://github.com/alroy214/Pointify/releases/latest)
[![Android](https://img.shields.io/badge/Android-15%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#compatibility)
[![CI](https://img.shields.io/github/actions/workflow/status/alroy214/Pointify/checks.yml?branch=main&style=flat-square&label=Checks)](https://github.com/alroy214/Pointify/actions/workflows/checks.yml)
[![Root](https://img.shields.io/badge/Root-not%20required-6582A0?style=flat-square)](#compatibility)

[Features](#features) · [Compatibility](#compatibility) · [Downloads](#downloads) · [Development](#development)

</div>

## Meet Pointify

Give your mouse pointer a personal touch, without drawing a second cursor over the screen. Pointify uses Samsung's native pointer customization APIs where the firmware exposes them. Android renders the actual cursor; Pointify provides the design studio.

The project is experimental. Native OEM support varies between devices and firmware versions.

## Features

| | |
| :--- | :--- |
| **Pointer studio** | Fine-tune shape, fill, outline, size, transparency and the precise click point. |
| **Curated designs** | Explore Windows-style, Samsung DeX, iOS-inspired and original studio pointers. |
| **Personal library** | Save designs, keep favorites and import your own images. |
| **Adaptive interface** | Material 3 layouts for phones, tablets and wider windows, with custom app colors and layout controls. |
| **Display profiles** | Save separate tablet and external-display size preferences; select the reference display before applying. |
| **Native control** | Apply or restore the system pointer. Optionally reapply your last pointer on boot. |

### In development

The [linked studio navigation preview](https://github.com/alroy214/Pointify/pull/9) adds a continuous overview, animated navigation, expandable sections, and suggested interface themes. These changes are available in the signed Preview channel; they are not yet part of the main release.

## Compatibility

| Environment | Status |
| :--- | :--- |
| Android 15+ (API 35+) | Minimum supported Android version |
| Samsung Galaxy with native pointer APIs | Primary target; firmware-dependent |
| Samsung DeX / external displays | Reference-display size profiles; independent live scaling is not yet supported |
| Samsung Multi Control | Physical-device validation remains ongoing |
| Non-Samsung Android / AOSP | Native apply not currently supported |
| Root, LSPosed, Accessibility | Not required for the Samsung-native implementation |

Pointify can still preview and save designs when native apply is unavailable. Samsung currently accepts one global cursor bitmap through the implemented engine, so separate stored profiles do not mean separate simultaneous cursors.

## Downloads

Choose the channel that suits you. Both channels are experimental, and the main channel is the recommended starting point.

| Channel | Application ID | Get the APK |
| :--- | :--- | :--- |
| **Main** · 0.2.2 | `com.alroy.pointify` | [Download signed APK](https://github.com/alroy214/Pointify/releases/download/v0.2.2/Pointify.0.2.2.apk) |
| **Preview** · 0.2.3 Preview 67 | `com.alroy.pointify.preview` | [Download signed Preview APK](https://github.com/alroy214/Pointify/releases/download/pointify-stable-preview-47714374719-2/Pointify.0.2.3.Preview.67.apk) |

Main and Preview can be installed side by side. Each uses its own permanent signing certificate; updates within a channel use the same certificate. Older debug-signed previews may require a one-time uninstall before switching to the permanently signed channel. Back up important designs before uninstalling.

For newer builds, see [Releases](https://github.com/alroy214/Pointify/releases). Choose a **permanently signed** Preview, not a legacy debug-signed build. Release assets include checksums where provided.

## Privacy by design

- No internet permission, analytics or cloud upload.
- No Accessibility service, pointer overlay or mouse event interception.
- No persistent background service. The optional boot receiver uses `RECEIVE_BOOT_COMPLETED`.
- Imported images and design preferences remain in the app's private storage.

## Development

**Stack:** Kotlin · Jetpack Compose · Material 3 · DataStore

Build requirements: JDK 17, Android SDK 35, Gradle 8.11.1.

```sh
gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

Run instrumentation tests with an Android 15+ emulator or connected device:

```sh
gradle :app:connectedDebugAndroidTest
```

| Project resources | |
| :--- | :--- |
| [Roadmap](docs/ROADMAP.md) | Native support, multi-display research and future work |
| [Verification](docs/VERIFICATION.md) | Build checks and physical-device validation |
| [Changelog](CHANGELOG.md) | Development history |
| [Contributing](CONTRIBUTING.md) | PR and review policy |
| [Signing](docs/SIGNING.md) · [Preview signing](docs/PREVIEW_SIGNING.md) | Distribution and certificate verification |
| [Report an issue](https://github.com/alroy214/Pointify/issues) | Bugs, compatibility reports and suggestions |

## Credits

Developed by [Eitan Alroy](https://github.com/alroy214). Informed by the independent CustomCursor and OpenMouse investigations; launcher artwork comes from CustomCursor. Pointer designs are original. Built on the Android and Jetpack Compose ecosystems.

## License

The project is publicly visible for review; a project-wide license has not yet been approved. See [NOTICE](NOTICE) and [third-party notices](THIRD_PARTY_LICENSES.md). Dependencies retain their respective licenses.

<div align="center">

<sub>Pointify · Native by design.</sub>

</div>
