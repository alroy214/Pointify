# On-device designer integration (#31)

## Physical feasibility evidence

Owner-provided runner report, 2026-12-08 10:59:58 UTC. SM-X840, signed optimized 0.2-experimental.12.1 (101201), trusted publisher [47962227224](https://github.com/alroy214/Pointify/actions/runs/47962227224). Update succeeded; nano-v4-fast ready on three independent launches without rechecks. Result PASS, no reported errors.

| Prompt | Shape | Fill | Outline | Size / stroke | Opacity | Elapsed |
| --- | --- | --- | --- | --- | --- | --- |
| A red arrow with white outline | Arrow | FF0000 | FFFFFF | 32 / 2 dp | 0.9 | 5.2 s |
| A blue diamond cursor | Diamond | 4F46E0 | FFFFFF | 32 / 2 dp | 0.9 | 4.9 s |
| A small green ring cursor | Ring | 00FF00 | FFFFFF | 20 / 1 dp | 0.9 | 4.8 s |

Mean runner elapsed 4.97 s; not isolated SDK inference latency. Vector prototype [CI passed](https://github.com/alroy214/Pointify/actions/runs/47959952260), physical vector acceptance pending. Offline, cancellation, unsupported hardware, memory and integrated size are unverified.

## Owner-approved provisioning experience

Use the original bottom sheet concept, with existing Pointify design tokens, frosted-glass styling, subtle motion and the illustrative cursor artwork. Remove only the header logo, and replace only the primary CTA with **Enable on-device designer**. Retain all other content:

- AI Designer (header, no logo)
- Imagine it. Make it yours.
- Create unique cursors with private, on-device AI.
- Private by design. Works offline. (ship offline claim only after physical verification)
- One-time setup over Wi-Fi.
- May require several GB of device storage.
- Enable on-device designer
- Maybe later

If the model is already ready, skip the sheet entirely. If downloadable, request consent once; provision automatically over Wi-Fi after consent. No unsolicited large download, no fabricated byte total or percent, no repeated prompting. When preparing, retain the original Getting creative… screen, Preparing your personal AI designer., Feel free to keep customizing in the meantime., Continue editing. Keep manual editing available, surface actual progress if supported and otherwise use indeterminate progress. Hide unsupported features after runtime determination; transient failures remain recoverable. No cloud fallback or accounts.

## Delivery gates

Start with strict candidate conversion to the current shared model (no persistence or native apply). Add the reviewed provider and scoped R8 compatibility rules from the proven sandbox, typed session/lifecycle and fake-provider tests, then the approved sheet and existing editor preview/manual-edit flow. Preserve dirty editor state, separate Save and Apply, and use localized resources/RTL. Verify manifest/dependency behavior, physical offline and cancellation, unsupported devices, memory and integrated APK delta, and all normal quality gates before merge. Do not mix with the official release or Community PR. No new signing identity.

## Integration slice: SDK and editor entry
Port the verified Prompt beta5 provider, Kotlin metadata compatibility and scoped R8 rules. Add an editor-scoped session and an opt-in Material sheet. Candidate is temporary until explicit Use design; normal Save and Apply remain independent. Wi-Fi is checked before requesting the SDK download. This is an integration candidate, not physical visual/offline acceptance; the original approved illustration, exact sheet design, shared generation naming/avatars, and full device gates are still required.

## UX and lifecycle follow-up

Keep the header logo-free, remove duplicate Generate/Regenerate actions, show actual downloaded bytes when provided, and let users leave provisioning while it runs. Closing the sheet cancels in-flight generation and restores its preceding session state; no late result is applied. Fake-provider cancellation and unavailable-device regression tests are included. Expert mode currently requests creative combinations of existing shapes; it is not bitmap generation. The isolated bounded custom-vector renderer still needs real model output/device validation before integration. No cloud fallback. Physical offline, memory, integrated APK delta and screenshot acceptance remain open.
