# Pointify code quality standard

This is an engineering checklist, not an assertion of ISO certification.

1. Localizable UI: Android resources, positional format arguments and quantity resources. Stable IDs, file schema, diagnostic codes and test tags must not depend on locale.
2. Bidirectional layouts: inherit system direction, mirror directional navigation; native cursor pixels, image data and physical hotspot coordinates stay unchanged.
3. Named constraints: one source of truth for model validation, wire-format boundaries, editor sliders and renderer limits. Meaningful timeouts and limits have names.
4. Consistent design tokens and static vectors: semantic spacing, touch targets, sizes, Material colors. Artwork geometry stays in vector assets; genuinely dynamic drawing can remain Canvas.
5. Type safety: enum/sealed states and explicit callbacks, no control flow based on translated text.
6. Separation of concerns: UI renders and owns platform launchers/lifecycle; application operations handle persistence and file transactions; engine owns native pointer requests.
7. Static quality: pinned ktlint and detekt CLI releases with SHA-256 checks; no blanket baseline. Run `bash scripts/code-quality.sh` (JDK 21) and review all findings. `--format` performs formatting only; review the resulting diff. detekt is currently syntax-based; Android Lint and compilation remain required. No production secrets or signing steps are available to this job.
8. Regression and accessibility: unit tests, phone/tablet navigation, Activity recreation, RTL layout, native preview rollback and physical Samsung checks as applicable. Existing API 29/31/35/37 coverage must be preserved.

9. User-facing product copy: write from the user's perspective. Names, descriptions, labels, store listings, module metadata, filenames and download links must communicate what the product does and how to use it. Keep CI results, test environments (for example, "emulator validated"), implementation notes and development milestones in developer documentation, verification records or appropriate release notes. Include compatibility, safety warnings, meaningful limitations and required actions where users actually need them. Do not claim unverified functionality. Deliver directly installable, clearly named artifacts where the platform permits; do not present an outer CI archive as the installable product.

The checklist is not complete until the current PR passes all applicable gates. Do not weaken a rule simply to make an existing finding disappear. Document targeted exceptions with a reason, including Compose conventions or mathematical artwork where necessary. Do not claim ISO 25010 conformity or certification without the appropriate independent assessment.
