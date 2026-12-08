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
