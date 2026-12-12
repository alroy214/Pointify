# Pointify repository instructions

These instructions apply to all production code, experimental modules, documentation and automation in this repository. More specific directory instructions may add constraints but must not weaken the repository standards.

## Required references

- [Mandatory Community and navigation UI acceptance brief](docs/UI_ACCEPTANCE.md): read before any Community, Home showcase, navigation, profile/avatar or Customize reset change; acknowledge section IDs and supply visual acceptance evidence in PR #43.
- [Development and verification procedure](docs/DEVELOPMENT_WORKFLOW.md): mandatory sequence for preflight, CI gates, delivery and completion.
- [Engineering quality standard](docs/CODE_QUALITY.md): normative baseline for Kotlin, Android, UI, architecture and verification.
- [AI module standard](docs/AI_STANDARD.md): additional mandatory requirements for model-backed features and experiments.
- [Contribution rules](CONTRIBUTING.md), [architecture](docs/ARCHITECTURE.md), [profile format](docs/PROFILE_FORMAT.md), [verification](docs/VERIFICATION.md), [signing](docs/SIGNING.md) and [preview signing](docs/PREVIEW_SIGNING.md): read the relevant documents before changing those areas.

## Working rules

- Inspect the current branch, issue, relevant code and active PRs before editing. Keep changes focused and avoid interfering with parallel work.
- Preserve existing behavior, Android API 29+ installation support, application IDs, signing identity, saved profile compatibility and native pointer behavior unless an explicitly approved change requires otherwise.
- Keep business logic separate from UI and Android/OEM integrations. Use typed state, resource strings, direction-aware UI, shared model limits and existing design tokens; follow the engineering standard instead of introducing duplicate conventions.
- Follow the user-facing product-copy and delivery requirements in the engineering quality standard. Keep internal validation language out of ordinary product descriptions and UI; retain meaningful compatibility and safety information.
- Prefer small, testable changes over speculative abstraction or arbitrary complexity targets. Add regression tests for changed behavior.
- AI experiments must remain isolated from production until approved integration; follow the AI standard from the first implementation.
- Never weaken checks, suppress findings broadly, bypass branch protection, expose credentials or private logs, or merge without owner approval. Do not change signing or publish a release without explicit authorization.

## Verification and reporting

Run the checks applicable to the change and inspect their results at the exact candidate revision. For Android changes this includes compilation, unit tests, Android Lint and relevant instrumentation/release smoke checks. Run the pinned static-quality scripts before pushing when local execution is available. The #23 rollout is complete; the #29 workflow gates expensive validation on zero static findings. Follow the development and verification procedure for every change, including when local execution is unavailable.

Do not claim a check passed when it was skipped, unavailable, pending or run on a different revision. Clearly separate implementation, automated verification and physical-device acceptance. Avoid redundant CI runs; do not disable required checks to save minutes. Documentation-only changes should not require an APK rebuild by engineering policy, but existing branch protection and CI still apply.
