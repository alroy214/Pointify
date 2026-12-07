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

BoM 35.2.0 failed CI (Auth 25.0.0, Kotlin metadata 2.4 versus compiler 2.2). Pin BoM 34.17.0 (Auth 24.2.0, Firestore 26.5.0, App Check Play Integrity 19.4.0) as a compatibility candidate; verify CI before acceptance. No metadata-check bypass or root toolchain upgrade. Revisit the pin before release.
