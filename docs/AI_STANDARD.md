# Pointify AI module standard

Status: engineering requirements for AI features and experimental AI modules. Extends [CODE_QUALITY.md](CODE_QUALITY.md); all applicable baseline requirements remain in force. This is not an external certification or a claim that any provider or device has passed verification.

## Architecture and scope

- Keep provider-specific SDK calls behind a small typed boundary separating availability, model preparation, generation, cancellation and cleanup from UI and editor operations. Use an injectable fake for deterministic tests. Avoid speculative abstraction for unimplemented providers.
- Keep model output independent of saved design identity, persistence and native pointer control. Reuse the existing design model, validation and renderer at production integration; an isolated experiment may mirror the documented wire limits temporarily with tests and a documented migration.
- Keep experiments separate from the production app, build graph, signing and existing workflows until integration is approved. For #31, the #23 prerequisite is complete; integration still requires its own explicit approval and verification. Prefer structured vector parameters; generated bitmaps, agentic tools and additional providers require separate scope approval.

## Compatibility and lifecycle

- Preserve Android API 29+ installation support. Guard optional dependencies and newer APIs. Determine support at runtime using the provider API, not merely OS version, device name, bootloader status or an assumed allowlist.
- Represent readiness, unavailable, download-required, downloading, generating, cancelled and failure states explicitly. An unavailable provider must never prevent the normal editor from working. Use accessible, localized friendly messaging (a sad-face icon or equivalent is fine); do not infer or display an unverified reason for unavailability.
- Request model downloads explicitly; disclose that setup may require connectivity and storage. Handle external downloads, transient errors, quotas, interrupted lifecycle and retry. Serialize conflicting requests and avoid stale results after cancellation or configuration changes. Cancel owned jobs and release provider resources; do not promise cancellation of system-managed work unless verified.

## Privacy and security

- Inference must be on-device only for #31. No cloud inference fallback, API keys, mandatory accounts, per-request backend charges, analytics or app-side prompt upload. Any expansion of this policy requires explicit approval.
- Keep prompts and generated candidates ephemeral by default; do not log, persist, transmit or include them in crash reports unless a separate approved design requires it. Avoid logging personal information.
- Treat model output and prompt-derived content as untrusted data, not instructions or executable code. Bound input/output sizes, time and resource usage; accept only the expected schema and allowed types, shapes, colors and finite value ranges. Reject malformed, truncated, duplicate, unknown or out-of-range fields. Do not silently coerce invalid fields.
- Inspect merged manifests, transitive dependencies and observed network behavior. Distinguish app-side processing from provider/system model setup and services. Do not claim verified offline operation until tested after model provisioning.

## UX and accessibility

- Use the existing Material 3 tokens, resources, RTL behavior, accessible controls and clear progress/cancel/retry affordances. Do not make an unavailable AI feature an obstacle to manual design.
- Present validated candidates as editable previews. Saving, overwriting, sharing and applying a system pointer require separate explicit user actions. A failed generation must preserve the current design.

## Verification and dependency quality

- Pin reviewed dependencies, document Beta/Alpha API risks, verify compatibility and optimized release behavior. Do not enable a provider SDK or experimental compiler plugin in the main app without evidence it is required and compatible.
- Test the fake provider and parser for supported/unavailable states, download failures, cancellation and stale responses, limits, malformed/hostile output, and preservation of existing editor behavior. Keep tests deterministic; never require real inference for ordinary unit tests.
- Test real supported and unsupported hardware, actual model version and status, setup, offline generation, cancellation and lifecycle. Record a fixed prompt suite, valid-result rate, response latency, memory, APK size delta and battery impact as applicable; document device/OS/model and measurement method. Establish acceptance budgets from evidence before production release.
- Keep CI and static-quality gates from the engineering standard. Run applicable checks against the exact candidate; do not mark hardware, privacy, performance or production readiness complete without evidence. Document limitations and justified exceptions explicitly.
