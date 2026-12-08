# Exact Preview candidate migration (Phase 2 of #24)

Phase 1 (#25) is merged. This migration must be verified against current main. The active Protect main ruleset was inspected: it requires pull requests and resolved review threads, with no required status-check contexts; the legacy branch summary also reports no required contexts. Do not weaken protections.

## Design

- Keep the existing pr-preview.yml identity and run numbering. It runs the reusable code-quality.yml gate before invoking checks.yml as a reusable workflow. checks.yml remains independently dispatchable for manual checks.
- The shared build produces production Release, Debug and instrumentation APKs, plus the exact versioned Preview APK with Release lint. All four emulator jobs smoke-test the same checksummed Preview bytes; API 31 retains Gradle instrumentation for the Debug suite.
- A single downstream validated-candidate job runs only after all validation jobs succeed. It verifies the shared checksum, package, version code, APK signature and size baseline, then publishes the same APK bytes as the candidate. No second Gradle build and no cross-workflow polling.
- The protected Main publisher checks the source workflow identity, current same-repository PR head, successful source run attempt and seven required successful job names. It independently downloads the run-scoped shared emulator artifact and compares the candidate APK byte-for-byte before applying the existing permanent Preview certificate. No PR checkout or PR code execution in the privileged job. Existing environment approvals and certificate pin remain unchanged.
- Fork PRs still run validation but cannot produce a publishable candidate.

## Migration checklist (must verify before merging)

1. Inspect actual branch protection / required checks. The previous checks workflow's check names can change when called as a reusable workflow. Add and verify equivalent required contexts before removing any obsolete requirement; do not disable protection to merge.
2. Run the Phase 2 PR once after Phase 1 is merged. Confirm seven expected job names and that the manual checks workflow remains functional. Confirm 22 phone and 12 tablet tests per API and four exact candidate smoke tests.
3. Compare candidate SHA256 with the shared Preview APK before signing; validate package and monotonic version code, and ensure skipped, failed, stale or partial runs cannot publish. Check rerun behavior and artifacts.
4. During transition, the old protected Main publisher may reject the new candidate because the old independent checks run no longer exists. That is intentionally fail-closed. Review the new publisher before merging; validate publication on a fresh same-repository PR afterward with the owner approval gate intact.
5. Compare aggregate runner minutes and test counts to Phase 1's 36.0 minutes. No claim of savings until measured.

No environment, secrets, branch protection, certificate or Main release configuration is modified by this branch preparation. Existing Preview and Main signing keys are not interchangeable.

The shared emulator artifact is retained for three days. If it has expired before owner approval, publication deliberately fails closed; use a fresh full run. Partial reruns must not bypass the required job checks. Confirm actual job names and rerun artifact handling in migration testing.

## Development procedure

See [DEVELOPMENT_WORKFLOW.md](DEVELOPMENT_WORKFLOW.md). The static quality gate runs before the expensive build and emulator matrix; the trusted publisher requires the successful quality job as well as the full functional matrix. No duplicate standalone static-quality PR run is needed. Manual static-quality runs remain available.

## Attempt isolation and dependency maintenance (#24, #36)

Each shared input, candidate and report artifact is named with the source run attempt. The publisher verifies the latest successful source attempt and all seven jobs, then selects exactly one non-expired candidate and shared APK artifact by exact attempt-specific name and downloads by ID. Missing, expired, duplicate and earlier-attempt artifacts fail closed. A full rerun creates new names without overwriting evidence; a partial rerun without all seven successful jobs and same-attempt artifacts cannot publish. Use a full rerun or fresh PR commit when required. The trusted inline jq selection self-tests matching, missing, expired and duplicate fixtures before selecting live artifacts. The previous publisher cannot find the new artifact names during migration; do not approve or rerun it for these candidates. Validate a fresh PR after migration, without changing keys or environment protection.

All six Main workflows use reviewed Node.js 24-compatible action majors: checkout v6, setup-java v5, upload-artifact v7, download-artifact v8, Gradle setup v5, Android SDK setup v4, emulator runner v2 (current v2 runtime is Node.js 24). Java, Gradle, SDK and emulator matrix versions stay unchanged. Existing Nano unarchived artifacts remain unarchived; other uploads keep default ZIP archives for internal transport only. User-facing Preview APK releases remain direct downloads.

## Migration verification record

- PR #29 merged after seven successful jobs in [run 47955704716](https://github.com/alroy214/Pointify/actions/runs/47955704716). The protected publisher verified byte identity and signed a direct Preview APK in [run 47959914585](https://github.com/alroy214/Pointify/actions/runs/47959914585) for PR #37.
- PR #38 merged after [run 47960568336](https://github.com/alroy214/Pointify/actions/runs/47960568336): seven successful jobs, zero logged runner/deprecation warnings, attempt-specific artifacts and optimized APK size 2,960,003 bytes. Aggregate job duration 23.33 minutes (45.5% below historical 42.8 minutes; not billing data, excludes signing, runner/cache variability applies). API 29, 35 and 37 each reported 39 phone and 13 tablet tests; API 31 Gradle instrumentation also passed. The old publisher's missing-artifact failure during the migration was expected and did not reach signing.
- A fresh PR based on merged #38 is the acceptance candidate for the new protected publisher. Confirm the inline artifact policy self-test, successful source attempt, live artifact selection, byte comparison, certificate verification, direct release and absence of deprecation warnings before closing #24/#36. Actual multi-attempt rerun and real-time artifact expiration are not simulated by the fixture tests; record this limitation, and use a full rerun if a real retry is needed. Do not weaken the gate or spend extra matrix runs solely to reproduce an expired artifact.
