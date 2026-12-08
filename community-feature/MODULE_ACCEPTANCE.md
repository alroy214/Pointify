# 26.3 — isolated feature module acceptance (2026-12-08)

Scope defined in issue #26: reusable Compose feature library, mock repository, isolated UI/state/domain contracts for gallery, preview, loaded-page search and publication. Main navigation, native renderer/importer, live host wiring and production are 26.4, not this scope.

| Deliverable | Implementation/evidence |
| --- | --- |
| Reusable Android library (not an app) | community-feature; isolated Gradle build, no application ID or standalone APK |
| Gallery and state | CommunityGallery, GalleryState, CommunityViewModel, bounded paging, ordering and loaded-page search |
| Test repository | InMemoryGalleryRepository; isolated tests without live credentials |
| Detail and preview | CommunityDesignDetails and injected preview callback; no automatic apply |
| Publication | CommunityPublishForm, PublicationDraft, PublicationCoordinator; source/consent reset and explicit reconciliation stages |
| Additional reusable UI | account/session route, social panel, own publications panel, typed repository contracts |
| Adapter separation | firebase-adapter; named environment, live TLS checks, debug-only demo entry; Auth/Firestore SDK emulator acceptance |
| Verification | [library CI](https://github.com/alroy214/Pointify/actions/runs/47957750130) and [Android SDK integration CI](https://github.com/alroy214/Pointify/actions/runs/47957750207) both passed for c914ab88ab53c656cd6b87277eda77348aefd375; docs-only subsequent commits do not change tested code |

## Size evidence

Library CI inventory printed 54,412,299 bytes across 123 rows. Deduplicating by resolved component and filename (three repeated rows) yields 120 distinct entries totaling 52,552,188 bytes (~50.1 MiB). This is compressed input archives including shared host dependencies, not APK growth, installed size or download size. Firebase Auth archive 1,293,997 bytes; Firestore 2,212,347 bytes. The resolved list includes firebase-appcheck-interop (4,997 bytes), a transitive interface, not a configured App Check provider or enforcement; no explicit App Check provider, Play Integrity, Firebase Analytics, Storage or Functions archive was found in this inventory. This is not proof of final host SDK behavior. Measure same baseline/variant/shrinker/signing with paired APKs after integration. Review actual APK delta before release.

## Remaining integration boundaries

Actual native renderer, preview content and import/export, source revision and attribution, host navigation and lifecycle, responsive UI/accessibility, final signed manifest/DEX/config/network behavior and on-device acceptance remain unverified. Loaded-page search is not server full-text search. Public policy and activation are separate gates. Issue #23 is closed; #13 and #24 were still open at this review, so no host merge or APK. Keep feature freeze; complete integration in 26.4 after prerequisites. No new feature work or CI rerun for this documentation-only closure.
