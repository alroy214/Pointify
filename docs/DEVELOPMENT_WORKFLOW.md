# Pointify development and verification procedure

Applies to humans and coding agents. Follow [CODE_QUALITY.md](CODE_QUALITY.md) and [VERIFICATION.md](VERIFICATION.md).

## Before implementation
- Read the issue, current main, relevant source, active PRs and acceptance criteria. Keep unrelated work on separate branches.
- Agree on finite deliverables and applicable verification. Do not create arbitrary task counts or expand scope without owner agreement.
- Preserve application IDs, signing identity, Android API 29+ compatibility, existing designs, accessibility and native behavior unless a change is explicitly authorized.

## Before pushing
- Make coherent, reviewable changes and add regression tests for behavior changes.
- Run `bash scripts/code-quality.sh` with JDK 21; optionally run `--format` and review the diff. Run applicable local build/lint/unit checks. If local execution is unavailable, disclose that and use the fast CI quality gate instead.
- Never weaken quality thresholds or hide findings to pass. Document justified narrow exceptions.
- Batch related corrections rather than starting a fresh full matrix for every speculative change. Check existing CI progress before pushing.

## CI and delivery
- Fast static quality must pass before the expensive build and four-API emulator matrix. Fail closed; do not publish on failed, missing or stale results.
- Start independent checks in parallel. In the required emulator matrix, the first failed API cancels queued and running siblings automatically; a cancelled check is not a pass. Fix the failing stage, then verify all four APIs on the exact replacement candidate before signing. Independent workflows are not cancelled by this matrix. A new commit on the same PR supersedes that PR’s older candidate run.
- Build one versioned optimized Preview candidate, test those same bytes across the supported matrix, and verify byte identity before permanent signing. Signing necessarily changes the APK bytes; verify the final certificate and package/version.
- Distribute the signed Preview through a direct APK link in Releases, not the ZIP artifact. Keep protected signing credentials and owner approvals unchanged.
- Retain full functional coverage. The PR scope gate permits documentation-only changes to approved root Markdown files, docs Markdown files and Copilot instructions to run a lightweight diff check only. Any other file, rename, ambiguous or incomplete change set defaults to full validation. Documentation-only runs do not build or publish an APK. Changes to CI routing itself receive full validation. The always-present `required-validation` check reports whether the applicable path passed; keep existing branch rules until the replacement gate is verified and explicitly approved.

## Completion and integration
- Review current main before final validation. Resolve parallel changes without discarding them. Validate the exact final source; if integration changes application code, repeat the applicable checks.
- Record actual results and links, separate automated from physical acceptance, and report blockers instead of claiming completion.
- Merge only with owner authorization and required successful evidence. Verify the merged tree and close the issue once its agreed criteria are satisfied. Preserve final test evidence and known-good APKs; clean obsolete temporary artifacts/branches only with authorization.
