# Pointify Community — feature freeze / integration gate

Scope: `feature/community-foundation` only. Do not merge to main, deploy, admit users or distribute a release merely because isolated CI is green.

## Security review

- Server authority: verified email, expiring administrator-set admission, explicit enabled/writesEnabled switches, deny-by-default rules, ownership, exact fields, bounded page sizes, ten slots, paired atomic stars, private reports and ignore preferences. Rules cannot validate decoded images, enforce general per-user rate limits or prevent collusion. Spark exhaustion remains possible. No root/bootloader/store/attestation checks.
- Data transfer: server reads; session-bound UID, defensive copies, static PNG structural/CRC/size/dimension/decoded visibility checks, no automatic pointer application. PNG work off main thread; recheck session after suspension. Cached labels only, short TTL, not authorization. Native importer and source-revision validation still mandatory.
- Account isolation: named Firebase app + exact project/package IDs; no automatic sign-in or gallery admission. Close screen controllers, reset UI, cancel local jobs and close repository on sign-out/identity change. Submitted Firebase writes are not retractable merely by cancelling a coroutine; verify ambiguous completion before retry. No durable community disk cache intentionally configured; verify SDK auth storage, permissions and network behavior at integration.
- Administration: local operator-only, exact Preview or demo target, explicit maintenance closure and UID confirmation, validated immutable execution plan; never run with Production credentials. Rehearsed Auth + Firestore cleanup; live operator IAM, verified support request, retention and review remain gates. Single operator, known schema, bounded scan. No public deletion promise until reviewed live workflow exists.
- Remaining risks: quota abuse by admitted clients, SDK lifecycle and pending writes, public UGC policy/moderation staffing, old downloads cannot be recalled, native parser/image integration, and real-device login. No claim of security certification or global rate limiting.

## Dependency and size review

Direct dependency comparison at the feature branch snapshot: Compose BOM 2025.05.01 and Material3/UI already present in the local app; main has lifecycle-runtime-compose 2.9.0 and coroutines-android 1.10.2. Feature introduces lifecycle-viewmodel-ktx 2.9.1. Adapter adds Firebase BOM 34.17.0 (Auth/Firestore only), Credentials 1.3.0 including Play-services integration, Google ID 1.1.1, coroutines-play-services 1.10.2. No analytics, cloud storage, image ML, App Check or paid backend intentionally added. Google provider is optional, email/password remains alternative. Check resolved transitive graph, licenses, known vulnerabilities and merged manifest before release; direct dependencies alone do not certify these properties.

CI inventory prints resolved compressed AAR/JAR bytes, including overlap with the host and any project artifacts. **Do not treat the aggregate as APK growth.** For actual delta: same main baseline commit, same release variant/ABI/signing/shrinking, compare baseline and integrated APK bytes and DEX/resources with apkanalyzer; exclude test APKs, report raw and download sizes separately. Obtain owner review for material growth rather than arbitrarily inventing a cap. No main build or APK size claim at this stage.

## Ordered integration and acceptance

1. Verify final feature branch library build/lint/unit tests, backend/admin emulator, and latest Android SDK integration on the exact relevant code. Keep single targeted runners, no repeated builds without changes.
2. Confirm Preview Spark/no billing, database region and closed switches, authorization to deploy rules/indexes only to Preview; verify deployment and index readiness. No Production activation.
3. Compare current main after #13/#23/#24, align Gradle/Compose/Lifecycle dependency graph. Add the reusable libraries as modules in a separate integration branch/PR; keep feature disabled by default. Review manifest and release configuration; use correct Preview package/signing/config, no demo endpoint in release use.
4. Implement CommunityStudioBridge against the current local design library/importer and renderer. Bind explicit selection to reviewed design revision; normalize image; reject invalid portable payload; preview only; save/apply requires a separate user action. No local studio dependency on Auth/network.
5. Wire account route, session owner/listeners, gallery/details, My Designs, publish/reconciliation, report/profile/ignore callbacks. Close all session controllers and clear UI on sign-out and lifecycle exit. No automatic background refresh; unknown/partial writes require refresh. Verify UI accessibility, tablet/DeX layouts, generic and typed error UX, offline local studio and cancellation.
6. Compare signed release APK baseline/delta and inspect merged manifest/SDK startup and network traffic. Test stock, rooted/unlocked and custom-ROM supported cases without device gating; Google sign-in where services exist plus email fallback. Test Google provider runtime with exact registered Preview certificate and OAuth client.
7. Review owner-approved operator/contact, sharing license, retention, deletion/support and privacy terms; test actual Preview admission and trusted admin dry run with disposable users. Confirm manual quota monitoring/kill switches and residual abuse exposure.
8. Only after verified acceptance and explicit owner approval: consider public activation and distribution. No billing upgrade or Production changes implied.

## Stop condition

Freeze new features. Current blockers are final CI, live Preview configuration/deployment, actual studio/session/UI integration and owner policy approval. Any defects found are fixes, not new feature scope. Do not claim public readiness from emulator success.

## 26.11.8 build isolation gate

The emulator factory and local endpoint are debug-only sources. Release refuses the test constructor path. Live Auth and Firestore verify exact named app, package, project, app ID and sender; live Firestore requires its default TLS endpoint. CI assembles the adapter release AAR and checks its own manifest/classes for test endpoint, fixture, explicit App Check provider and live API key markers, plus tracked credential filenames and community CI credential injection. Public app/project identifiers are not secrets. This is isolated-module validation, not a scan of a final signed host APK or every transitive library. On integration, repeat the check on final merged manifest, release DEX, runtime dependency graph and build variant config. Never embed admin credentials; a client Firebase API key will be needed for the explicitly enabled live environment and is not an authorization secret. No Production config injection or deployment.


## Acceptance handoff (2026-12-08)

[Module acceptance](MODULE_ACCEPTANCE.md) closes the isolated 26.3 deliverable; native host integration remains 26.4. [Physical-device matrix](DEVICE_ACCEPTANCE.md) defines 26.11.9; all device checks remain unexecuted. Exact-code library and Android emulator runs passed for c914ab88. #23 closed, #13/#24 open at handoff. No host merge or activation.
