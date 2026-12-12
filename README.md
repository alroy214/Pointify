<div align="center">

<img src="docs/assets/pointify-banner.svg" alt="Pointify · Your cursor. Your style." width="100%">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="Pointify app icon" width="80">

**Make the system pointer your own.**

Native mouse pointer customization for Samsung Galaxy, built with Kotlin and Material 3.

[![Download APK](https://img.shields.io/badge/Download-APK-7454C7?style=for-the-badge&logo=android&logoColor=white)](https://github.com/alroy214/Pointify/releases/latest)
[![Preview releases](https://img.shields.io/badge/Explore-Preview-316B79?style=for-the-badge&logo=github&logoColor=white)](https://github.com/alroy214/Pointify/releases)

[![Release](https://img.shields.io/github/v/release/alroy214/Pointify?style=flat-square&label=Main&color=7454C7)](https://github.com/alroy214/Pointify/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#compatibility)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF?style=flat-square&logo=kotlin)](#development)
[![Root](https://img.shields.io/badge/Root-not%20required-6582A0?style=flat-square)](#compatibility)

[Features](#features) · [Downloads](#downloads) · [Compatibility](#compatibility) · [Development](#development)

</div>

## Meet Pointify

Pointify is a mouse pointer design studio that uses Samsung's native pointer interface. Instead of drawing a second cursor over other apps, it lets Android render the actual pointer.

## Features

| Feature | Description |
| :--- | :--- |
| Pointer studio | Customize shape, fill, outline, size, transparency and click point. |
| Curated collections | Explore Windows-style, Samsung DeX, iOS-inspired and studio designs. |
| Personal library | Create, edit and favorite saved pointers. Save updates the selected design; Save as new creates a separate design. |
| Portable designs | Import, export and share validated `.pointify` designs, including custom images. |
| Adaptive interface | Material 3 layouts for phones, tablets and wide windows, with configurable themes, colors and layout. |
| Display sizing | Separate tablet and external-display size preferences, applied using a selected reference display. |
| Native control | Apply, temporarily preview for five seconds, or restore the system pointer; optionally reapply the last request after reboot. |
| Local controls | Reset app preferences without deleting designs, or factory-reset Pointify with confirmation. |

## Getting started

1. Browse a collection or start a new design.
2. Customize the pointer, including its hotspot (the precise click location).
3. On compatible Samsung firmware, choose Preview to try the native pointer for five seconds, or Apply to keep it. Cancel and the remaining time appear beside Preview in Customize.
4. Save it to your library with Save or Save as new. Saving and applying are separate actions. Selecting a library design or leaving Customize without applying does not replace the Home pointer.
5. Use Restore to return to the system default.
6. Import designs from the library or editor; Export, Share and Remove appear for saved designs.

## Downloads

| Channel | Application ID | APK |
| :--- | :--- | :--- |
| Stable | `com.alroy.pointify` | [Latest signed release](https://github.com/alroy214/Pointify/releases/latest) |
| PR Preview | `com.alroy.pointify.preview` | [Preview releases](https://github.com/alroy214/Pointify/releases) |

Stable and PR Preview can coexist and have separate permanent signing certificates. Install updates within the same channel. Releases include SHA-256 checksums. Legacy debug-signed installations may require a one-time migration; export important designs first.

**CI candidates are not signed distribution releases.** A green PR check can produce a candidate APK or ZIP signed with the CI/debug key; do not install that over an existing permanently signed build. Use the published APK asset from the Releases page for manual testing.

### Planned in-app update channels

The following describes the intended direct-distribution updater, not a promise that every channel is already live. After the update ships, **Settings → App updates** will offer:

- **Stable:** the default; looks for signed `vX.Y.Z` releases.
- **Main Preview:** development releases tagged `main-preview-vX.Y.Z`. This channel updates the same installation as Stable and uses the same signing certificate. Switching channels does not downgrade the installed app.
- **Custom:** a user-selected public HTTPS release manifest for the direct build. It is a source, not another Pointify edition. Do not put private credentials in the URL.

PR Preview remains separate from Main Preview. Main Preview is only announced as available once a signed release and its channel metadata have been verified. Switching channels or changing a custom source must refresh the release information before offering installation; an older version is never offered as an upgrade. Review the release notes, then choose Update now and confirm the Android installer. Canceling installation must not be treated as a successful update.

The planned Galaxy Store build (`-gx`) has no GitHub or custom updater and uses the store for its updates. No channel installs an APK silently.

## Compatibility

| Environment | Support |
| :--- | :--- |
| Android 10+ (API 29+) | Application installation and design studio |
| Samsung Galaxy | Native Apply and Restore on firmware exposing the compatible OEM API |
| Samsung DeX and external displays | Reference-display size settings |
| Samsung Multi Control | Native system pointer where supported by firmware |
| Non-Samsung Android | Design studio and local library; native system-wide Apply is Samsung-specific |
| Root and Accessibility | Not required |

Wallpaper-derived colors require Android 12 or newer. Manual themes remain available on earlier Android versions.

The native engine applies one system-wide pointer. Separate size preferences do not create simultaneous independent pointers on different displays. Preview requests rollback to Pointify's last submitted pointer or the system default; it cannot read back arbitrary third-party pointers. Force-stopping or abruptly killing the app may interrupt rollback.

## Privacy

The native studio has no analytics, accessibility service, pointer overlay or persistent background service. Settings offers an optional manual and opt-in scheduled update checks using GitHub release metadata; downloads and installation remain user-controlled. Designs and imported images stay in private app storage. Files leave the app only when the user chooses to export or share them.

See the [privacy policy](PRIVACY.md). Optional online community and separately distributed privileged support are future projects, not features of this release.

## Development

**Kotlin · Jetpack Compose · Material 3 · DataStore**

Build requirements: JDK 17, Android SDK 37.0, Gradle 9.3.1 and AGP 9.1.1.

```sh
gradle :app:lintDebug :app:testDebugUnitTest :app:assembleRelease
gradle :app:connectedDebugAndroidTest
```

Release builds use R8 and resource shrinking. CI runs lint, unit tests, phone/tablet instrumentation and an optimized APK smoke test; the signing pipeline verifies permanent certificates.

| Documentation | |
| :--- | :--- |
| [Architecture](docs/ARCHITECTURE.md) | Native engine, rendering and state |
| [Profile format](docs/PROFILE_FORMAT.md) | Portable design files |
| [Verification](docs/VERIFICATION.md) | Build and device checks |
| [Roadmap](docs/ROADMAP.md) | Future development |
| [Signing](docs/SIGNING.md) · [Preview signing](docs/PREVIEW_SIGNING.md) | Distribution |
| [Contributing](CONTRIBUTING.md) · [Changelog](CHANGELOG.md) | Project maintenance |

## Credits and licensing

Developed by [Eitan Alroy](https://github.com/alroy214). See [credits](CREDITS.md), [NOTICE](NOTICE) and [third-party licenses](THIRD_PARTY_LICENSES.md) for artwork, research and dependency attribution.

A project-wide license has not been specified. Third-party components retain their respective licenses.

