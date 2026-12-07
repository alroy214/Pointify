# Pointify Firebase setup / 26.11

Two owner-created projects and Android registrations are confirmed by the exported client configuration files. Production Spark was visible in the console; Preview Spark and both projects' billing/Analytics settings still require readback. Original JSON files are stored privately in Drive, not committed. App/project/sender IDs below are public client identifiers, not admin credentials.

| Environment | Project ID | Android package |
| --- | --- | --- |
| Production | pointify-community | com.alroy.pointify |
| Preview | pointify-community-preview | com.alroy.pointify.preview |

## Client integration

The isolated `community-feature/firebase-adapter` Android library contains the environment allowlist, explicit named FirebaseApp bootstrap, Play Integrity provider and environment tests. Firebase BoM 34.17.0, Auth, Firestore and App Check only. No Analytics, Storage, Functions, debug attestation provider, admin key or real API key. The root app does not depend on the adapter yet.

Supply the exact environment's exported client config at future build/integration time via a reviewed configuration path. Do not commit google-services.json to this public repository. Existing preview builds use the pointifyPreview Gradle property, not a separate permanent product flavor. Select the configuration using that property and actual applicationId, not debug/release alone. Do not use a default FirebaseApp or automatically switch projects. No live initialization until explicit opt-in and pilot approval. Before any integration, inspect merged manifests, SDK initialization/network behavior, and local offline regressions. The environment check is not a security boundary; Firestore rules and App Check enforcement remain mandatory.

## Manual console sequence

1. Verify both projects show Spark with no billing account and Analytics disabled. Do not activate Storage or paid services.
2. Obtain SHA-256 fingerprints of the actual distributed signing certificates (Production and permanently signed Preview, not temporary CI debug candidates). Register each in its own project. Never share private signing keys.
3. Choose Auth provider and Firestore Standard free-tier region; review location before creating databases. Prefer Preview first, deny access until reviewed rules and config/community.enabled=false are installed. No public signups or admission.
4. Deploy reviewed rules and indexes to explicit Preview project only after database creation and target confirmation. Verify deny-by-default and kill switch. Production stays closed.
5. Register Play Integrity in App Check for each app. For exclusively outside-Play distribution, Google's documented recommendation is PLAY_RECOGNIZED not required, LICENSED not required, device integrity required. Keep default one-hour TTL initially. Verify actual distributed signatures, supported devices and quotas before enforcement; rooted/unlocked devices may be denied. No bypass, debug token or fallback on distributed builds.
6. Test Preview using authorized devices and separate accounts. Review metrics and enable enforcement only after confirmed legitimate requests. Keep production disabled until the independent launch gate.

## Verification

```sh
gradle -p community-feature :firebase-adapter:testDebugUnitTest :firebase-adapter:lintDebug :firebase-adapter:assembleDebug
```

No live calls, deploy, console changes or claims of successful attestation from unit/build tests.

References:
- https://firebase.google.com/docs/projects/multiprojects
- https://firebase.google.com/docs/android/setup
- https://firebase.google.com/docs/app-check/android/play-integrity-provider

### Kotlin compatibility

BoM 35.2.0 failed CI (Auth 25.0.0, Kotlin metadata 2.4 versus compiler 2.2). Pin BoM 34.17.0 (Auth 24.2.0, Firestore 26.5.0, App Check Play Integrity 19.4.0) with successful isolated [CI verification](https://github.com/alroy214/Pointify/actions/runs/47938434762). No metadata-check bypass or root toolchain upgrade. Revisit the pin before release.

## Verified signing certificate registry (2026-12-08)

| Environment | Firebase Android app ID | Certificate SHA-256 |
| --- | --- | --- |
| Production | `1:126929205844:android:7da7895735c10e24058bc1` | `89:38:87:1D:E7:0E:E2:BC:DF:DE:73:D6:B8:8B:96:48:E0:4B:82:1C:79:AC:C9:73:0A:E2:8F:5D:CF:2C:5A:E9` |
| Preview | `1:124314541334:android:84676963672f6145518437` | `5E:D9:EC:95:92:FE:C3:00:42:BA:E9:B5:76:12:0D:70:52:B0:AC:DF:48:7F:5D:33:D4:0B:97:83:0F:E4:40:FA` |

Source APKs: [Production v0.2.5](https://github.com/alroy214/Pointify/releases/tag/v0.2.5) and [permanently signed Preview PR #30](https://github.com/alroy214/Pointify/releases/tag/pointify-pr-30-47935467378-1). [CI run 47938767299](https://github.com/alroy214/Pointify/actions/runs/47938767299) successfully verified both APK signatures and exact package IDs using apksigner and aapt. These are public signing certificate fingerprints, not APK digests or private keys. Do not substitute temporary debug certificates or interchange environments. Reverify when distribution signing changes.

Console registration: pending owner confirmation; no independently verified registration or enforcement yet. Use the matching [Production](https://console.firebase.google.com/project/pointify-community/settings/general) or [Preview](https://console.firebase.google.com/project/pointify-community-preview/settings/general) project settings. No API keys or private signing material belong in this registry.
