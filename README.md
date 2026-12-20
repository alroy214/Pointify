<div align="center">

<img src="https://raw.githubusercontent.com/alroy214/Pointify/f6414801365c97d1a8fada99cf14654a995a4e73/docs/assets/pointify-repo-banner.svg" alt="Pointify: native pointer studio for Android" width="100%">

**Make the system pointer your own.**

Design your mouse pointer on Android. Apply it system-wide on compatible Samsung Galaxy devices, with no root or overlay needed.

**[Get the latest stable release](https://github.com/alroy214/Pointify/releases/latest)** · [Find a test APK](#downloads)

[![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#compatibility)
[![Root](https://img.shields.io/badge/Galaxy-root%20not%20required-6582A0?style=flat-square)](#compatibility)

[Features](#features) · [Cursor gallery](#cursor-gallery) · [Downloads](#downloads) · [Compatibility](#compatibility) · [Development](#development)

</div>

## Meet Pointify

Start with a preset, customize the shape and click point, then save it to your library. Pointify changes the actual system pointer on supported setups; it does not draw a second pointer over your apps.

**Just want to design?** The studio and local library also work on other Android devices. For system-wide Apply, check [compatibility](#compatibility) before installing a companion.

## Features

| Feature | Description |
| :--- | :--- |
| Pointer studio | Customize shape, fill, outline, size, transparency and click point. |
| Curated collections | Explore Windows-style, Samsung DeX, iOS-inspired and studio designs. |
| Personal library | Create, edit and favorite saved pointers. Save updates the selected design; Save as new creates a separate design. |
| Portable designs | Import, export and share validated `.pointify` designs, including custom images. |
| Adaptive interface | Material 3 layouts for phones, tablets and wide windows, with configurable themes, colors and layout. |
| Display sizing | Set tablet and external-display size preferences. The stable app uses one system pointer; it does not keep independently sized pointers on both displays at once. |
| Native control | Apply, temporarily preview for five seconds, or restore the system pointer; optionally reapply the last request after reboot. |
| Local controls | Reset app preferences without deleting designs, or factory-reset Pointify with confirmation. |

## Cursor gallery

### Featured cursors

| **Neon Edge** | **Amethyst** | **Phantom** |
| :---: | :---: | :---: |
| <a href="docs/featured-gallery-previews/neon-edge.md"><img src="https://raw.githubusercontent.com/alroy214/Pointify/28213d04e15bb4f7dad52f7085e2c093495a2076/docs/cursors/neon-edge.svg" alt="Neon Edge pointer" width="78"></a> | <a href="docs/featured-gallery-previews/amethyst.md"><img src="https://raw.githubusercontent.com/alroy214/Pointify/28213d04e15bb4f7dad52f7085e2c093495a2076/docs/cursors/amethyst.svg" alt="Amethyst pointer" width="78"></a> | <a href="docs/featured-gallery-previews/phantom.md"><img src="https://raw.githubusercontent.com/alroy214/Pointify/6bc85b3b5ac3a2c940457a23127b8f456fcd0ec8/docs/cursors/phantom.svg" alt="Phantom pointer" width="78"></a> |
| [Download](https://raw.githubusercontent.com/alroy214/Pointify/28213d04e15bb4f7dad52f7085e2c093495a2076/docs/cursors/neon-edge.pointify) | [Download](https://raw.githubusercontent.com/alroy214/Pointify/28213d04e15bb4f7dad52f7085e2c093495a2076/docs/cursors/amethyst.pointify) | [Download](https://raw.githubusercontent.com/alroy214/Pointify/6bc85b3b5ac3a2c940457a23127b8f456fcd0ec8/docs/cursors/phantom.pointify) |

<!-- community-gallery:begin -->
### Latest from the Community

| **Fire** | **Neon Alien** | **Unicorn** |
| :---: | :---: | :---: |
| <a href="docs/community-gallery-previews/cursor-c257ce90c6e3e3ea34d8fb3ed01f5c8aba08475ece19909b736741241e3c72e3.md"><img src="https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-c257ce90c6e3e3ea34d8fb3ed01f5c8aba08475ece19909b736741241e3c72e3.png" alt="Fire cursor" width="78"></a> | <a href="docs/community-gallery-previews/cursor-56f0aa59b06f5ba84cce6df9264c9c1b9d4c2b12542dc51fd2603ac18a118407.md"><img src="https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-56f0aa59b06f5ba84cce6df9264c9c1b9d4c2b12542dc51fd2603ac18a118407.png" alt="Neon Alien cursor" width="78"></a> | <a href="docs/community-gallery-previews/cursor-6866a9ee8f1b561fbe46feadf6e38cc2077c1e8841f77ff278a4ca202b01c594.md"><img src="https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-6866a9ee8f1b561fbe46feadf6e38cc2077c1e8841f77ff278a4ca202b01c594.png" alt="Unicorn cursor" width="78"></a> |
| [`pixel_mouse_6253`](docs/community-cursor-library/creators/pixel_mouse_6253/) | [`pixel_mouse_6253`](docs/community-cursor-library/creators/pixel_mouse_6253/) | [`pixel_mouse_6253`](docs/community-cursor-library/creators/pixel_mouse_6253/) |
| [Download](https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-c257ce90c6e3e3ea34d8fb3ed01f5c8aba08475ece19909b736741241e3c72e3.pointify) | [Download](https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-56f0aa59b06f5ba84cce6df9264c9c1b9d4c2b12542dc51fd2603ac18a118407.pointify) | [Download](https://github.com/alroy214/Pointify/releases/download/community-gallery/cursor-6866a9ee8f1b561fbe46feadf6e38cc2077c1e8841f77ff278a4ca202b01c594.pointify) |
<!-- community-gallery:end -->

Download a `.pointify` file and choose **Import design** in the app to add it to your library.

[Browse the complete community cursor gallery](docs/community-cursor-library/)

## Getting started

1. Browse a collection or start a new design.
2. Customize the pointer, including its hotspot (the precise click location).
3. On compatible Samsung firmware, choose Preview to try the native pointer for five seconds, or Apply to keep it. Cancel and the remaining time appear beside Preview in Customize.
4. Save it to your library with Save or Save as new. Saving and applying are separate actions. Selecting a library design or leaving Customize without applying does not replace the Home pointer.
5. Use Restore to return to the system default.
6. Import designs from the library or editor; Export, Share and Remove appear for saved designs.

## Downloads

| Build | Who should install it | Where to get it |
| :--- | :--- | :--- |
| **Stable** (`com.alroy.pointify`) | Most users, including supported Enabler setups. | [Open the latest signed release](https://github.com/alroy214/Pointify/releases/latest) and choose the `.apk` under **Assets**. |
| **PR Preview** (`com.alroy.pointify.preview`) | Testers verifying a specific change. | [Download final #95 Preview 778](https://github.com/alroy214/Pointify/releases/tag/pointify-pr-95-49677469474-1), or use the signed release linked from the PR you want to test. Check the PR number; a higher number does not mean it contains the changes from another PR. |

PR Preview installs alongside Stable with its own signing certificate; it does not update the stable app. Export important designs before switching builds or replacing an old debug-signed installation.

Verify each published APK against the SHA-256 file in its release. When updating an existing PR Preview, use a newer signed APK with the same application ID and certificate. New Preview builds use a global build number across PRs; gaps are normal, and a higher build number does not imply a combined feature set.

**CI candidates are not signed distribution releases.** A green PR check can produce a candidate APK or ZIP signed with the CI/debug key; do not install that over an existing permanently signed build. Use the published APK asset from the Releases page for manual testing.

### Planned in-app update channels

The following describes the intended direct-distribution updater, not a promise that every channel is already live. After the update ships, **Settings → App updates** will offer:

- **Stable:** the default; looks for signed `vX.Y.Z` releases.
- **Main Preview:** development releases tagged `main-preview-vX.Y.Z`. This channel updates the same installation as Stable and uses the same signing certificate. Switching channels does not downgrade the installed app.
- **Custom:** a user-selected public HTTPS release manifest for the direct build. It is a source, not another Pointify edition. Do not put private credentials in the URL.

PR Preview remains separate from Main Preview. Main Preview is only announced as available once a signed release and its channel metadata have been verified. Switching channels or changing a custom source must refresh the release information before offering installation; an older version is never offered as an upgrade. Review the release notes, then choose Update now and confirm the Android installer. Canceling installation must not be treated as a successful update.

The planned Galaxy Store build (`-gx`) has no GitHub or custom updater and uses the store for its updates. No channel installs an APK silently.

### Pointify Enabler: when do I need it?

<p><a href="enabler/README.md"><img src="enabler/app/src/main/res/drawable-xxxhdpi/pointify_icon_artwork.webp" alt="Pointify Enabler icon" width="52"></a></p>

**Want to use Pointify on a non-Samsung device?** Pointify Enabler is an add-on for rooted devices that lets you change the system pointer.

Already running **Vector (API 102)**? Use Enabler v3 with the official signed Pointify app or official signed Preview. [Latest Enabler releases](https://github.com/alroy214/Pointify/releases?q=%22Independent+Enable+release%22&expanded=true) · [Compatibility and setup](enabler/README.md)

**On a compatible Samsung Galaxy**, install Pointify only. No root or Enabler needed.

*tested only on Pixels*

## Compatibility

| Environment | Support |
| :--- | :--- |
| Android 10+ (API 29+) | Application installation and design studio |
| Samsung Galaxy | Native Apply and Restore on firmware exposing the compatible OEM API |
| Samsung DeX and external displays | Reference-display size settings |
| Samsung Multi Control | Native system pointer where supported by firmware |
| Non-Samsung Android | Design studio and local library; for system-wide Apply, check [Enabler compatibility](enabler/README.md) |
| Root and Accessibility | Not required for the studio or the compatible Samsung native path; Enabler requires an existing working Vector setup |

Wallpaper-derived colors require Android 12 or newer. Manual themes remain available on earlier Android versions.

The native engine applies one system-wide pointer. Separate size preferences do not create simultaneous independent pointers on different displays. Preview requests rollback to Pointify's last submitted pointer or the system default; it cannot read back arbitrary third-party pointers. Force-stopping or abruptly killing the app may interrupt rollback.

## Privacy

The current stable release does not use analytics, an accessibility service, or a pointer overlay. Designs and imported images stay in private app storage unless you choose to export or share them. This describes the stable release, not experimental Preview work.

Community is not in the stable release. See the [privacy policy](PRIVACY.md).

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

