# Pointify Firebase setup / 26.11

Two owner-created projects and Android registrations are confirmed by the exported client configuration files. Production Spark was visible in the console; Preview Spark and both projects' billing/Analytics settings still require readback. Original JSON files are stored privately in Drive, not committed. App/project/sender IDs below are public client identifiers, not admin credentials.

| Environment | Project ID | Android package |
| --- | --- | --- |
| Production | pointify-community | com.alroy.pointify |
| Preview | pointify-community-preview | com.alroy.pointify.preview |

## Client integration

The isolated `community-feature/firebase-adapter` Android library contains the environment allowlist, explicit named FirebaseApp bootstrap and environment tests. Firebase BoM 34.17.0, Auth and Firestore only. No Analytics, Storage, Functions, debug attestation provider, admin key or real API key. The root app does not depend on the adapter yet.

Supply the exact environment's exported client config at future build/integration time via a reviewed configuration path. Do not commit google-services.json to this public repository. Existing preview builds use the pointifyPreview Gradle property, not a separate permanent product flavor. Select the configuration using that property and actual applicationId, not debug/release alone. Do not use a default FirebaseApp or automatically switch projects. No live initialization until explicit opt-in and pilot approval. Before any integration, inspect merged manifests, SDK initialization/network behavior, and local offline regressions. The environment check is not a security boundary; Firestore rules, explicit membership admission and quota-abuse review remain mandatory.

## Manual console sequence

1. Verify both projects show Spark with no billing account and Analytics disabled. Do not activate Storage or paid services.
2. Obtain SHA-256 fingerprints of the actual distributed signing certificates (Production and permanently signed Preview, not temporary CI debug candidates). Register each in its own project. Never share private signing keys.
3. Choose Auth provider and Firestore Standard free-tier region; review location before creating databases. Prefer Preview first, deny access until reviewed rules and config/community.enabled=false are installed. No public signups or admission.
4. Deploy reviewed rules and indexes to explicit Preview project only after database creation and target confirmation. Verify deny-by-default and kill switch. Production stays closed.
5. Leave App Check enforcement off for Firestore and Authentication. No device attestation, bootloader-state or store-license requirement. Verify supported devices and account admission before enabling the pilot.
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

Console registration: owner confirmed both SHA-256 fingerprints were added on 2026-12-08. Independent console readback and independent runtime sign-in remains pending. Use the matching [Production](https://console.firebase.google.com/project/pointify-community/settings/general) or [Preview](https://console.firebase.google.com/project/pointify-community-preview/settings/general) project settings. No API keys or private signing material belong in this registry.

## 26.11.4 — Preview authentication proposal and verification gate

Initial closed pilot: Firebase Email/Password, administrator-created disposable tester accounts, verified email before manual admission, no registration UI, password reset through Firebase. This is a provisional pilot choice, not a decision about the public release login UX. Keep Production Auth disabled. Email addresses and passwords must never enter Firestore public profiles, logs, or repository files. Existing Firestore `admitted()` checks both the administrator-controlled `config/community.enabled` and `members/{uid}.active`; authentication alone grants no gallery access. The updated rules require `email_verified == true` and an administrator-issued membership expiration timestamp; certain owner-only cleanup operations remain available even when admission is disabled. Verify these intended boundaries separately; do not describe membership gating as a ban on Auth account creation. Client omission of signup UI does not disable the provider's public signup endpoint.

Spark: documented email verification quota 1,000/day, reset 150/day and email-link sign-in 5/day. Avoid SMS (billing required), anonymous sign-in and email-link sign-in in the pilot. Google Sign-In can be evaluated for public release; it requires the SHA-1 of distributed signing certificates, updated OAuth client configuration, and Credential Manager integration, . Do not enable any provider until owner verifies both projects' configuration and agrees to the pilot setup.

Console verification checklist (owner/read-only evidence): each app's exact SHA-256 is shown under SHA certificate fingerprints; Spark is visible on both projects; no linked billing or Analytics. A console URL alone is not proof. Preview only: Authentication > Get started > Sign-in method > Email/Password (not Email link), after approval. Do not create public accounts or enable the community. Verify disabled-by-default database rules, membership controls and quota exposure before live use.

Sources: https://firebase.google.com/docs/auth/limits ; https://firebase.google.com/docs/auth/android/password-auth ; https://firebase.google.com/docs/auth/android/google-signin ; https://firebase.google.com/docs/auth/faq-and-troubleshooting ; https://firebase.google.com/docs/app-check/android/play-integrity-provider .

## Google Sign-In certificate addendum (2026-12-08)

| Environment | Release certificate SHA-1 |
| --- | --- |
| Production | `B6:C2:52:0C:19:54:3F:94:A4:7F:79:4C:11:13:DC:F7:51:FB:FC:80` |
| Preview | `29:59:5D:11:BF:C6:7F:CF:A9:79:0F:4D:C6:C1:FA:47:FA:0F:A8:8A` |

[Signing inspection run 47942247550](https://github.com/alroy214/Pointify/actions/runs/47942247550) succeeded and matched both previously verified SHA-256 pins and package IDs. Preview Email/Password and Google providers are enabled per owner confirmation and screenshot, email link disabled. Preview SHA-1 registration is corroborated by the refreshed exported configuration received on 2026-12-08; Production SHA-1 registration remains unconfirmed. Production Google provider remains disabled. Add fingerprints alongside existing SHA-256, never replace them. Verify refreshed Android OAuth client and web client ID before implementing Credential Manager. No public community activation.

### Refreshed Preview OAuth configuration (2026-12-08)

Validated owner-provided JSON: project `pointify-community-preview`, project number `124314541334`, package `com.alroy.pointify.preview`, Firebase Android app ID `1:124314541334:android:84676963672f6145518437`, Android OAuth client (type 1) with matching package and certificate hash `29595d11bfc67fcfa9790f4dc6c1fa47fa0fa88a`, and web OAuth client (type 3) with matching project-number prefix. Archived privately in Drive as `Pointify - Firebase Preview - google-services - OAuth - 2026-12-08.json`; previous export retained, use new export for future Preview integration. Do not commit raw JSON or API key. Google provider config validated; Credential Manager runtime sign-in and closed-pilot admission remain untested. No Production OAuth config changes or live deployment.

## 26.11.5–6 — Preview Firestore setup and guarded deployment (2026-12-08)

Owner reports creating Firestore in Preview following the Standard, `(default)`, `eur3`, Production-mode instructions. Database settings, empty state and Spark/no billing are not independently read back. Production must remain untouched. Before deployment, confirm the Preview plan and exact database/region in the console, and confirm no members exist and `config/community` is absent or explicitly `enabled: false`. Existing rules deny admitted access if either the switch or membership is missing; owner-only cleanup exceptions are documented above. No test users or admission yet.

On an authorized local checkout of `feature/community-foundation`, with Node and Java and the Firebase CLI login available, run from `community/`:

```sh
npm install --no-audit --no-fund
npm run test:offline
npm test
npm run deploy:preview
```

The last command only prints the plan. After all tests pass, review current Preview rules and indexes (CLI deployment overwrites rules), confirm console settings, log in using the local Firebase CLI, and explicitly run:

```sh
node node_modules/firebase-tools/lib/bin/firebase.js login
npm run deploy:preview -- --confirm pointify-community-preview
```

The wrapper fixes the project, service scope and config path, rejects arbitrary arguments and never passes `--force`. It does not grant IAM permissions, verify billing/database state or make the underlying CLI impossible to invoke directly. No live deploy is part of CI. After deployment, check Rules and Indexes in the Preview console, set `config/community.enabled` (boolean) to false as an administrator if absent, confirm no admitted users, and verify denied unauthenticated/unadmitted operations. Indexes must finish building before queries are tested. No enabling switch or production deployment.

Firebase CLI deployment: https://firebase.google.com/docs/cli ; https://firebase.google.com/docs/firestore/security/get-started ; https://firebase.google.com/docs/firestore/query-data/indexing .

## 26.11.6–7 verification and device-neutral security policy

[Backend verification run 47944227995](https://github.com/alroy214/Pointify/actions/runs/47944227995) passed 18/18 offline tests (including deployment target guards) and 4/4 Firestore demo emulator groups. Live deployment still requires an authorized Firebase session. No service account keys or CLI refresh tokens in GitHub.

Owner decision (2026-12-08): do not require Play Integrity or App Check for Pointify Community. Remove the explicit provider dependency and initialization. Do not register a provider or enable enforcement in either project. Existing SHA-256 certificates remain useful for signing documentation; retain them. Firebase Auth and Firestore Security Rules enforce identity, membership and operation permissions.

Verify signed Preview APKs after integration on both stock and modified devices, with equivalent authorization rules. No root, bootloader or store-license gate. App Check removal is not equivalent to anti-abuse protection: authenticated abusive users can still consume free quota; use closed admission, bounded queries, schema validation, ownership, atomic writes, manual membership revocation, usage monitoring and the community kill switch. Rule limits do not provide robust rate limiting or prevent all quota exhaustion. Before public launch explicitly review this residual risk and acceptable alternatives without device discrimination. No service activation or live console changes in this commit.

## Admission hardening checkpoint

Preview membership documents must include `active: true` and `expiresAt` as a future Firestore timestamp, set only by an administrator. Require a verified email Auth claim; refresh the ID token after verification. This is provider-neutral for the configured email/password and Google identities, not device attestation. No live memberships yet. Existing owner-only cleanup exceptions remain. New emulator coverage checks unverified/missing email claims, missing/malformed/expired membership, unauthorized renewal, kill-switch absence and cleanup during denied admission. Exact-head verification required before deploying. No rate-limit or quota guarantee.

## 26.11.10 — manual quota containment

Admin config/community uses two booleans, enabled and writesEnabled, both initially false. Missing or malformed writesEnabled denies normal writes; read-only mode blocks writes while preserving admitted reads. Owner cleanup and admitted creator hiding are safety exceptions; reports are paused and a support channel is required. Set both false in Preview before any admission, verify the new rules in the demo emulator before deploying. No live configuration changed. Manual usage review and thresholds are documented in OPERATIONS.md; not a hard quota or rate limiter.

## Preview authentication adapter

The read-only quota containment suite passed (run 47946040663). The isolated adapter now implements explicit Google sign-in via Credential Manager and Firebase Auth on the named app, email/password sign-in, email verification/token refresh, reset and sign-out. Pin the exact public Preview web OAuth client ID, not the Android client; Production Google remains disabled. No account creation UI, automatic login, device attestation, API key in Git, or root-app wiring. Google can provision an Auth identity on first login; Firestore still denies unadmitted users. UI must serialize requests, handle cancellation and credential/provider errors without logging tokens, support email/password where Google services are unavailable, and purge community UI/cache on sign-out. Device runtime and account linking are not tested. Source: https://firebase.google.com/docs/auth/android/google-signin .

## 26.11.8 isolated build separation

Preview live settings are supplied only through explicit host integration, not CI or tracked google-services JSON. The emulator fixture uses debug-only factory and local endpoint; release rejects the test constructor and checks the intended named Firebase app and default TLS Firestore endpoint on live paths. CI builds and scans the adapter release AAR. Final host APK merged manifest, signing/config wiring and runtime inspection remain mandatory under integration/device acceptance. No private/admin credentials, CI cloud login or App Check provider.
