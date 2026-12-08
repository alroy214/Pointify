# Community native host integration (#26.4)

Initial build-graph integration from the reviewed isolated module at 5786f3f87dde53fc4d294d5c3c55fe5020cf20de. Stable Main 0.2.17 is the base. No live Firebase configuration or account initialization is added; no server switch is changed. The modules are included only with both `-PpointifyPreview=true` and `-PpointifyCommunityIntegration=true`. Normal production and Preview builds remain unchanged. The first integration CI verifies library tests/lint and the opt-in host optimized APK; the usual matrix remains on normal app and Preview bytes. Do not distribute the opt-in build as a live Community build.

Remaining within #26.4: align resolved dependencies and review merged manifest and startup; implement native CommunityStudioBridge with reviewed source revisions and preview-only import; wire account/session/navigation callbacks and lifecycle; test real host UI, offline local studio, release size and permissions; verify authorized Preview runtime configuration on physical hardware. No production activation, billing upgrade, live admissions, admin credentials or auto-apply. Follow community-feature/INTEGRATION_GATE.md and existing quality standard. The module's standalone build is preserved; host static quality currently covers app/root, not the imported libraries. Extend quality coverage before full integration acceptance without suppressing findings.

## Native studio bridge checkpoint

The opt-in host source set contains a session-owned adapter that lists saved designs using a SHA-256 revision over the existing portable profile, rejects deleted/changed selections, maps native and transport pointer fields, and independently normalizes received images in memory. Downloads emit a preview candidate callback only; neither store mutations nor engine calls are available to this bridge. The host must wire explicit selection/review and eventual save/apply actions separately, and clear candidates on session exit. Oversized local PNGs are rejected by the existing 50 KiB transport limit, not silently resized. Four opt-in JVM tests cover shape and limit round-trips, invalid scalar rejection and revision identity. Actual image/runtime/session/UI acceptance is still pending. No live configuration or activation.

## Host entry checkpoint

The explicit Community integration Preview now has a Settings entry with a closed-community notice and an offline local-design review dialog. It exercises the native bridge against actual saved designs and renders the validated in-memory candidate; no Firebase initialization or account collection, no remote operation, no save/apply. Normal builds use a null entry and exclude the Community modules. This is a development surface, not the final community navigation or account UI. Live account/session wiring and gallery remain pending; no pilot access is implied.

## Account and session ownership checkpoint

Added a Preview-only Firebase host session owner around the existing named bootstrap, account gateway and gallery session. It listens for Firebase Auth identity changes, immediately closes old repositories/controllers, requires explicit gallery entry and clears account UI/cancels pending account work on disposal. A closed controller rejects late reconciliation and new commands; a regression test covers disposal during sign-in. Provider operations already submitted may still complete on the server; no claim of remote cancellation. The owner is not instantiated by the current offline host entry: live configuration and pilot authorization remain absent. The local publication revision now binds the exact embedded image bytes used for transfer, avoiding a second file read after revision verification. Full UI wiring and runtime acceptance remain pending.

## Native transfer device verification preparation (26.4.2)

Four opt-in instrumentation cases exercise the real store, portable revision, PNG normalization and in-memory callback on a disposable Android device. Assertions include unchanged studio state/image files, edited/deleted source denial, custom icon round-trip and corrupt/invisible input rejection. CI preparation preserves ordinary APKs before building the opt-in variants, hashes both sets, and reuses the API 35 runner after the ordinary smoke. The Community parser requires all four named test cases to pass. The opt-in release APK is an internal artifact only; neither its signed publication nor optimized runtime acceptance is implied. Prepared on a separate branch pending source-set stabilization. Tests have not run yet.

## Session disposal review (26.4.3)

The existing gallery controller previously cleared state on exit but still accepted callbacks through an old reference. Add terminal close separate from reusable reset, reject every public navigation/action path after close, and make the Firebase session owner dispose the old controller. Two fake-repository regression tests cover stale UI events and non-cooperative delayed results. No live Auth/Firestore or CI execution; tests remain unverified until the current PR gate permits batching this branch.

## Gallery transfer actions preparation (26.4.4)

Session-scoped transfer controller prepared for the existing host callbacks: current source selection, exact consent-bound request, explicit free-slot selection (hidden slots remain occupied), preview of current details, ambiguous publication recovery through fresh own-publication read and renewed consent. Three fake-repository tests cover occupied/stale requests, unknown write handling and disposal. This is a controller checkpoint only: Compose dialogs, creator/report actions and actual session binding still need wiring. No live requests or CI execution.

## Transfer UI wiring checkpoint

Added a reusable CommunityTransferRoute around the existing gallery/details/publish host. It binds source and free-slot dialogs, blocks interaction during transfers, exposes typed failure messages and requires a fresh publication listing before acknowledgement of an ambiguous result. The owning session must supply preview rendering, creator/report actions, exit cleanup and My designs. No live entry connected; no additional CI run. Default English strings fall back for other locales until translation review. Compilation, layout and behavior unverified.

## Shared authenticated session controller binding

The explicit Firebase host can now open a gallery/transfer/My Designs controller bundle backed by the same identity-bound repository; session close invalidates the repository and closes all controllers. Publication/download coordinator now checks coroutine cancellation at every stage boundary before subsequent side effects. Two non-cooperative fake-provider tests cover cancelled create and download operations. Already-submitted writes may complete; no automatic retry or claim of server rollback. Existing offline entry remains disconnected from live Firebase; creator/report UI, actual host route and configuration/activation remain separate. Uncompiled preparation only.

## Creator and report action preparation

Added a session-scoped moderation presentation controller with current-design/visible-comment target checks, explicit report confirmation, creator identity validation, ignore refresh and terminal disposal. It shares the existing repository and cannot bypass server rules. Two fake-repository tests cover self/stale/missing targets, duplicate confirmation and disposal. Dialog wiring and compilation remain pending; no live moderation, account admissions or CI trigger.

## Combined presentation preparation

The reusable host now connects account, explicit gallery entry, transfer, creator/report confirmation and My Designs navigation. The Firebase session supplies the shared controller bundle; native entry still stays offline without approved configuration. The host owns identity invalidation and terminal disposal. No live activation. English fallback strings added; localization, actual native preview renderer integration, layout and compile/runtime verification remain pending.

## APK isolation verification preparation (26.4.5)

A fail-closed manifest/ZIP-entry check now compares the two optimized Preview artifacts before upload. It verifies the expected package, absence of internet permission and Firebase manifest entries in the ordinary variant, presence of internet permission in the opt-in variant, and selected forbidden config filenames. Reports added permissions and exact same-variant byte delta. Includes negative fixtures. This is not a full DEX, resolved dependency, secret or runtime audit; those remain acceptance items. No extra runner. The pending baseline CI is unchanged.

## Ordinary signed Preview distribution

Owner requested a single Pointify Preview installation. The PR candidate now uses the optimized Community APK with the same PR version/versionCode and existing Preview package/certificate; ordinary Preview is retained only as a CI isolation baseline. API 35 also exercises the exact optimized candidate through release smoke and Community local-review entry. Native authenticated host is wired behind an optional exact Preview client configuration asset (pointify-community-preview.json, with projectId/appId/senderId/apiKey and optional webClientId). No client config is bundled by default; the closed state and offline review remain available. No server switch, admission, credential, signing workflow or production build changes. Real account flow and full UI verification are not yet demonstrated. Catalog tiles deliberately show a metadata placeholder; actual validated image is rendered on explicit download.

## Configured Preview account entry

The opt-in Preview now includes only the Firebase Android public client configuration derived from the owner's latest Preview google-services export (including the registered web OAuth client ID). This is a client identifier, not an admin credential. No production config, service account, membership or server flag changes. Google recommends restricting Firebase client keys to Firebase-related APIs; actual Cloud key restrictions were not independently inspected here. Account entry explicitly initializes the named Preview Firebase app. The closed-pilot authorization remains governed by existing server rules. The optimized APK smoke now requires the real account screen and Google option before leaving and testing local review, without authenticating or sending a write. APK isolation also verifies the config appears only in the opt-in candidate. Authenticated gallery and end-to-end server acceptance remain pending.

## Community presentation and download budget

Owner requested a first-class tab, Material 3 cards and transitions, with a signed APK under 5,000,000 bytes. The Preview-only fifth navigation destination reuses the existing animated bottom navigation/rail, preserves the four Home scroll stages, and routes to the native host directly rather than a full-screen dialog. Production keeps its four destinations. Settings retains only the local review diagnostic. Gallery uses adaptive cards, animated state/placement, verified vector pointer metadata for native thumbnails, distinct access/network/capacity states, and disabled publication controls while the catalog is unavailable. Account, publish, details and My designs receive Material 3 hierarchy and cards. Custom-image gallery cards still require explicit local preview; no automatic extra Firestore reads or fake art. No new libraries or server changes.

Preview-only `packaging.dex.useLegacyPackaging = true` is a download-size experiment using AGP's supported compressed DEX packaging. It does not reduce raw DEX or guarantee smaller installation footprint; CI measures raw and packaged DEX bytes, checks compression, and warns above the pre-signing budget. Startup, device performance, true signed APK size and UI/online acceptance are not yet verified. All changes on integration/community-polish before the next PR validation.

Owner follow-up: remove the temporary local-review diagnostic from Settings entirely. Preview navigation order is Home, Pointers, Customize, Community, Settings; production remains Home, Pointers, Customize, Settings. Home retains four actual scroll stages; indicator positions are mapped to displayed tab order. Native bridge device tests continue to cover the local-review functionality without a customer-facing diagnostic. Added order tests and optimized APK smoke checks. Pending CI verification.

Owner requested a glass-inspired navigation treatment without repositioning any elements. Shared bottom navigation and rail retain their exact measured layout, touch targets, tab order, indicator offsets and motion; only decorative inset capsule backgrounds, theme-derived gradients and fine edges change. No actual backdrop blur, no new dependency, no content overlap. Applies to both normal and Community Preview navigation. Visual and APK-size verification pending.

Run 47991766977 compiled both variants and measured Community APK 3,319,133 bytes before distribution signing, versus ordinary 2,963,859 bytes. All four emulator jobs failed the same RTL accessibility test because it enumerated every enum entry, including the intentionally absent Community tab in the ordinary variant. The correction explicitly checks the expected tab list for both variants, absence in ordinary, keyboard activation of Community when enabled, and executes the RTL suite in the opt-in API 35 device run as well as the existing ordinary matrix. All seven expected Community bridge/navigation cases must pass. No suppressed tests. Signed size and runtime acceptance remain pending.
