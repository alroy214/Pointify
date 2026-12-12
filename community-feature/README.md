# Pointify Community feature library

A reusable Android library, not a second app or sandbox. Standalone Gradle settings allow isolated development without changing the root project's settings or app module. Align the plugin/SDK versions with Pointify at integration time and include the library in the root build after #23/#24. The feature library has no application ID or standalone distribution. The separate Firebase adapter includes Auth and Firestore SDKs; no root-app navigation wiring or production release artifacts.

Initial increment: typed gallery model, repository contract, locally loaded page filtering, owner ignore filtering and state-hoisted Material 3 gallery composable with string resources. Gallery and details now expose injected preview slots, stable selection with ignore/missing-design checks, loading/error presentation, and explicit local-preview/report callbacks. The shared studio renderer and validated native import still need integration. Paging, publication transport and Firestore repositories were implemented in later increments below. Do not duplicate the native pointer geometry or treat a callback as a download/apply operation. No full-catalog search claim. The feature's in-memory repository is network-free; the separate adapter can access explicitly configured Firebase.

From repository root with the same Android SDK/Gradle versions as Pointify:
```sh
gradle -p community-feature testDebugUnitTest lintDebug assembleDebug
```
The Android build must be verified before integration.

Social increment: state-hoisted star/comment controls, creator profile presentation and typed repository contract. No client-set counter or acting UID; authenticated adapters must enforce atomic votes, ownership, bounded pages and ignore policy. The current panel expects one bounded comment page. It emits requests only; the later Firebase adapter implements social persistence and session handling; trusted moderation remains restricted to the demo rehearsal and manual operator review.

## Catalog and social persistence adapter

The separate `firebase-adapter` depends on this feature library and implements server-only Firestore page queries, category/popularity sorting, cursor binding to repository/session/query, creator lookup, bounded ignore list scanning, social read/write, atomic desired-state stars and private reports. No persistent disk cache, no automatic fallback, no device attestation, no app integration. In-memory cache configuration is set at adapter construction; construct once per Firebase app before any Firestore use. Every operation derives UID from Auth; server rules are the security boundary. Profile lookups add reads and may be missing; the current fallback is creator UID. Pagination is not a globally consistent snapshot under concurrent changes; deduplicate by ID in the UI. Comment reads are one bounded page. User-visible error handling, lifecycle/session cancellation, publication/import, trusted moderation and live emulator adapter tests remain. Unit tests cover pure input guards only; Android build success is not a live backend test.

## Transfer and screen state

Typed transport pointer range and byte-size checks, defensive copies, draft slot creation, icon upload, publish/hide and published download are implemented as explicit operations in the isolated repository. A failed upload can leave a draft; recover using the known slot, never blindly retry creation or publish partial data. Native image decoding/normalization and current local design consent must be performed by the future studio adapter before upload or preview/import. No remote design is automatically applied. ViewModel coordinates bounded paging, deduplication, filters, details/social actions, publication consent reset, cancellation and explicit session reset. UI wiring and lifecycle tests remain; no main-app navigation. Network exceptions are represented by a generic failure state; no fallback to demo data. Firebase SDK pending writes/cancellation and account switching require integration tests. No live Firestore deployment or device verification.

## Account screen and session lifecycle

Account panel emits explicit email/Google sign-in, verification, reset and sign-out actions with busy/generic-error states. Password is masked, not saved, and cleared on submission. Host still must connect this panel to serialized Auth operations. Firestore repository is bound to the UID present at construction and has an explicit closeSession guard; this is a local lifecycle defense, not server authorization or cancellation of pending SDK writes. Configure memory-only Firestore cache before first use, coordinate teardown/recreation on account switching, and test physical-device SDK behavior before integration. Added a bounded in-memory catalog implementation and ViewModel unit tests for pagination, cancellation/reset, selection/stars/back, and publication consent. No app wiring or deployment.

## Account controller and Firebase session binding

CommunityAccountController serializes auth actions, reconciles the current identity, exposes generic error/busy/message states and emits identity changes. CommunityAccountRoute binds the panel to it. FirebaseAccountGateway delegates to the named Firebase Auth adapter and resolves Activity on demand. FirebaseCommunitySession closes the previous repository and clears screen state on identity changes; explicit open creates a new repository for a verified identity, not an authorization grant. Firestore memory cache configuration is performed once per SDK instance, before first use; all reads request server data. Host must own the controllers, observe external Auth changes (call syncIdentity on resume/change), close the session on exit, and supply current Activity and valid Preview configuration. Already submitted SDK requests cannot be assumed cancelled by UI cancellation; physical-device testing still needed. No account secrets, persistent app cache, live deployment or root-app changes. Added three fake-gateway controller tests.

## Android SDK integration test

Dedicated instrumentation test uses two admitted, verified demo email accounts and one unadmitted account seeded by the local Auth/Firestore emulators. It exercises the actual repository: draft visibility, publication, catalog, download, idempotent stars, comment write/delete, report, denied admission, hide and closed session. Local-only HTTP is enabled in debug/test manifests, never release. The internal demo seam accepts only the demo project and exact emulator Firestore endpoint. The separate CI workflow runs on explicit harness changes only; no main app build, live credentials, real deployment or production test. SDK integration remains unverified until the workflow succeeds. Official guidance: https://firebase.google.com/docs/emulator-suite/connect_auth and https://firebase.google.com/docs/emulator-suite/connect_firestore .

## Pre-integration safety improvements

Bounded session-local display-name cache (100 entries, 60 seconds, monotonic clock). Every gallery/social data query still uses server reads; never cache access grants, private reports or payloads. Cache clears on repository close; names can briefly be stale. PNG structure/CRC, static-only, maximum 512x512 and 50 KiB, Android decode and nonempty-alpha checks now precede upload and follow download. Native studio import/normalization still required before saving or applying. No cache or image checks are a security boundary for arbitrary clients.

## Feature freeze: integration boundary

OwnPublicationsRepository/Controller/Panel show the user's bounded ten-slot list, distinguish draft/published/hidden and confirm terminal hiding. The host can attach My designs via the gallery callback. CommunityStudioBridge is the explicit local studio boundary; no implementation touches the main app. PublicationCoordinator resolves the reviewed local source and orders draft creation, optional icon upload, then publish, stops on failure and returns the exact stage/known draft ID so the host can reconcile My designs rather than retry blindly. Preview downloads and delegates only to validated preview, never auto-applies. The host must implement reviewed-revision checks, source selection, explicit save/apply, publication result UI and lifecycle ownership. Typed connection/access/quota errors apply to the own-publications list; other failure handling remains generic. Hidden slots remain terminal until trusted cleanup. No automatic resumption of partial upload. No feature expansion until existing integration/security tests and live Preview gates are verified.

The pre-integration acceptance checklist is in [INTEGRATION_GATE.md](INTEGRATION_GATE.md). `:firebase-adapter:communityDependencyInventory` reports resolved compressed library artifacts; this is not APK overhead. Exact incremental APK bytes require paired release builds after wiring and shrinker evaluation.


Isolated module acceptance: [MODULE_ACCEPTANCE.md](MODULE_ACCEPTANCE.md). Physical-device acceptance: [DEVICE_ACCEPTANCE.md](DEVICE_ACCEPTANCE.md). Native host integration remains separate.
